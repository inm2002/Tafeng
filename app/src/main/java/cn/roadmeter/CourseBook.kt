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
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.UUID
import javax.xml.parsers.SAXParserFactory

internal data class CourseCue(val point: RoutePoint, val name: String)
internal data class BikeCourse(val name: String, val segments: List<List<RoutePoint>>, val cues: List<CourseCue> = emptyList(),
                              val pauseJoins:Map<Int,Long> = emptyMap()) {
    // Compose can key profile work by instance without hashing a long GPX or changing route identity.
    val profileKey = Any()
    val embeddedElevations: List<List<Double?>>? by lazy { embeddedProfile(segments) }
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

internal data class CourseEntry @JvmOverloads constructor(
    val id: String, val name: String, val distanceM: Double, val category: String = "",
    val legacyGeometry: Boolean = false, val mayUseRecordedSource: Boolean = legacyGeometry
)

internal data class CourseListing(val entries: List<CourseEntry>, val incomplete: Boolean)

private const val maxCourseBytes = 16 * 1024 * 1024
private const val maxCoursePoints = 100_000
private const val maxCourseSegments = 4096
private const val maxCourseCues = 2000
internal const val maxCourseNameLength = 256
private const val gpx11 = "http://www.topografix.com/GPX/1/1"
private const val gpx10 = "http://www.topografix.com/GPX/1/0"
private const val courseExtension="urn:tafeng:course:1"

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

    // Sharing, diagnostics and route identity use the original geometry-only representation.
    fun write(course: BikeCourse, output: OutputStream) = write(course,output,null)

    // The private library and an explicit file export retain the GPX's own elevations.
    fun writeWithElevations(course: BikeCourse, output: OutputStream) = write(course, output, course.embeddedElevations)

    private fun write(course: BikeCourse, output: OutputStream, heights:List<List<Double?>>?) {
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
        for ((i,segment) in course.segments.withIndex()) {
            if (segment.isEmpty()) continue
            writer.write("<trkseg>\n")
            for ((j,point) in segment.withIndex()) {
                val elevation = heights?.get(i)?.get(j)
                if (elevation==null) writer.write("<trkpt ${coordinates(point)}/>\n")
                else writer.write("<trkpt ${coordinates(point)}><ele>${number(elevation)}</ele></trkpt>\n")
            }
            course.validPauseJoin(i)?.let { duration ->
                writer.write("<extensions><tf:autoPause xmlns:tf=\"$courseExtension\" durationMs=\"$duration\"/></extensions>\n")
            }
            writer.write("</trkseg>\n")
        }
        writer.write("</trk></gpx>\n")
        writer.flush()
    }

    private fun checkPoint(point: RoutePoint) {
        require(validWeatherCoordinates(point.lat, point.gpsLongitude())) { "路书包含无效的经纬度。" }
    }

    private fun number(x: Double) = BigDecimal.valueOf(x).stripTrailingZeros().toPlainString()

    private fun coordinates(point: RoutePoint): String {
        // xsd:decimal does not accept scientific notation. GPX's longitude interval excludes +180.
        val lon = point.gpsLongitude().let { if (it == 180.0) -180.0 else it }
        return "lat=\"${number(point.lat)}\" lon=\"${number(lon)}\""
    }

    private fun xmlName(name: String): String {
        require(name.length <= maxCourseNameLength) { "路书或提示点名称超过 256 个字符，请缩短名称。" }
        val valid = name.codePoints().allMatch {
            it in 0x20..0xd7ff || it in 0xe000..0xfffd || it in 0x10000..0x10ffff || it == 9 || it == 10 || it == 13
        }
        require(valid) { "路书名称中含有无法保存的字符。" }
        return name.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\r", "&#13;")
    }
}

private enum class GpxTag { ROOT, METADATA, TRACK, SEGMENT, ROUTE, TRACK_POINT, ROUTE_POINT, WAYPOINT, NAME, ELEVATION, SEGMENT_EXTENSIONS, OTHER }

private class CourseHandler : DefaultHandler2() {
    private val path = ArrayList<GpxTag>()
    private var namespace = ""
    private val tracks = mutableListOf<List<RoutePoint>>()
    private val pauses=mutableMapOf<Int,Long>()
    private var firstSegmentInTrack=0
    private val routes = mutableListOf<List<RoutePoint>>()
    private val waypoints = mutableListOf<CourseCue>()
    private val routeCues = mutableListOf<CourseCue>()
    private var activeSegment: MutableList<RoutePoint>? = null
    private var activeHeights: MutableList<Double?>? = null
    private var elevationText: StringBuilder? = null
    private var seenElevation = false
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
        if (parent==GpxTag.ELEVATION) elevationText=null
        val tag = when {
            parent == null -> {
                if (localName != "gpx" || uri !in setOf("", gpx10, gpx11)) throw IOException("请选择 GPX 路书文件。")
                val version = attributes.getValue("version")
                if (version != null && version != "1.0" && version != "1.1") throw IOException("支持 GPX 1.0 和 1.1，请重新导出。")
                namespace = uri
                GpxTag.ROOT
            }
            uri==courseExtension && parent==GpxTag.SEGMENT_EXTENSIONS && localName=="autoPause" -> {
                if(tracks.lastIndex>firstSegmentInTrack) attributes.getValue("durationMs")?.toLongOrNull()?.let {pauses[tracks.lastIndex]=it}
                GpxTag.OTHER
            }
            uri != namespace -> GpxTag.OTHER
            parent == GpxTag.ROOT && localName == "metadata" -> GpxTag.METADATA
            parent == GpxTag.ROOT && localName == "trk" -> GpxTag.TRACK
            parent == GpxTag.ROOT && localName == "rte" -> GpxTag.ROUTE
            parent == GpxTag.ROOT && localName == "wpt" -> GpxTag.WAYPOINT
            parent == GpxTag.TRACK && localName == "trkseg" -> GpxTag.SEGMENT
            parent == GpxTag.SEGMENT && localName == "trkpt" -> GpxTag.TRACK_POINT
            parent == GpxTag.SEGMENT && localName == "extensions" -> GpxTag.SEGMENT_EXTENSIONS
            parent == GpxTag.ROUTE && localName == "rtept" -> GpxTag.ROUTE_POINT
            (parent==GpxTag.TRACK_POINT || parent==GpxTag.ROUTE_POINT) && localName=="ele" -> GpxTag.ELEVATION
            localName == "name" && parent in nameParents -> GpxTag.NAME
            else -> GpxTag.OTHER
        }
        path.add(tag)
        when (tag) {
            GpxTag.TRACK -> firstSegmentInTrack=tracks.size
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
                if (tag != GpxTag.WAYPOINT) {
                    activeSegment?.add(point)
                    activeHeights?.add(null)
                    seenElevation=false
                }
                if (tag != GpxTag.TRACK_POINT) { activePoint = point; pointName = null }
            }
            GpxTag.NAME -> nameText = StringBuilder()
            GpxTag.ELEVATION -> {
                elevationText=if(seenElevation) null else StringBuilder()
                seenElevation=true
            }
            else -> Unit
        }
    }

    override fun characters(ch: CharArray, start: Int, length: Int) {
        if(path.lastOrNull()==GpxTag.ELEVATION) {
            val text=elevationText ?: return
            if(length>32-text.length)elevationText=null else text.append(ch,start,length)
            return
        }
        if (path.lastOrNull() != GpxTag.NAME) return
        val text = nameText ?: return
        if (text.length + length > maxCourseNameLength) throw IOException("GPX 中有名称超过 256 个字符，请缩短后导入。")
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
            GpxTag.ELEVATION -> {
                val segment=activeSegment ?: return
                val heights=activeHeights ?: MutableList<Double?>(segment.size){null}.also { activeHeights=it }
                val raw=elevationText?.toString()?.trim()
                heights[segment.lastIndex]=raw?.takeIf { decimalElevation.matches(it) }
                    ?.toDoubleOrNull()?.takeIf { it in -500.0..9000.0 }
                elevationText=null
            }
            GpxTag.ROUTE, GpxTag.SEGMENT -> {
                activeHeights?.let { heights ->
                    val parts=if (path.lastOrNull()==GpxTag.TRACK) tracks else routes
                    parts[parts.lastIndex]=ElevatedLine(parts.last(),heights)
                }
                activeHeights=null
                activeSegment=null
            }
            else -> Unit
        }
    }

    fun finish(fallback: String): BikeCourse {
        // Many planners export the track plus a sparse route representing the same ride.
        val useTracks = hasCourseLine(tracks)
        val segments = (if (useTracks) tracks else routes).filter { it.isNotEmpty() }
        if (!hasCourseLine(segments)) throw IOException("文件中没有可骑行的路线，需要同一路段内至少两个不同位置。")
        val fallbackTitle = fallback.trim().let { if (it.endsWith(".gpx", ignoreCase = true)) it.dropLast(4) else it }
            .trim().take(maxCourseNameLength).ifBlank { "未命名路书" }
        val waypointSet = waypoints.toHashSet()
        val cues = waypoints + routeCues.filterNot { it in waypointSet }
        if (segments.sumOf { it.size } + cues.size > maxCoursePoints) throw IOException("路线和提示点合计超过 10 万个，请按行程拆分。")
        val name=fileName ?: (if (useTracks) trackName else routeName) ?: fallbackTitle
        if(!useTracks || pauses.isEmpty())return BikeCourse(name,segments,cues)
        val original=BikeCourse(name,tracks,cues,pauses)
        val valid=mutableMapOf<Int,Long>()
        var newIndex=0
        for(i in tracks.indices)if(tracks[i].isNotEmpty()) {
            original.validPauseJoin(i)?.let { valid[newIndex]=it }
            newIndex++
        }
        return BikeCourse(name,segments,cues,valid)
    }

    companion object {
        private val decimalElevation=Regex("""[+-]?(?:\d+(?:\.\d*)?|\.\d+)""")
        private val nameParents = setOf(GpxTag.ROOT, GpxTag.METADATA, GpxTag.TRACK, GpxTag.ROUTE, GpxTag.WAYPOINT, GpxTag.ROUTE_POINT)
    }
}

/** A small header and GPX payload share one atomic file, so the catalogue and geometry cannot diverge. */
internal class CourseLibrary(appFilesDir: File, private val terrainDir:File?) {
    constructor(appFilesDir:File):this(appFilesDir,null)
    constructor(context: Context) : this(context.applicationContext.filesDir,TerrainElevationStore.directory(context))
    private val directory = File(appFilesDir, "course-library-v1")
    private data class Opened(val entry:CourseEntry,val revision:Long,val segment:Boolean,val course:BikeCourse,
                              val generation:Long)
    private data class Stored(val format: Int, val originalName: String, val course: BikeCourse)
    @Volatile private var opened:Opened?=null
    private val lengths=java.util.concurrent.ConcurrentHashMap<Pair<String,Boolean>,Pair<Long,Double>>()
    internal fun <T> withStableEntries(action: () -> T): T = synchronized(publishLock, action)

    /** A killed writer can leave a partial GPX in an otherwise empty library. Never
     * remove anything when even one entry is unknown, in use or a published course. */
    internal fun prepareEmptyForRestore(): Boolean = withStableEntries {
        val path = directory.toPath()
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return@withStableEntries true
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) return@withStableEntries false
        val files = directory.canonicalFile.listFiles() ?: return@withStableEntries false
        if (files.any { !temporaryName.matches(it.name) || it in activeImports ||
                !Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS) }) return@withStableEntries false
        files.all { it.delete() }
    }

    fun list(): List<CourseEntry> = listing().entries

    /** An uninitialized library is empty. A broken entry must not hide other readable courses. */
    fun listing(): CourseListing {
        val files = directory.listFiles() ?: return CourseListing(emptyList(), directory.exists())
        var incomplete = false
        val entries = files.mapNotNull { file ->
            if (!file.isFile || file.extension != "course" || !validId.matches(file.nameWithoutExtension)) return@mapNotNull null
            try {
                DataInputStream(file.inputStream()).use { readHeader(it, file.nameWithoutExtension) }
            } catch (_: IOException) {
                incomplete = true
                null
            }
        }.sortedWith(compareBy<CourseEntry> { it.name }.thenBy { it.id })
        return CourseListing(entries, incomplete)
    }

    fun get(id: String): CourseEntry? {
        if (!validId.matches(id)) return null
        return try {
            DataInputStream(File(directory, "$id.course").inputStream().buffered()).use { readHeader(it, id) }
        } catch (_: FileNotFoundException) { null }
    }

    fun load(id: String): BikeCourse? = readCourse(id)?.course

    /** Resolve older routes on demand; library thumbnails and saved race results keep their original geometry. */
    fun loadForNavigation(context:Context,id:String,segment:Boolean=false):BikeCourse? =
        resolveForNavigation(id, segment, OfflineMaps.get(context).catalogRevision.value,
            derive = { derivedStoredCourse(context, it) },
            lookup = { course, original -> legacyCourseGeometry(context, course, original) })

    internal fun resolveForNavigation(id: String, segment: Boolean, revision: Long,
                                     derive: (BikeCourse) -> BikeCourse,
                                     lookup: (BikeCourse, String?) -> BikeCourse): BikeCourse? {
        val generation=profileGeneration
        val entry=get(id) ?: return null
        opened?.takeIf {it.entry==entry && it.segment==segment && it.revision==revision &&
            it.generation==generation}?.let {return it.course}
        val (format, originalName, raw)=readCourse(id) ?: return null
        // TFC3 also contains imported GPX and personal segments. Never reinterpret a timed
        // segment or an explicitly marked route using manual breaks from a saved activity.
        val needsSource = !segment && when (format) {
            originalHeader, editableHeader -> raw.segments.size > 1 && raw.cues.isEmpty()
            historyHeader -> raw.canRecoverManualStops()
            else -> false
        }
        val course=when {
            raw.segments.size<2->raw
            segment && entry.legacyGeometry -> legacySegmentGeometry(raw, derive)
            segment->raw
            needsSource -> lookup(raw, originalName.takeIf { format == historyHeader })
            else->derive(raw)
        }
        // A source ride may be removed or a second exact match added independently of map updates.
        if (!needsSource) {
            if(entry.legacyGeometry)lengths[entry.id to segment]=revision to course.distanceM
            opened=Opened(entry,revision,segment,course,generation)
        }
        return course
    }

    fun displayDistance(context:Context,entry:CourseEntry,segment:Boolean):Double? {
        if(!entry.legacyGeometry)return entry.distanceM
        val revision=OfflineMaps.get(context).catalogRevision.value
        return lengths[entry.id to segment]?.takeIf {it.first==revision}?.second
            ?: loadForNavigation(context,entry.id,segment)?.distanceM
    }

    private fun readCourse(id: String): Stored? {
        if (!validId.matches(id)) return null
        return try {
            DataInputStream(File(directory, "$id.course").inputStream().buffered()).use {
                val format=it.readInt()
                val entry = readHeader(it, id,format)
                val gpx = CourseGpx.read(it, entry.name)
                Stored(format, gpx.name, gpx.copy(name = entry.name))
            }
        } catch (_: FileNotFoundException) { null }
    }

    /** The library can keep an existing profile even when a reimport supplies different heights.
     * Reuse the published payload if it is already in memory. Header-only hits and older
     * multi-part routes still need the regular navigation loader, outside the publish lock. */
    fun saveForNavigation(course: BikeCourse, reopen: (String) -> BikeCourse?): Pair<CourseEntry, BikeCourse> {
        val (entry, payload) = publish(course, "", false)
        val selected = payload?.takeUnless { it.segments.size > 1 && (entry.mayUseRecordedSource || it.pauseJoins.isNotEmpty()) }
            ?: reopen(entry.id) ?: throw IOException("原路书无法读取。")
        return entry to selected
    }

    fun save(course: BikeCourse): CourseEntry = publish(course, "", false).entry

    fun saveReversed(source: CourseEntry, course: BikeCourse, name: String, category: String): CourseEntry {
        val title = name.trim()
        val label = category.trim()
        validateDetails(title, label)
        require(title != source.name) { "请为反向路书起一个不同的名字。" }
        return publish(course.reversedRoute(title), label, true).entry
    }

    private fun writeEntry(file:File, format:Int, title:String, distance:Double, category:String,
                           payload:BikeCourse, identity:MessageDigest?=null) {
        FileOutputStream(file).use { stream ->
            val out = DataOutputStream(stream.buffered())
            out.writeInt(format)
            out.writeUTF(title)
            out.writeDouble(distance)
            if (format!=originalHeader) out.writeUTF(category)
            if(identity==null) CourseGpx.writeWithElevations(payload,out)
            else if(payload.embeddedElevations==null) CourseGpx.write(payload,DigestOutputStream(out,identity))
            else {
                CourseGpx.writeWithElevations(payload,out)
                // Preserve the pre-elevation content key without buffering a second GPX in RAM.
                CourseGpx.write(payload,object:OutputStream() {
                    override fun write(b:Int) = identity.update(b.toByte())
                    override fun write(bytes:ByteArray,off:Int,len:Int) = identity.update(bytes,off,len)
                })
            }
            out.flush()
            stream.fd.sync()
        }
    }

    private data class Published(val entry: CourseEntry, val payload: BikeCourse?)

    private fun publish(course: BikeCourse, category: String, newCopy: Boolean): Published {
        require(course.name.isNotBlank() && course.name.length <= maxCourseNameLength) { "请使用 1 至 256 个字符为路书命名。" }
        val distance = course.distanceM
        require(distance.isFinite() && distance > 0) { "路线长度无效，请检查是否包含两个不同的位置。" }
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) throw IOException("暂时无法打开路书库。")
        val digest = MessageDigest.getInstance("SHA-256")
        // Edits hold publishLock throughout. Imports stream large files outside it.
        val pending = withStableEntries {
            File.createTempFile("import-", ".tmp", directory.canonicalFile).also { activeImports.add(it) }
        }
        fun duplicate(entry: CourseEntry, loaded: Stored? = null): Published {
            require(!newCopy) { "这份路书已存在，请换个名称。" }
            if (course.embeddedElevations == null) return Published(entry, loaded?.course)
            val old = loaded ?: readCourse(entry.id) ?: throw IOException("原路书无法读取。")
            // An explicit reimport can supply missing heights. Preserve all user edits, the
            // original identity and any existing usable profile, including legacy UUIDs.
            if (old.course.embeddedElevations != null || old.course.copy(name = course.name) != course)
                return Published(entry, old.course)
            writeEntry(pending,old.format,entry.name,entry.distanceM,entry.category,course.copy(name=old.originalName))
            Files.move(pending.toPath(),File(directory,"${entry.id}.course").toPath(),
                StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            profileGeneration++
            return Published(entry, course.copy(name = entry.name))
        }
        try {
            writeEntry(pending,currentHeader,course.name,distance,category,course,digest)
            val hash = digest.digest()
            val id = contentId(hash)
            val entry = CourseEntry(id, course.name, distance, category)
            val destination = File(directory, "$id.course")
            synchronized(publishLock) {
                get(id)?.let { return duplicate(it) }
                for (candidate in list()) {
                    if (newCopy && candidate.name == course.name && candidate.category == category) return duplicate(candidate)
                    if (candidate.distanceM != distance) continue
                    // Older random IDs have no geometry hash. Compare the original title too,
                    // since changing a display name leaves the original GPX title intact.
                    if (candidate.id[14]!='4' && candidate.name!=course.name) continue
                    val saved=try {
                        readCourse(candidate.id)
                    } catch (_: IOException) {
                        // An unreadable entry must not prevent importing another route.
                        null
                    } ?: continue
                    if ((candidate.name==course.name || saved.originalName==course.name) &&
                        saved.course.copy(name=course.name)==course) return duplicate(candidate, saved)
                }
                // A freshly imported course can reuse the content ID of a previously removed one.
                terrainDir?.let { TerrainElevationStore.forgetRoute(it,id) }
                Files.move(pending.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
            }
            return Published(entry, course)
        } finally {
            withStableEntries {
                activeImports.remove(pending)
                pending.delete()
            }
        }
    }

    private fun validateDetails(title: String, label: String) {
        require(title.length in 1..maxCourseNameLength) { "名称须为 1 至 256 个字符。" }
        require(label.length <= 40) { "分类名称最多 40 个字符。" }
        require(listOf(title, label).all { text -> text.codePoints().allMatch {
            !Character.isISOControl(it) && it != 0x2028 && it != 0x2029 &&
                (it in 0x20..0xd7ff || it in 0xe000..0xfffd || it in 0x10000..0x10ffff)
        } }) { "名称和分类须为单行文字。" }
    }

    fun updateDetails(id: String, name: String, category: String): CourseEntry = synchronized(publishLock) {
        val title = name.trim()
        val label = category.trim()
        validateDetails(title, label)
        val old = get(id) ?: throw IOException("这条路线已移除。")
        val entry = old.copy(name = title, category = label)
        if (old == entry) return@synchronized old
        val destination = File(directory, "$id.course")
        val pending = File.createTempFile("edit-", ".tmp", directory)
        try {
            DataInputStream(destination.inputStream().buffered()).use { input ->
                val format=input.readInt()
                readHeader(input, id,format)
                FileOutputStream(pending).use { file ->
                    val out = DataOutputStream(file.buffered())
                    out.writeInt(if(format==originalHeader)editableHeader else format)
                    out.writeUTF(entry.name)
                    out.writeDouble(entry.distanceM)
                    out.writeUTF(entry.category)
                    // Keep the original GPX bytes for stable IDs and duplicate detection.
                    input.copyTo(out)
                    out.flush()
                    file.fd.sync()
                }
            }
            Files.move(pending.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            entry
        } finally { pending.delete() }
    }

    fun remove(id: String): Boolean = synchronized(publishLock) {
        val removed=validId.matches(id) && File(directory, "$id.course").delete()
        if(removed) {
            profileGeneration++
            terrainDir?.let { TerrainElevationStore.forgetRoute(it,id) }
        }
        removed
    }

    private fun readHeader(input: DataInputStream, id: String,format:Int=input.readInt()): CourseEntry {
        if (format !in originalHeader..currentHeader) throw IOException("此路书记录无法读取。")
        val name = input.readUTF()
        val distance = input.readDouble()
        if (name.isBlank() || !distance.isFinite() || distance <= 0) throw IOException("此路书记录无法读取。")
        val category = if (format != originalHeader) input.readUTF() else ""
        return CourseEntry(id, name, distance, category, format < historyHeader, format < currentHeader)
    }

    companion object {
        private val publishLock = Any()
        private val activeImports = mutableSetOf<File>()
        private val temporaryName = Regex("""(?:import|edit)-[0-9]+\.tmp""")
        // A reimport can change a payload without changing any header fields. Writes hold publishLock.
        @Volatile private var profileGeneration = 0L
        private const val originalHeader = 0x54464331 // TFC1
        private const val editableHeader = 0x54464332 // TFC2
        private const val historyHeader = 0x54464333 // TFC3: 1.1.1 omitted manual pauses from saved GPX
        private const val currentHeader = 0x54464334 // TFC4: stored breaks are authoritative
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
