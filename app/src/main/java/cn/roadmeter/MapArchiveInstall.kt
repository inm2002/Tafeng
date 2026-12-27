package cn.roadmeter

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

internal enum class MapPart(private val filename: String, val label: String) {
    ROADS("tiles.db", "地图"),
    LANDMARKS(MapsforgePoi.FILE_NAME, "地名");

    fun fileIn(directory: File) = File(directory, filename)
}

private const val stagingPrefix = ".import-"

/** Only call under the map import lock. Staging directories never enter the live catalog. */
internal fun cleanMapStages(root: File) {
    root.listFiles().orEmpty().filter { it.name.startsWith(stagingPrefix) }.forEach { it.deleteRecursively() }
}

/** Both road archives and their optional POI indexes must be complete before publication.
 * The caller owns the import lock and moves the directory or just the index in [install]. */
internal suspend fun <T> stageMapFile(
    root: File, part: MapPart, expected: Long?, input: () -> InputStream?,
    digest: MessageDigest? = null, progress: ((Long, Long?) -> Unit)? = null,
    install: suspend (File, File) -> T
): T {
    if (!root.isDirectory && !root.mkdirs()) throw IOException("无法创建离线地图目录。")
    val stage = File(root, stagingPrefix + UUID.randomUUID())
    if (!stage.mkdir()) throw IOException("无法创建地图临时文件。")
    try {
        val file = part.fileIn(stage)
        val space = ImportSpace(root::freeImportBytes) { throw IOException("手机剩余空间不足以保存此${part.label}文件。") }
        fun invalidSize(): Nothing = throw InvalidMapArchive("${part.label}文件长度不符，请重新下载。")
        if (expected != null) {
            if (expected <= 0) invalidSize()
            space.checkSize(expected)
        }
        var copied = 0L
        var lastProgress = 0L
        val context = currentCoroutineContext()
        context.ensureActive()
        progress?.invoke(0, expected)
        val source = try { input() } catch (_: java.io.FileNotFoundException) { null }
            ?: throw UnavailableMapDownload("文件已移除或无法打开，请重新选择或下载。")
        source.use { stream ->
            file.outputStream().use { out ->
                val buffer = ByteArray(128 * 1024)
                while (true) {
                    context.ensureActive()
                    val n = stream.read(buffer)
                    if (n < 0) break
                    if (n == 0) continue
                    if (expected != null && copied > expected - n) invalidSize()
                    space.beforeWrite(n)
                    out.write(buffer, 0, n)
                    digest?.update(buffer, 0, n)
                    copied += n
                    if (copied - lastProgress >= 4 * 1024 * 1024) {
                        progress?.invoke(copied, expected)
                        lastProgress = copied
                    }
                }
                if (copied == 0L || (expected != null && copied != expected)) invalidSize()
                context.ensureActive()
                out.fd.sync()
            }
        }
        progress?.invoke(copied, copied)
        context.ensureActive()
        return install(stage, file)
    } finally {
        // A successful map installation may have moved the whole directory.
        if (stage.exists()) stage.deleteRecursively()
    }
}

/** The exact download length takes precedence over the document provider's optional hint. */
internal suspend fun stageRoadMap(
    root: File, resolver: ContentResolver, uri: Uri, region: MapRegion?, downloadedBytes: Long?,
    progress: (Long, Long?) -> Unit, publish: (File, OfflineMapPack, MapRegion?) -> OfflineMapPack
): OfflineMapPack {
    var fallbackName = "离线地图"
    var total = downloadedBytes
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
        if (it.moveToFirst()) {
            val name = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val size = it.getColumnIndex(OpenableColumns.SIZE)
            if (name >= 0) fallbackName = it.getString(name)?.substringBeforeLast('.')?.take(120) ?: fallbackName
            if (total == null && size >= 0 && !it.isNull(size)) total = it.getLong(size).takeIf { n -> n > 0L }
        }
    }
    val digest = MessageDigest.getInstance("SHA-256")
    return stageMapFile(root, MapPart.ROADS, total, { resolver.openInputStream(uri) }, digest, progress) { stage, file ->
        val id = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
        val pack = try {
            inspect(file, id, region?.name ?: fallbackName)
        } catch (e: IOException) {
            throw InvalidMapArchive(e.message ?: "地图文件无法读取。")
        } catch (_: android.database.SQLException) {
            throw InvalidMapArchive("无法读取 MBTiles 数据库，请确认文件完整并重新选择。")
        }
        if (region != null && !pack.mapsforge) throw InvalidMapArchive("下载文件不是此地区的 Mapsforge 地图，请换源重新下载。")
        writeInfo(stage, pack, region?.slug)
        currentCoroutineContext().ensureActive()
        publish(stage, pack, region)
    }
}

private fun inspect(file: File, id: String, fallbackName: String): OfflineMapPack {
    val prefix = ByteArray(20)
    if (file.length() < prefix.size) throw IOException("文件太小，请选择完整的地图包。")
    DataInputStream(file.inputStream()).use { it.readFully(prefix) }
    val header = String(prefix, Charsets.US_ASCII)
    return when {
        header == "mapsforge binary OSM" -> MapsforgeTiles.inspect(file, id, fallbackName)
        header.startsWith("SQLite format 3\u0000") -> MbtilesArchive.inspect(file, id, fallbackName)
        header.startsWith("PK") -> throw IOException("请先解压，再选择其中的 .map 或 .mbtiles 文件。")
        else -> throw IOException("请选择 Mapsforge .map 或栅格 .mbtiles 地图文件。")
    }
}

private const val infoName = "info.json"
private fun metadata(dir: File) = JSONObject(File(dir, infoName).readText())
internal fun hasDownloadOrigin(dir: File) = metadata(dir).has("sourceRegion")

/** The persisted size covers the base map only. Its optional companion can change independently. */
internal fun readMapInfo(dir: File): OfflineMapPack {
    val j = metadata(dir)
    val poi = MapPart.LANDMARKS.fileIn(dir)
    return OfflineMapPack(dir.name, j.getString("name"), j.getString("credit"), j.getInt("min"), j.getInt("max"),
        j.getDouble("west"), j.getDouble("south"), j.getDouble("east"), j.getDouble("north"), j.getLong("size") + poi.length(),
        j.getBoolean("xyz"), j.optBoolean("mapsforge", false), poi.lastModified())
}

private fun writeInfo(dir: File, p: OfflineMapPack, sourceRegion: String?) {
    val data = JSONObject().putOpt("sourceRegion", sourceRegion)
        .put("name", p.name).put("credit", p.attribution).put("min", p.minZoom).put("max", p.maxZoom)
        .put("west", p.west).put("south", p.south).put("east", p.east).put("north", p.north)
        .put("size", p.bytes).put("xyz", p.xyz).put("mapsforge", p.mapsforge).toString()
    File(dir, infoName).outputStream().use { out ->
        out.write(data.toByteArray(Charsets.UTF_8))
        out.fd.sync()
    }
}
