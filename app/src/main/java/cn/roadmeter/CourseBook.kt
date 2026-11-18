package cn.roadmeter

import android.content.Context
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.ext.DefaultHandler2
import java.io.*
import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.UUID
import javax.xml.parsers.SAXParserFactory

internal data class CourseCue(val point: RoutePoint, val name: String)
internal data class BikeCourse(val name: String, val segments: List<List<RoutePoint>>, val cues: List<CourseCue> = emptyList()) {
    val distanceM: Double by lazy { segments.sumOf { segment ->
        var meters = 0.0
        for (i in 1 until segment.size) {
            val a = segment[i - 1]
            val b = segment[i]
            meters += 1000 * weatherDistanceKm(a.lat, a.gpsLongitude(), b.lat, b.gpsLongitude())
        }
        meters
    } }
}

internal data class CourseEntry(val id: String, val name: String, val distanceM: Double)

private const val maxCourseBytes = 16 * 1024 * 1024
private const val maxCoursePoints = 100_000
private const val maxCourseSegments = 4096
private const val maxCourseCues = 2000
private const val maxNameLength = 256
private const val gpx11 = "http://www.topografix.com/GPX/1/1"
private const val gpx10 = "http://www.topografix.com/GPX/1/0"

private fun hasCourseLine(segments: List<List<RoutePoint>>) = segments.any { segment ->
    segment.size >= 2 && segment.any { it != segment.first() }
}

/** Streaming GPX I/O. Streams belong to the caller (typically a Storage Access Framework document). */
internal object CourseGpx {
    fun read(input: InputStream, fallbackName: String): BikeCourse {
        val boundedInput = object : FilterInputStream(input) {
            var bytes = 0L
            fun counted(n: Int): Int {
                if (n > 0) bytes += n
                if (bytes > maxCourseBytes) throw IOException("GPX 超过 16 MB，请按行程拆分后导入。")
                return n
            }
            override fun read(): Int = super.read().also { if (it != -1) counted(1) }
            override fun read(b: ByteArray, off: Int, len: Int) = counted(super.read(b, off, len))
            override fun close() = Unit
        }
        val handler = CourseHandler()
        try {
            val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
            val reader = factory.newSAXParser().xmlReader
            reader.setFeature("http://xml.org/sax/features/external-general-entities", false)
            reader.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            reader.setProperty("http://xml.org/sax/properties/lexical-handler", handler)
            reader.contentHandler = handler
            reader.errorHandler = handler
            reader.entityResolver = handler
            reader.parse(InputSource(boundedInput))
        } catch (e: SAXException) {
            throw IOException("GPX 内容不完整或格式有误，请重新导出文件。", e)
        }
        return handler.finish(fallbackName)
    }

    fun write(course: BikeCourse, output: OutputStream) {
        require(course.name.isNotBlank()) { "请先为路书命名。" }
        val name = xmlName(course.name)
        require(course.segments.size <= maxCourseSegments && course.cues.size <= maxCourseCues) { "路线段或提示点过多，请按行程拆分。" }
        require(course.segments.sumOf { it.size.toLong() } + course.cues.size <= maxCoursePoints) { "路书超过 10 万个点，请按行程拆分。" }
        require(hasCourseLine(course.segments)) { "路书需要一段至少包含两个不同位置的路线。" }
        course.segments.forEach { segment -> segment.forEach(::checkPoint) }
        val cueNames = course.cues.map { cue ->
            checkPoint(cue.point)
            require(cue.name.isNotBlank()) { "路书提示点缺少名称。" }
            xmlName(cue.name)
        }
        val boundedOutput = object : OutputStream() {
            var bytes = 0L
            override fun write(b: ByteArray, off: Int, len: Int) {
                bytes += len
                if (bytes > maxCourseBytes) throw IOException("路书超过 16 MB，请按行程拆分。")
                output.write(b, off, len)
            }
            override fun write(b: Int) = write(byteArrayOf(b.toByte()))
            override fun flush() = output.flush()
        }
        val writer = boundedOutput.bufferedWriter(Charsets.UTF_8)
        writer.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx xmlns=\"$gpx11\" version=\"1.1\" creator=\"踏风\">\n")
        writer.write("<metadata><name>$name</name></metadata>\n")
        course.cues.forEachIndexed { index, cue ->
            writer.write("<wpt ${coordinates(cue.point)}><name>${cueNames[index]}</name></wpt>\n")
        }
        writer.write("<trk><name>$name</name>\n")
        for (segment in course.segments) {
            if (segment.isEmpty()) continue
            writer.write("<trkseg>\n")
            for (point in segment) writer.write("<trkpt ${coordinates(point)}/>\n")
            writer.write("</trkseg>\n")
        }
        writer.write("</trk></gpx>\n")
        writer.flush()
    }

    private fun checkPoint(point: RoutePoint) {
        require(validWeatherCoordinates(point.lat, point.gpsLongitude())) { "路书包含无效的经纬度。" }
    }

    private fun coordinates(point: RoutePoint): String {
        // xsd:decimal does not accept scientific notation. GPX's longitude interval excludes +180.
        val lon = point.gpsLongitude().let { if (it == 180.0) -180.0 else it }
        fun number(x: Double) = BigDecimal.valueOf(x).stripTrailingZeros().toPlainString()
        return "lat=\"${number(point.lat)}\" lon=\"${number(lon)}\""
    }

    private fun xmlName(name: String): String {
        require(name.length <= maxNameLength) { "路书或提示点名称超过 256 个字符，请缩短名称。" }
        val valid = name.codePoints().allMatch {
            it in 0x20..0xd7ff || it in 0xe000..0xfffd || it in 0x10000..0x10ffff || it == 9 || it == 10 || it == 13
        }
        require(valid) { "路书名称中含有无法保存的字符。" }
        return name.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\r", "&#13;")
    }
}

private enum class GpxTag { ROOT, METADATA, TRACK, SEGMENT, ROUTE, TRACK_POINT, ROUTE_POINT, WAYPOINT, NAME, OTHER }

private class CourseHandler : DefaultHandler2() {
    private val path = ArrayList<GpxTag>()
    private var namespace = ""
    private val tracks = mutableListOf<List<RoutePoint>>()
    private val routes = mutableListOf<List<RoutePoint>>()
    private val waypoints = mutableListOf<CourseCue>()
    private val routeCues = mutableListOf<CourseCue>()
    private var activeSegment: MutableList<RoutePoint>? = null
    private var activePoint: RoutePoint? = null
    private var pointName: String? = null
    private var fileName: String? = null
    private var trackName: String? = null
    private var routeName: String? = null
    private var nameText: StringBuilder? = null
    private var points = 0

    override fun startDTD(name: String?, publicId: String?, systemId: String?) {
        throw IOException("GPX 含有不支持的文档类型声明，请重新导出标准 GPX。")
    }
    override fun resolveEntity(publicId: String?, systemId: String?): InputSource {
        throw IOException("GPX 含有外部引用，请重新导出标准 GPX。")
    }

    override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
        if (path.size >= 64) throw IOException("GPX 层级过深，请重新导出标准 GPX。")
        val parent = path.lastOrNull()
        val tag = when {
            parent == null -> {
                if (localName != "gpx" || uri !in setOf("", gpx10, gpx11)) throw IOException("请选择 GPX 路书文件。")
                val version = attributes.getValue("version")
                if (version != null && version != "1.0" && version != "1.1") throw IOException("支持 GPX 1.0 和 1.1，请重新导出。")
                namespace = uri
                GpxTag.ROOT
            }
            uri != namespace -> GpxTag.OTHER
            parent == GpxTag.ROOT && localName == "metadata" -> GpxTag.METADATA
            parent == GpxTag.ROOT && localName == "trk" -> GpxTag.TRACK
            parent == GpxTag.ROOT && localName == "rte" -> GpxTag.ROUTE
            parent == GpxTag.ROOT && localName == "wpt" -> GpxTag.WAYPOINT
            parent == GpxTag.TRACK && localName == "trkseg" -> GpxTag.SEGMENT
            parent == GpxTag.SEGMENT && localName == "trkpt" -> GpxTag.TRACK_POINT
            parent == GpxTag.ROUTE && localName == "rtept" -> GpxTag.ROUTE_POINT
            localName == "name" && parent in nameParents -> GpxTag.NAME
            else -> GpxTag.OTHER
        }
        path.add(tag)
        when (tag) {
            GpxTag.SEGMENT, GpxTag.ROUTE -> {
                if (tracks.size + routes.size >= maxCourseSegments) throw IOException("GPX 超过 4096 个路段，请按行程拆分。")
                val segment = mutableListOf<RoutePoint>()
                (if (tag == GpxTag.SEGMENT) tracks else routes).add(segment)
                activeSegment = segment
            }
            GpxTag.WAYPOINT, GpxTag.ROUTE_POINT, GpxTag.TRACK_POINT -> {
                if (++points > maxCoursePoints) throw IOException("GPX 超过 10 万个点，请按行程拆分。")
                val lat = attributes.getValue("lat")?.toDoubleOrNull()
                val lon = attributes.getValue("lon")?.toDoubleOrNull()
                if (lat == null || lon == null || !validWeatherCoordinates(lat, lon)) throw IOException("第 ${points} 个位置的经纬度无效，请检查原文件。")
                val point = RoutePoint(lat, if (lon == 180.0) -180.0 else lon)
                if (tag != GpxTag.WAYPOINT) activeSegment?.add(point)
                if (tag != GpxTag.TRACK_POINT) { activePoint = point; pointName = null }
            }
            GpxTag.NAME -> nameText = StringBuilder()
            else -> Unit
        }
    }

    override fun characters(ch: CharArray, start: Int, length: Int) {
        if (path.lastOrNull() != GpxTag.NAME) return
        val text = nameText ?: return
        if (text.length + length > maxNameLength) throw IOException("GPX 中有名称超过 256 个字符，请缩短后导入。")
        text.append(ch, start, length)
    }

    override fun endElement(uri: String, localName: String, qName: String) {
        when (path.removeAt(path.lastIndex)) {
            GpxTag.NAME -> {
                val name = nameText?.toString()?.takeIf { it.isNotBlank() }
                nameText = null
                if (name != null) when (path.lastOrNull()) {
                    GpxTag.ROOT, GpxTag.METADATA -> if (fileName == null) fileName = name
                    GpxTag.TRACK -> if (trackName == null) trackName = name
                    GpxTag.ROUTE -> if (routeName == null) routeName = name
                    GpxTag.WAYPOINT, GpxTag.ROUTE_POINT -> pointName = name
                    else -> Unit
                }
            }
            GpxTag.WAYPOINT, GpxTag.ROUTE_POINT -> {
                val point = activePoint
                val name = pointName
                if (point != null && name != null) {
                    if (waypoints.size + routeCues.size >= maxCourseCues) throw IOException("GPX 超过 2000 个提示点，请按行程拆分。")
                    (if (path.lastOrNull() == GpxTag.ROUTE) routeCues else waypoints).add(CourseCue(point, name))
                }
                activePoint = null
                pointName = null
            }
            GpxTag.ROUTE, GpxTag.SEGMENT -> activeSegment = null
            else -> Unit
        }
    }

    fun finish(fallback: String): BikeCourse {
        // Many planners export the track plus a sparse route representing the same ride.
        val useTracks = hasCourseLine(tracks)
        val segments = (if (useTracks) tracks else routes).filter { it.isNotEmpty() }
        if (!hasCourseLine(segments)) throw IOException("文件中没有可骑行的路线，需要同一路段内至少两个不同位置。")
        val fallbackTitle = fallback.trim().let { if (it.endsWith(".gpx", ignoreCase = true)) it.dropLast(4) else it }
            .trim().take(maxNameLength).ifBlank { "未命名路书" }
        val waypointSet = waypoints.toHashSet()
        val cues = waypoints + routeCues.filterNot { it in waypointSet }
        if (segments.sumOf { it.size } + cues.size > maxCoursePoints) throw IOException("路线和提示点合计超过 10 万个，请按行程拆分。")
        return BikeCourse(fileName ?: (if (useTracks) trackName else routeName) ?: fallbackTitle, segments, cues)
    }

    companion object {
        private val nameParents = setOf(GpxTag.ROOT, GpxTag.METADATA, GpxTag.TRACK, GpxTag.ROUTE, GpxTag.WAYPOINT, GpxTag.ROUTE_POINT)
    }
}

/** A small header and GPX payload share one atomic file, so the catalogue and geometry cannot diverge. */
internal class CourseLibrary(appFilesDir: File) {
    constructor(context: Context) : this(context.applicationContext.filesDir)
    private val directory = File(appFilesDir, "course-library-v1")

    fun list(): List<CourseEntry> = directory.listFiles()?.mapNotNull { file ->
        if (!file.isFile || file.extension != "course" || !validId.matches(file.nameWithoutExtension)) return@mapNotNull null
        try {
            DataInputStream(file.inputStream()).use { readHeader(it, file.nameWithoutExtension) }
        } catch (_: IOException) { null }
    }?.sortedWith(compareBy<CourseEntry> { it.name }.thenBy { it.id }).orEmpty()

    fun load(id: String): BikeCourse? {
        if (!validId.matches(id)) return null
        return try {
            DataInputStream(File(directory, "$id.course").inputStream().buffered()).use {
                val entry = readHeader(it, id)
                CourseGpx.read(it, entry.name)
            }
        } catch (_: FileNotFoundException) { null }
    }

    fun save(course: BikeCourse): CourseEntry {
        require(course.name.isNotBlank() && course.name.length <= maxNameLength) { "请使用 1 至 256 个字符为路书命名。" }
        val distance = course.distanceM
        require(distance.isFinite() && distance > 0) { "路线长度无效，请检查是否包含两个不同的位置。" }
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) throw IOException("暂时无法打开路书库。")
        val pending = File.createTempFile("import-", ".tmp", directory)
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            FileOutputStream(pending).use { file ->
                val out = DataOutputStream(file.buffered())
                out.writeInt(magic)
                out.writeUTF(course.name)
                out.writeDouble(distance)
                CourseGpx.write(course, DigestOutputStream(out, digest))
                out.flush()
                file.fd.sync()
            }
            val hash = digest.digest()
            val id = contentId(hash)
            val entry = CourseEntry(id, course.name, distance)
            val destination = File(directory, "$id.course")
            if (destination.isFile) return entry
            // Earlier library files use random v4 UUIDs. Keep their IDs (including any active selection).
            for (candidate in list()) {
                if (candidate.id[14] != '4' || candidate.name != course.name || candidate.distanceM != distance) continue
                val same = try {
                    DataInputStream(File(directory, "${candidate.id}.course").inputStream().buffered()).use { input ->
                        readHeader(input, candidate.id)
                        val prior = MessageDigest.getInstance("SHA-256")
                        val block = ByteArray(8192)
                        var n = input.read(block)
                        while (n != -1) { prior.update(block, 0, n); n = input.read(block) }
                        MessageDigest.isEqual(hash, prior.digest())
                    }
                } catch (_: FileNotFoundException) { false }
                if (same) return candidate
            }
            synchronized(publishLock) {
                // Another importer can publish the same content while this one reads legacy entries.
                if (!destination.isFile) Files.move(pending.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
            }
            return entry
        } finally { pending.delete() }
    }

    fun remove(id: String): Boolean = validId.matches(id) && File(directory, "$id.course").delete()

    private fun readHeader(input: DataInputStream, id: String): CourseEntry {
        if (input.readInt() != magic) throw IOException("此路书记录无法读取。")
        val name = input.readUTF()
        val distance = input.readDouble()
        if (name.isBlank() || !distance.isFinite() || distance <= 0) throw IOException("此路书记录无法读取。")
        return CourseEntry(id, name, distance)
    }

    companion object {
        private val publishLock = Any()
        private const val magic = 0x54464331 // TFC1
        private val validId = Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")
        private fun contentId(digest: ByteArray): String {
            val bytes = digest.copyOf(16)
            bytes[6] = ((bytes[6].toInt() and 15) or 0x80).toByte()
            bytes[8] = ((bytes[8].toInt() and 63) or 0x80).toByte()
            val bits = ByteBuffer.wrap(bytes)
            return UUID(bits.long, bits.long).toString()
        }
    }
}
