package cn.roadmeter

import java.io.File
import java.io.FileOutputStream
import java.io.BufferedOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

internal interface DiagnosticSink {
    val captureRawPackets: Boolean get() = true
    fun event(category: String, action: String, fields: Map<String, Any?> = emptyMap())
}
internal object NoopDiagnosticSink : DiagnosticSink {
    override val captureRawPackets get() = false
    override fun event(category: String, action: String, fields: Map<String, Any?>) = Unit
}

internal data class DiagnosticInfo(
    val session: String, val queued: Int, val written: Long, val dropped: Long,
    val writeErrors: Long, val bytes: Long, val files: Int, val detailed: Boolean
)
internal data class DiagnosticSnapshot(val files: List<File>, val info: DiagnosticInfo)
internal data class DiagnosticConfig(val queueCapacity: Int = 1024, val fileBytes: Long = 4L*1024*1024, val fileCount: Int = 8) {
    init { require(queueCapacity > 0 && fileBytes >= 512 && fileCount in 1..32) }
}

/** Pure JVM recorder. Producers never wait for storage; only explicit maintenance waits.
 * Event fields are copied and bounded before enqueueing; disk and anonymization run on the worker. */
internal class DiagnosticRecorder(
    private val directory: File,
    private val wallClock: () -> Long,
    private val elapsedClock: () -> Long,
    private val config: DiagnosticConfig = DiagnosticConfig(),
    private val beforeWrite: (() -> Unit)? = null
) : DiagnosticSink, AutoCloseable {
    @Volatile var detailed = false
        set(value) = synchronized(producerLock) {
            if (field != value) {
                emitSummary()
                field = value
            }
        }
    override val captureRawPackets get() = detailed
    @Volatile private var session = UUID.randomUUID().toString()
    @Volatile private var ride: Long? = null
    @Volatile private var storedBytes = 0L
    @Volatile private var storedFiles = 0
    @Volatile private var closed = false
    private val producerLock = Any()
    private val sequence = AtomicLong()
    private val written = AtomicLong()
    private val dropped = AtomicLong()
    private val errors = AtomicLong()
    private val queue = ArrayBlockingQueue<Command>(config.queueCapacity)
    private val anonymizer by lazy { DiagnosticAnonymizer(loadSalt()) }
    private var output: BufferedOutputStream? = null
    private var currentSize = 0L
    private var reportedDrops = 0L
    private val counts = linkedMapOf<String, Long>()
    private var windowStart = 0L
    private var windowEnd = 0L
    private var flushDeadline = 0L
    private val worker = Thread({ work() }, "Ride-diagnostics").apply { isDaemon = true; start() }

    private sealed interface Command
    private data class Record(val data: Map<String, Any?>) : Command
    private data class Task(val run: () -> Unit) : Command
    private object Stop : Command

    fun setRide(id: Long?) = synchronized(producerLock) {
        if (ride != id) { emitSummary(); ride = id }
    }
    fun info() = DiagnosticInfo(session,queue.size,written.get(),dropped.get(),errors.get(),storedBytes,storedFiles,detailed)

    override fun event(category: String, action: String, fields: Map<String, Any?>) {
        try {
            synchronized(producerLock) {
                if (closed) return
                val stream = if (detailed) null else routineStream(category, action, fields)
                if (stream != null) {
                    val now = elapsedClock()
                    if (counts.isNotEmpty() && now - windowStart >= 30_000L) emitSummary()
                    if (counts.isEmpty()) windowStart = now
                    windowEnd = now
                    counts[stream] = (counts[stream] ?: 0L) + 1
                    return
                }
                // VoiceTrace combines allowlisted device timings, candidate results and playback metrics here.
                val fieldLimit=if(category=="voice" && (action=="first_audio" || action=="result")) 96 else 24
                offer(category, action, freezeFields(fields, detailed, fieldLimit))
            }
        } catch (_: Exception) { dropped.incrementAndGet() }
    }

    // Only ordinary readings can be coalesced. Rejections, stale readings, retries and
    // session transitions stay as individual events. Training samples use the ride database.
    private fun routineStream(category: String, action: String, fields: Map<String, Any?>): String? = when (category) {
        "ble" -> if ((action == "measurement" || action == "notification") && fields["validHeart"] != false)
            when (fields["role"]) {
                "power" -> "power.$action"
                "hr" -> "hr.$action"
                else -> "ble.$action"
            } else null
        "ride" -> if (action == "sample" || action == "live") "ride.$action" else null
        "location" -> if (action == "satellites" || action == "fix_received" ||
            (action == "fix_accepted" && fields["gap"] != true)) "location.$action" else null
        "sensor" -> if (action == "pressure") "sensor.pressure" else null
        else -> null
    }

    // Caller holds producerLock; one small immutable summary enters the queue per interval.
    private fun emitSummary() {
        if (counts.isEmpty()) return
        offer("diagnostics", "sample_summary", mapOf(
            "startElapsedMs" to windowStart, "endElapsedMs" to windowEnd, "counts" to counts.toMap()))
        counts.clear()
    }

    private fun offer(category: String, action: String, fields: Map<String, Any?>) {
        if (!queue.offer(Record(envelope(category, action, fields)))) dropped.incrementAndGet()
    }

    private fun envelope(category: String, action: String, fields: Map<String, Any?>): Map<String, Any?> = linkedMapOf(
        "wallMs" to wallClock(), "elapsedMs" to elapsedClock(), "seq" to sequence.incrementAndGet(),
        "session" to session, "rideId" to ride, "category" to category.take(48), "action" to action.take(64), "fields" to fields)

    /** Called only from an explicit IO operation, never from a riding notification. */
    fun flush(timeoutMs: Long = 15_000): Boolean = runCatching {
        request(timeoutMs) { flushOutput(); true }
    }.getOrDefault(false)

    fun snapshot(destination: File): DiagnosticSnapshot = request {
        flushOutput()
        require(destination.canonicalFile != directory.canonicalFile) { "Export directory must differ from log directory" }
        check(destination.isDirectory || destination.mkdirs()) { "Cannot create diagnostic export directory" }
        val copies = logFiles().map { file -> file.copyTo(File(destination,file.name),overwrite=true) }
        refreshSize()
        DiagnosticSnapshot(copies,info())
    }

    fun clear() = request {
        output?.close(); output=null; currentSize=0L; flushDeadline=0L
        logFiles().forEach { check(it.delete() || !it.exists()) { "Cannot clear diagnostic log" } }
        synchronized(producerLock) {
            // Records queued during the clear operation predate the new session as well.
            queue.removeIf { it is Record }
            counts.clear()
            session=UUID.randomUUID().toString(); sequence.set(0L); written.set(0L); dropped.set(0L); errors.set(0L)
            reportedDrops=0L
        }
        refreshSize()
    }

    /** A separate small emergency file survives process death without waiting on the queue.
     * It never steals the uncaught exception: Android's original handler is invoked by the wrapper. */
    fun crash(thread: String, failure: Throwable) {
        try {
            directory.mkdirs()
            val fields=mapOf("thread" to thread.take(80),"type" to failure.javaClass.name,
                "message" to failure.message,"stack" to failure.stackTrace.take(16).map { it.toString() },
                "causeType" to failure.cause?.javaClass?.name,"causeMessage" to failure.cause?.message)
            val record=synchronized(producerLock) {
                val crashFields = if (counts.isEmpty()) fields else fields + mapOf(
                    "recentCounts" to counts.toMap(), "sinceElapsedMs" to windowStart)
                envelope("crash","uncaught",freezeFields(crashFields,true))
            }
            val bytes=(diagnosticJson(anonymizer.sanitize(record))+"\n").toByteArray(Charsets.UTF_8)
            FileOutputStream(File(directory,"crash-last.jsonl"),false).use { it.write(bytes);it.fd.sync() }
        } catch (_: Throwable) { errors.incrementAndGet() }
    }

    private fun <T> request(timeoutMs: Long = 20_000, action: () -> T): T {
        check(!closed) { "Diagnostic recorder closed" }
        check(Thread.currentThread() !== worker) { "Cannot wait for diagnostic worker from itself" }
        synchronized(producerLock) { emitSummary() }
        val result=CompletableFuture<T>()
        val command=Task { try { result.complete(action()) } catch(error: Exception) { errors.incrementAndGet();result.completeExceptionally(error) } }
        check(queue.offer(command,timeoutMs,TimeUnit.MILLISECONDS)) { "Diagnostic queue busy" }
        return result.get(timeoutMs,TimeUnit.MILLISECONDS)
    }

    private fun work() {
        try { directory.mkdirs();refreshSize() } catch (_: Exception) { errors.incrementAndGet() }
        while(true) {
            try {
                // Sleep indefinitely when clean, and flush sparse and continuous traffic alike.
                if (flushDeadline != 0L && System.nanoTime() - flushDeadline >= 0) flushOutput()
                val command = if (flushDeadline == 0L) queue.take() else
                    queue.poll(flushDeadline - System.nanoTime(), TimeUnit.NANOSECONDS) ?: continue
                if (command === Stop) break
                when(command) {
                    is Record -> {
                        beforeWrite?.invoke()
                        val nowDropped=dropped.get()
                        val fields=command.data["fields"] as Map<*,*>
                        val data=if(nowDropped>reportedDrops) command.data + ("fields" to (fields +
                            mapOf("diagnosticDroppedTotal" to nowDropped,"diagnosticDroppedSinceLast" to nowDropped-reportedDrops))) else command.data
                        write(data);reportedDrops=nowDropped
                    }
                    is Task -> command.run()
                    Stop -> Unit
                }
            } catch (_: InterruptedException) {
                continue
            } catch (_: Exception) {
                errors.incrementAndGet()
                runCatching { output?.close() };output=null;currentSize=0L;flushDeadline=0L
            }
        }
        runCatching { output?.close() };output=null
    }

    private fun write(record: Map<String,Any?>) {
        val bytes=(diagnosticJson(anonymizer.sanitize(record))+"\n").toByteArray(Charsets.UTF_8)
        // Extremely large events are counted as dropped, never allowed to defeat the disk cap.
        if(bytes.size>config.fileBytes) { dropped.incrementAndGet();return }
        if(output==null) {
            check(directory.isDirectory || directory.mkdirs())
            val current=File(directory,"diagnostics-0.jsonl")
            currentSize=current.length();output=FileOutputStream(current,true).buffered()
            refreshSize()
        }
        if(currentSize+bytes.size>config.fileBytes) rotate()
        output!!.write(bytes);currentSize+=bytes.size;storedBytes+=bytes.size;written.incrementAndGet()
        if (flushDeadline == 0L) flushDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
    }

    private fun flushOutput() { output?.flush(); flushDeadline=0L }

    private fun rotate() {
        output?.close();output=null
        val oldest=File(directory,"diagnostics-${config.fileCount-1}.jsonl")
        check(!oldest.exists() || oldest.delete())
        for(index in config.fileCount-2 downTo 0) {
            val source=File(directory,"diagnostics-$index.jsonl")
            if(source.exists()) check(source.renameTo(File(directory,"diagnostics-${index+1}.jsonl")))
        }
        output=FileOutputStream(File(directory,"diagnostics-0.jsonl"),false).buffered();currentSize=0L
        refreshSize()
    }

    private fun logFiles() = (config.fileCount-1 downTo 0).map { File(directory,"diagnostics-$it.jsonl") }
        .plus(File(directory,"crash-last.jsonl")).filter { it.isFile }
    private fun refreshSize() { val files=logFiles();storedBytes=files.sumOf { it.length() };storedFiles=files.size }
    private fun loadSalt(): ByteArray {
        val file=File(directory.parentFile,"diagnostic-device-key")
        val previous=runCatching { file.readBytes() }.getOrNull()
        if(previous?.size==32) return previous
        val bytes=ByteArray(32).also { SecureRandom().nextBytes(it) }
        file.parentFile?.mkdirs();file.writeBytes(bytes)
        return bytes
    }

    override fun close() {
        synchronized(producerLock) { if(closed)return;emitSummary();closed=true }
        if(queue.offer(Stop,10,TimeUnit.SECONDS)) worker.join(10_000)
    }
}

internal class DiagnosticAnonymizer(private val secret: ByteArray) {
    private val mac=Regex("(?i)(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}")
    private val compact=Regex("(?i)^[0-9a-f]{12}$")
    fun deviceId(address: String): String {
        val normalized=address.replace(":","").replace("-","").uppercase(Locale.ROOT)
        val digest=MessageDigest.getInstance("SHA-256").apply { update(secret);update(normalized.toByteArray(Charsets.UTF_8)) }.digest()
        return "device-"+digest.take(8).joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    fun sanitize(value: Any?, key: String = ""): Any? = when(value) {
        is Map<*,*> -> value.entries.associate { (k,v) ->
            val name=k.toString()
            mac.replace(name) { deviceId(it.value) } to sanitize(v,name)
        }
        is List<*> -> value.map { sanitize(it,key) }
        is String -> if((key.contains("address",true) || key.contains("name",true) || key.equals("mac",true)) && compact.matches(value)) deviceId(value)
            else mac.replace(value) { deviceId(it.value) }
        else -> value
    }
}

/** Limit producer work and queued memory even if a future caller submits large collections. */
private fun freezeFields(fields: Map<String,Any?>, detailed: Boolean, fieldLimit:Int=24): Map<String,Any?> {
    var budget=4096
    fun copy(value: Any?, depth: Int): Any? = when {
        budget<=0 -> "[truncated]"
        value==null || value is Boolean -> value
        value is Number -> if(!value.toDouble().isFinite()) null else when(value) {
            is Byte,is Short,is Int,is Long,is Float,is Double -> value
            else -> value.toDouble()
        }
        value is String -> value.take(minOf(1024,budget)).also { budget-=it.length }
        value is ByteArray -> diagnosticHex(value,minOf(512,budget/2)).also { budget-=it.length }
        value is Map<*,*> && depth<2 -> value.entries.take(16).associate { it.key.toString().take(64) to copy(it.value,depth+1) }
        value is Iterable<*> && depth<2 -> value.take(16).map { copy(it,depth+1) }
        else -> value.javaClass.simpleName
    }
    return fields.entries.asSequence().filter { detailed || !it.key.equals("rawHex",true) }
        .take(fieldLimit).associate { it.key.take(64) to copy(it.value,0) }
}

internal fun diagnosticHex(bytes: ByteArray, maximum: Int = 512): String {
    val digits="0123456789ABCDEF"
    return CharArray(minOf(bytes.size,maximum.coerceAtLeast(0))*2) { index ->
        val value=bytes[index/2].toInt() and 255
        digits[if(index%2==0)value ushr 4 else value and 15]
    }.concatToString()
}

/** Small JSON encoder without Android dependencies, to exercise the real recorder in JVM tests. */
internal fun diagnosticJson(value: Any?): String = when(value) {
    null -> "null"
    is Boolean, is Number -> value.toString()
    is Map<*,*> -> value.entries.joinToString(",","{","}") { diagnosticJson(it.key.toString())+":"+diagnosticJson(it.value) }
    is Iterable<*> -> value.joinToString(",","[","]") { diagnosticJson(it) }
    else -> buildString {
        append('"')
        value.toString().forEach { c -> when(c) {
            '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t")
            else -> if(c<' ') append("\\u%04x".format(c.code)) else append(c)
        } }
        append('"')
    }
}
