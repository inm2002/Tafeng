package cn.roadmeter

import android.content.Context
import java.util.Locale

data class BleDevice(val name: String, val address: String, val role: String, val fouriiii: Boolean = false)

internal interface BlePreparationLease:Cancel {fun retry()}

/** One BLE client per sensor role. Calls and notifications are serialized on the main thread. */
class Ble internal constructor(private val platform: BlePlatform, val changed: () -> Unit, private val diagnostics: DiagnosticSink) {
    internal constructor(platform: BlePlatform, changed: () -> Unit) : this(platform, changed, NoopDiagnosticSink)
    constructor(context: Context, changed: () -> Unit) : this(AndroidBlePlatform(context), changed, Diagnostics.get(context))

    private enum class Phase { DOWN, CONNECTING, DISCOVERING, SUBSCRIBING, STREAMING }
    private data class EarlySample(val bytes: ByteArray, val at: Long)
    private inner class Link(val profile: SensorProfile) {
        var device = platform.remembered(profile.role)
        var status = if (device == null) "未选择" else "待连接"
        var gatt: GattConnection? = null
        var phase = Phase.DOWN
        // A missing reading can be a healthy link waiting for its first packet.
        val canReconnect get() = device != null && phase == Phase.DOWN
        var generation = 0L
        var retry: Cancel? = null
        var timer: Cancel? = null
        var batteryTimer: Cancel? = null
        var batteryPending = false
        var batteryPercent: Int? = null
        var batteryStatus = "连接后读取"
        var staleTimer: Cancel? = null
        var failures = 0
        var attemptsWithoutData = 0
        var waitingForUser = false
        var sampleAt: Long? = null
        var earlySample: EarlySample? = null
        var staleLogged = false
    }

    private val meter = Link(powerProfile)
    private val watch = Link(heartProfile)
    private var management: PowerMeterManagement? = null
    internal val meterDetails get() = management?.details
    internal val fouriiiiMeter get() = meter.device?.fouriiii == true || meterDetails?.fouriiii == true
    internal val inRide get() = riding
    internal val canStartZero get() = !riding && !meter.batteryPending &&
        meterDetails?.let { it.zeroSupported && !it.reading && !it.calibrating } == true

    internal fun calibrateMeter() {
        if (canStartZero) {
            log("zero_requested", meter)
            management?.startZero()
        }
    }

    private fun link(role: String) = when (role) { "power" -> meter; "hr" -> watch; else -> null }
    fun selectedAddress(role: String) = link(role)?.device?.address
    internal var unexpectedDisconnect: ((String, String) -> Unit)? = null
    internal fun stillDisconnected(role: String, address: String): Boolean =
        link(role)?.let { it.device?.address == address && it.phase != Phase.STREAMING } == true
    fun batteryPercent(role: String) = link(role)?.batteryPercent
    fun batteryLabel(role: String) = link(role)?.let { it.batteryPercent?.let { n -> "$n%" } ?: it.batteryStatus } ?: "连接后读取"
    val powerName get() = meter.device?.name
    val hrName get() = watch.device?.name

    private val cadenceTracker = CrankCadence()
    private var lastPower: Int? = null
    private var lastCadence: Int? = null
    private var crankAt: Long? = null
    private var lastHeart: Int? = null
    private var active = false
    private var riding = false
    val isActive get() = active
    val hasSavedDevices get() = meter.device!=null || watch.device!=null
    internal val hasReconnectableDevice get() = meter.canReconnect || watch.canReconnect
    private fun fresh(at: Long?, window: Long) = at != null && platform.now() - at <= window
    internal val powerAtMs get() = meter.sampleAt
    internal val cadenceAtMs get() = crankAt
    internal val hrAtMs get() = watch.sampleAt
    val power: Int? get() = lastPower.takeIf { fresh(meter.sampleAt, 5_000) }
    val cadence: Int? get() = lastCadence.takeIf { fresh(crankAt, 5_000) }
    val hr: Int? get() = lastHeart.takeIf { fresh(watch.sampleAt, 8_000) }
    val powerStatus get() = status(meter, 5_000)
    val hrStatus get() = status(watch, 8_000)
    private fun status(l: Link, ttl: Long): String {
        if (l.status == "接收中" && !fresh(l.sampleAt, ttl)) {
            markStale(l,ttl)
            return "数据中断"
        }
        return l.status
    }
    private fun markStale(l: Link, ttl: Long) {
        if(!l.staleLogged) { l.staleLogged=true;log("stale",l,mapOf("sampleAtMs" to l.sampleAt,"ttlMs" to ttl)) }
    }
    private fun staleDeadline(l: Link) {
        l.staleTimer?.cancel()
        val generation=l.generation
        val ttl=if(l===meter)5_000L else 8_000L
        val delay=(ttl-(platform.now()-(l.sampleAt ?: platform.now()))+1).coerceAtLeast(1)
        l.staleTimer=platform.later(delay) {
            if(active && l.generation==generation && l.phase==Phase.STREAMING && l.sampleAt!=null && !fresh(l.sampleAt,ttl)) {
                markStale(l,ttl);changed()
            }
        }
    }

    private fun log(action: String, l: Link? = null, fields: Map<String, Any?> = emptyMap()) {
        // A failing optional diagnostic implementation must never interrupt GATT handling.
        try { diagnostics.event("ble",action,if(l==null)fields else mapOf("role" to l.profile.role,
            "address" to l.device?.address,"generation" to l.generation,"phase" to l.phase.name) + fields) }
        catch (_: Exception) { }
    }

    private inline fun logReading(action:String, link:Link, fields:()->Map<String,Any?>) {
        if(diagnostics.captureDetails) log(action,link,fields())
        else try { diagnostics.event("ble",action,mapOf("role" to link.profile.role)) }
        catch (_:Exception) { /* Diagnostics must not interrupt measurement delivery. */ }
    }

    private val seen = linkedMapOf<Pair<String, String>, BleDevice>()
    val devices: List<BleDevice> get() = seen.values.toList()
    private var scanner: Cancel? = null
    private var scanTimer: Cancel? = null
    private var scanGeneration = 0L
    private var lastScan: Long? = null
    val scanning get() = scanner != null
    var scanError: String? = null
        private set

    fun start() {
        val enteringRide=!riding
        riding=true
        log("start",fields=mapOf("mode" to "ride"))
        active = true
        for (l in listOf(meter, watch)) {
            if(enteringRide) {l.waitingForUser=false;l.attemptsWithoutData=0}
            if (l.canReconnect && l.retry == null) connect(l)
        }
    }

    /** Explicit pre-ride check: healthy links stay up across pages; unavailable devices get at most 3 attempts. */
    fun prepare() = prepareSensors(null)

    // A signal check from one sensor's detail must not restart a suspended peer.
    internal fun prepareSensor(role:String) = prepareSensors(role)

    private fun prepareSensors(role:String?) {
        log("prepare",fields=mapOf("mode" to if(riding) "ride" else "preparation"))
        active=true
        for(l in listOf(meter,watch)) {
            if(l.canReconnect && (role==null || l.profile.role==role)) {
                l.retry?.cancel();l.retry=null
                l.failures=0;l.attemptsWithoutData=0;l.waitingForUser=false
                connect(l)
            }
        }
    }

    /** A preparation page borrows only links it starts; existing connections keep their owner. */
    internal fun prepareScoped(): BlePreparationLease {
        val wasActive=active
        val owned=linkedSetOf<Link>()
        active=true
        fun connectMissing(explicitRetry:Boolean) {
            for(l in listOf(meter,watch)) {
                if(l.canReconnect && (explicitRetry || l.retry==null)) {
                    // A retry launched by this page becomes its responsibility even if
                    // the original attempt was started by the device screen beforehand.
                    owned+=l
                    l.retry?.cancel();l.retry=null
                    l.failures=0;l.attemptsWithoutData=0;l.waitingForUser=false
                    connect(l)
                }
            }
        }
        connectMissing(false)
        log("preparation_scope_start",fields=mapOf("roles" to owned.map {it.profile.role}))
        var closed=false
        return object:BlePreparationLease {
          override fun retry() {
            if(closed || riding)return
            active=true
            connectMissing(true)
            log("preparation_scope_retry",fields=mapOf("roles" to owned.map {it.profile.role}))
          }
          override fun cancel() {
            if(!closed) {
                closed=true
                // A confirmed ride takes over its links before the page releases its lease.
                if(!riding) {
                    for(l in owned) {
                        release(l);l.failures=0;l.attemptsWithoutData=0;l.waitingForUser=false
                        l.status=if(l.device==null)"未选择" else "待连接"
                    }
                    if(!wasActive && listOf(meter,watch).none {it.phase!=Phase.DOWN || it.retry!=null})active=false
                    log("preparation_scope_cancel",fields=mapOf("roles" to owned.map {it.profile.role}))
                    changed()
                }
            }
          }
        }
    }

    fun stop() {
        log("stop")
        active = false
        riding = false
        endScan()
        for (l in listOf(meter, watch)) {
            release(l)
            l.failures = 0
            l.attemptsWithoutData=0;l.waitingForUser=false
            l.status = if (l.device == null) "未选择" else "待连接"
        }
        changed()
    }

    fun scan() {
        if (scanning) { log("scan_ignored",fields=mapOf("reason" to "already_scanning"));return }
        if (fresh(lastScan, 6_000)) { log("scan_throttled");scanError = "请稍后再搜索"; changed(); return }
        val id = ++scanGeneration
        log("scan_start",fields=mapOf("scanGeneration" to id))
        try {
            scanner = platform.scan(
                { if (id == scanGeneration) found(it) },
                { code -> if (id == scanGeneration) {
                    log("scan_failure",fields=mapOf("scanGeneration" to id,"statusCode" to code))
                    endScan()
                    scanError = "扫描未成功（" + code + "），请稍后重试"
                    changed()
                } }
            )
            seen.clear()
            lastScan = platform.now()
            scanError = null
            scanTimer = platform.later(14_000) { if (id == scanGeneration) { endScan(); changed() } }
        } catch (error: RuntimeException) {
            log("scan_exception",fields=mapOf("type" to error.javaClass.simpleName,"reason" to (error as? BleIssue)?.detail))
            endScan()
            scanError = (error as? BleIssue)?.detail ?: "无法扫描，请检查蓝牙和权限"
        }
        changed()
    }

    /** Cancel discovery only; existing paired/streaming links stay intact. */
    fun cancelScan() {
        if(!scanning)return
        endScan()
        changed()
    }

    private fun endScan() {
        if(scanning)log("scan_end",fields=mapOf("scanGeneration" to scanGeneration,"compatibleCount" to seen.size))
        ++scanGeneration
        scanTimer?.cancel()
        scanTimer = null
        scanner?.cancel()
        scanner = null
    }

    private fun found(ad: Advertisement) {
        val roles = mutableSetOf<String>()
        for (l in listOf(meter, watch)) {
            if (l.profile.service in ad.services || ad.address == l.device?.address) roles += l.profile.role
        }
        val name = ad.name
        if (roles.isEmpty() && name != null) {
            if (listOf("4iiii", "precision", "podiiiium", "podium").any { name.contains(it, true) }) roles += "power"
            if (listOf("coros", "pace", "apex", "vertix", "nomad").any { name.contains(it, true) }) roles += "hr"
        }
        var update = false
        for (role in roles) {
            val key = role to ad.address
            val label = name ?: seen[key]?.name ?: if (role == "hr") "心率传感器" else "功率计"
            val branded = role == "power" && (ad.fouriiii || ad.services.any { it in fouriiiiServices } ||
                seen[key]?.fouriiii == true || (meter.device?.let { it.address == ad.address && it.fouriiii } == true))
            val entry = BleDevice(label, ad.address, role, branded)
            if (seen.put(key, entry) != entry) {
                update = true
                log("compatible_advertisement",fields=mapOf("role" to role,"address" to ad.address,
                    "name" to label,"services" to ad.services.map { it.toString() },"rssiDbm" to ad.rssi,"scanGeneration" to scanGeneration))
            }
        }
        if (update) changed()
    }

    fun select(role: String, address: String) {
        val l = link(role) ?: return
        val normalized = address.uppercase(Locale.ROOT)
        if (!MAC.matches(normalized)) return
        val device = seen[role to normalized] ?: l.device?.takeIf { it.address == normalized }
            ?: BleDevice(normalized, normalized, role)
        release(l)
        l.device = device
        log("select",l,mapOf("name" to device.name))
        l.failures = 0
        l.attemptsWithoutData=0;l.waitingForUser=false
        platform.remember(role, device)
        active = true
        connect(l)
    }

    fun forget(role: String) {
        val l = link(role) ?: return
        log("forget",l)
        release(l)
        l.device = null
        l.failures = 0
        l.status = "未选择"
        platform.remember(role, null)
        changed()
    }

    private fun release(l: Link) {
        log("release",l)
        ++l.generation // Reject old callbacks before closing the link.
        l.timer?.cancel()
        l.staleTimer?.cancel()
        l.retry?.cancel()
        l.timer = null
        l.staleTimer = null
        l.batteryTimer?.cancel()
        l.batteryTimer = null
        l.batteryPending = false
        l.batteryPercent = null
        l.batteryStatus = "连接后读取"
        l.retry = null
        l.phase = Phase.DOWN
        l.earlySample = null
        l.gatt?.close()
        l.gatt = null
        l.sampleAt = null
        l.staleLogged=false
        if (l === meter) {
            management?.close()
            management = null
            lastPower = null
            lastCadence = null
            crankAt = null
            cadenceTracker.reset()
        } else lastHeart = null
    }

    private fun fail(l: Link, reason: String, retry: Boolean = true) {
        log("failure",l,mapOf("reason" to reason,"retryable" to retry,"attemptFailures" to l.failures))
        release(l)
        if (active && retry && l.device != null && (riding || l.attemptsWithoutData<3)) {
            val delay = if(riding && l.failures>=6) 60L else minOf(30L, 1L shl minOf(5, l.failures))
            l.failures = minOf(7, l.failures + 1)
            l.status = reason + "，" + delay + " 秒后重连"
            log("retry_scheduled",l,mapOf("delayMs" to delay*1000,"attemptFailures" to l.failures))
            val generation = l.generation
            l.retry = platform.later(delay * 1000) {
                if (l.generation == generation && active) {
                    l.retry = null
                    connect(l)
                }
            }
        } else {
            l.waitingForUser=active && !riding && retry
            l.status=if(l.waitingForUser) "暂未连接 · 点按重试" else reason
            if(l.waitingForUser)log("retry_suspended",l,mapOf("mode" to "preparation","attempts" to l.attemptsWithoutData,"reason" to reason))
        }
        changed()
    }

    private fun timeout(l: Link, delay: Long, reason: String) {
        l.timer?.cancel()
        val generation = l.generation
        l.timer = platform.later(delay) { if (l.generation == generation) {
            if (l === meter && meterDetails?.calibrating == true) {
                timeout(l, delay, reason)
                return@later
            }
            log("timeout",l,mapOf("reason" to reason,"timeoutMs" to delay));fail(l, reason)
        } }
    }

    private fun connect(l: Link) {
        val device = l.device ?: return
        if (!active || l.phase != Phase.DOWN || l.waitingForUser) return
        l.attemptsWithoutData++
        val generation = ++l.generation
        l.phase = Phase.CONNECTING
        l.status = "正在连接"
        log("connect_attempt",l,mapOf("attempt" to l.failures+1,"name" to device.name,"mode" to if(riding) "ride" else "preparation","service" to l.profile.service.toString(),
            "measurement" to l.profile.measurement.toString()))
        guard(l) {
            l.gatt = platform.connect(l.profile, device.address, callbacks(l, generation))
            timeout(l, 16_000, "设备无响应")
            changed()
        }
    }

    private fun guard(l: Link, action: () -> Unit) {
        try { action() }
        catch (error: BleIssue) { log("operation_exception",l,mapOf("type" to error.javaClass.simpleName,"reason" to error.detail));fail(l, error.detail, error.retryable) }
        catch (_: SecurityException) { log("permission_denied",l);fail(l, "需要附近设备权限", false) }
        catch (error: RuntimeException) { log("operation_exception",l,mapOf("type" to error.javaClass.simpleName));fail(l, "蓝牙通信失败") }
    }

    private fun pollBattery(l: Link, generation: Long) {
        val connection = l.gatt ?: return
        if (l.generation != generation || l.phase != Phase.STREAMING) return
        if (l === meter && meterDetails?.calibrating == true) {
            l.batteryTimer = platform.later(5_000) { pollBattery(l, generation) }
            return
        }
        if (!runCatching { connection.hasBatteryLevel() }.getOrDefault(false)) {
            l.batteryStatus = "设备未提供"
            log("battery_unavailable", l)
            return
        }
        val started = runCatching { connection.readBattery() }.getOrDefault(false)
        l.batteryPending = started
        l.batteryTimer?.cancel()
        if (!started) {
            l.batteryStatus = "暂未读到"
            l.batteryPercent = null
            l.batteryTimer = platform.later(60_000) { pollBattery(l, generation) }
        } else {
            // Keep measurements streaming even if the optional read times out.
            l.batteryTimer = platform.later(15_000) {
                if (l.generation == generation) {
                    l.batteryPending = false
                    l.batteryPercent = null
                    l.batteryStatus = "暂未读到"
                    l.batteryTimer = platform.later(600_000) { pollBattery(l, generation) }
                    changed()
                }
            }
        }
        changed()
    }

    private fun callbacks(l: Link, generation: Long) = object : GattEvents {
        private val callbackAddress=l.device?.address
        private fun current(callback: String = "callback"): Boolean {
            val current=active && generation==l.generation
            if(!current)log("old_callback",l,mapOf("callback" to callback,"callbackGeneration" to generation,"active" to active,"address" to callbackAddress))
            return current
        }
        override fun diagnostic(action: String, fields: Map<String, Any?>) {
            log(action,l,fields+mapOf("callbackGeneration" to generation,"current" to (active && generation==l.generation),"address" to callbackAddress))
        }
        override fun connected() {
            if (!current("connected") || l.phase != Phase.CONNECTING) return
            log("connected",l)
            l.phase = Phase.DISCOVERING
            l.status = "正在识别服务"
            guard(l) { l.gatt!!.discover(); timeout(l, 12_000, "服务识别超时"); changed() }
        }

        override fun disconnected() {
            if (!current("disconnected")) return
            if (riding && l.phase == Phase.STREAMING) {
                l.device?.let { unexpectedDisconnect?.invoke(l.profile.role, it.address) }
            }
            fail(l, "连接中断")
        }

        override fun services(ok: Boolean) {
            if (!current("services") || l.phase != Phase.DISCOVERING) return
            log("discovery_result",l,mapOf("ok" to ok))
            if (!ok) { fail(l, "服务识别失败"); return }
            l.phase = Phase.SUBSCRIBING
            l.status = "正在订阅"
            guard(l) {
                val connection = checkNotNull(l.gatt)
                connection.enableNotifications()
                log("notification_enabled",l)
                connection.writeCccd(byteArrayOf(1, 0))
                log("cccd_write",l,mapOf("value" to "0100"))
                timeout(l, 10_000, "订阅超时")
                changed()
            }
        }

        override fun subscribed(ok: Boolean) {
            if (!current("subscribed") || l.phase != Phase.SUBSCRIBING) return
            log("cccd_result",l,mapOf("ok" to ok))
            if (!ok) { fail(l, "订阅未成功"); return }
            l.phase = Phase.STREAMING
            l.status = "已连接，等待数据"
            timeout(l, 30_000, "未收到数据")
            if (l === meter) {
                val gatt = checkNotNull(l.gatt)
                val branded = l.device?.fouriiii == true || runCatching { gatt.hasFouriiiiService() }.getOrDefault(false)
                val session = PowerMeterManagement(gatt, platform, branded, changed) {
                    val selected = l.device
                    meterDetails?.let { info ->
                        log("power_meter_info", l, mapOf("fouriiii" to info.fouriiii, "model" to info.model,
                            "firmware" to info.firmware, "zeroSupported" to info.zeroSupported))
                    }
                    if (selected != null && !selected.fouriiii && meterDetails?.fouriiii == true) {
                        val identified = selected.copy(fouriiii = true)
                        l.device = identified
                        seen["power" to identified.address]?.let { seen["power" to identified.address] = identified }
                        platform.remember("power", identified)
                    }
                    pollBattery(l, generation)
                }
                management = session
                session.readNext()
            } else pollBattery(l, generation)
            changed()
            // Peripherals may send the first measurement while the CCCD write acknowledgement is in flight.
            val sample = l.earlySample
            l.earlySample = null
            if (sample != null && current("early_notification") && fresh(sample.at, if (l === meter) 5_000 else 8_000)) {
                receive(l, sample.bytes, sample.at)
            }
        }

        override fun battery(level: Int?) {
            if (!current("battery") || l.phase != Phase.STREAMING) return
            l.batteryPending = false
            l.batteryPercent = level?.takeIf { it in 0..100 }
            l.batteryStatus = "暂未读到"
            log("battery_level", l, mapOf("percent" to l.batteryPercent))
            l.batteryTimer?.cancel()
            l.batteryTimer = platform.later(if (level == null) 60_000 else 600_000) { pollBattery(l, generation) }
            changed()
        }

        override fun meterField(field: MeterField, bytes: ByteArray?) {
            if (l === meter && current("device_info")) management?.fieldRead(field, bytes)
        }
        override fun zeroSubscribed(ok: Boolean) {
            if (l === meter && current("calibration_subscribed")) management?.indicationsEnabled(ok && !riding)
        }
        override fun zeroWritten(ok: Boolean) {
            if (l === meter && current("calibration_written")) management?.commandWritten(ok)
        }
        override fun zeroIndication(bytes: ByteArray) {
            if (l === meter && current("calibration_indication")) {
                management?.indication(bytes)
                log("zero_indication", l, mapOf("length" to bytes.size, "result" to meterDetails?.result))
            }
        }
        override fun notification(bytes: ByteArray) { notificationAt(bytes,platform.now()) }
        override fun notificationAt(bytes: ByteArray, receivedAtMs: Long) {
            if (!current("notification")) return
            logReading("notification",l) {
                mapOf("receivedElapsedMs" to receivedAtMs,"length" to bytes.size,
                    "rawHex" to diagnosticHex(bytes),"truncated" to (bytes.size>512))
            }
            when(l.phase) {
                Phase.STREAMING -> receive(l, bytes,receivedAtMs)
                Phase.SUBSCRIBING -> {
                    log("notification_before_ack",l,mapOf("receivedElapsedMs" to receivedAtMs))
                    l.earlySample = EarlySample(bytes.copyOf(),receivedAtMs)
                }
                else -> log("notification_ignored",l,mapOf("receivedElapsedMs" to receivedAtMs))
            }
        }
    }

    private fun receive(l: Link, raw: ByteArray, now: Long = platform.now()) {
        if (l === meter) {
            val frame = BleMeasurements.power(raw) ?: run { log("invalid_packet",l,mapOf("length" to raw.size,"receivedElapsedMs" to now));return }
            lastPower = frame.watts
            if (frame.revolutions != null && frame.crankTime != null) {
                if (crankAt != null && !fresh(crankAt, 5_000)) cadenceTracker.reset()
                lastCadence = cadenceTracker.onPacket(frame.revolutions, frame.crankTime, now)
                crankAt = now
            }
            logReading("measurement",l) { mapOf("receivedElapsedMs" to now,"powerW" to frame.watts,"cadenceRpm" to cadence,
                "cadenceUpdated" to (frame.revolutions!=null),"crankRevolutions" to frame.revolutions,"crankTime1024" to frame.crankTime) }
        } else {
            val frame = BleMeasurements.heartFrame(raw) ?: run { log("invalid_packet",l,mapOf("length" to raw.size,"receivedElapsedMs" to now));return }
            lastHeart = frame.bpm
            if(frame.bpm==null) log("measurement",l,mapOf("receivedElapsedMs" to now,"validHeart" to false))
            else logReading("measurement",l) { mapOf("receivedElapsedMs" to now,"heartBpm" to frame.bpm,"validHeart" to true) }
            if (lastHeart == null) {
                l.staleTimer?.cancel();l.staleTimer=null
                l.sampleAt = null
                l.status = "已连接，等待有效心率"
                timeout(l, 30_000, "心率信号中断")
                changed()
                return
            }
        }
        l.sampleAt = now
        l.staleLogged=false
        staleDeadline(l)
        l.status = "接收中"
        l.failures = 0
        l.attemptsWithoutData=0;l.waitingForUser=false
        timeout(l, 30_000, "信号中断")
        changed()
    }

    private companion object { val MAC = Regex("(?:[0-9A-F]{2}:){5}[0-9A-F]{2}") }
}
