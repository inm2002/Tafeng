package cn.roadmeter

import android.content.Context
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.text.Html
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.Closeable
import java.io.DataInputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.sinh

internal data class OfflineMapPack(
    val id: String, val name: String, val attribution: String,
    val minZoom: Int, val maxZoom: Int,
    val west: Double, val south: Double, val east: Double, val north: Double,
    val bytes: Long, val xyz: Boolean, val mapsforge: Boolean = false
) : java.io.Serializable {
    fun contains(lat: Double, lon: Double): Boolean {
        if (!lon.isFinite() || lat !in south..north) return false
        val x = if (lon in -180.0..180.0) lon else ((lon + 180) % 360 + 360) % 360 - 180
        return if (west <= east) x in west..east else x >= west || x <= east
    }
}
internal data class OfflineMapTile(val mime: String, val bytes: ByteArray)
internal interface OfflineTileReader : Closeable {
    fun tile(z: Int, x: Int, y: Int): OfflineMapTile?
}
internal data class MapImportState(val running: Boolean = false, val read: Long = 0, val total: Long? = null,
    val result: String = "", val revision: Long = 0, val phase: String = "", val readyId: String? = null)

private val onlineMaps = setOf("vector", "street", "cycle")
private val packSource = Regex("pack-[0-9a-f]{64}")
private val mapChoiceLock = Any()
internal data class MapSources(val offlineOnly:Boolean, val online:String, val offline:String) {
    val current get() = if(offlineOnly) offline else online
    fun select(source:String) = when {
        source in onlineMaps -> copy(offlineOnly=false, online=source)
        source=="offline" || packSource.matches(source) -> copy(offlineOnly=true, offline=source)
        else -> this
    }
    fun removed(id:String) = if(offline=="pack-$id") copy(offline="offline") else this
}

/** Reuse the previously active layer when upgrading from the single-source preference. */
internal fun mapSources(offlineOnly:Boolean, current:String?, online:String?, offline:String?):MapSources =
    MapSources(offlineOnly, listOf(current,online).firstOrNull { it in onlineMaps } ?: "vector",
        listOf(current,offline).filterNotNull().firstOrNull { it=="offline" || packSource.matches(it) } ?: "offline")

internal fun mapSources(p:SharedPreferences):MapSources = mapSources(p.getBoolean("offlineOnly",false),
    p.getString("mapSource",null),p.getString("lastOnlineMap",null),p.getString("lastOfflineMap",null))

internal fun updateMapSources(p:SharedPreferences, change:(MapSources)->MapSources):Unit = synchronized(mapChoiceLock) {
    val before=mapSources(p)
    val after=change(before)
    if(after!=before) p.edit().putBoolean("offlineOnly",after.offlineOnly).putString("mapSource",after.current)
        .putString("lastOnlineMap",after.online).putString("lastOfflineMap",after.offline).apply()
}

internal fun offlineTileRow(z: Int, x: Int, y: Int, xyz: Boolean): Int? {
    if (z !in 0..30) return null
    val count = 1 shl z
    if (x !in 0 until count || y !in 0 until count) return null
    return if (xyz) y else count - y - 1
}

internal fun rasterMime(data: ByteArray): String? {
    fun at(offset: Int, vararg pattern: Int) = data.size >= offset + pattern.size &&
        pattern.indices.all { (data[offset + it].toInt() and 255) == pattern[it] }
    return when {
        at(0, 137,80,78,71,13,10,26,10) -> "image/png"
        at(0, 255,216,255) -> "image/jpeg"
        at(0, 82,73,70,70) && at(8, 87,69,66,80) -> "image/webp"
        else -> null
    }
}

internal class OfflineMaps private constructor(private val app: Context) {
    companion object {
        const val bundledId = "f8583ab82fe9b888bb92fb991a3d9d3f02b96dc175e5386418f1d4eb8d0a8c43"
        private const val previousBundledId = "53d8455e258a8674d47f7e73c9d1e231323a3c4de89ca3e194b039f4db65f7d5"
        private val idPattern = Regex("[0-9a-f]{64}")
        private const val tileLimit = 6 * 1024 * 1024
        @Volatile private var instance: OfflineMaps? = null
        fun get(context: Context): OfflineMaps = instance ?: synchronized(this) {
            instance ?: OfflineMaps(context.applicationContext).also { instance = it }
        }
    }

    private val root = File(app.noBackupFilesDir, "regional-maps")
    private val importLock = Mutex()
    private val importScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val status = MutableStateFlow(MapImportState())
    val importState = status.asStateFlow()
    private var job: Job? = null
    private val tileLock = Any()
    private val handles = LinkedHashMap<Pair<String, Boolean>, Pair<OfflineMapPack, OfflineTileReader>>(2, 0.75f, true)
    private val settings = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private var installedIds: Set<String> = emptySet()
    private val downloads = MapPackDownloads(app)
    init {
        downloads.pendingRegion?.let { startOperation(null, it, resume = true) }
    }

    fun selectSource(source:String):Boolean = synchronized(mapChoiceLock) {
        if(source!="offline" && source !in onlineMaps &&
            !(source.startsWith("pack-") && source.removePrefix("pack-") in installedIds)) return false
        updateMapSources(settings) { it.select(source) }
        true
    }

    @Synchronized fun packs(): List<OfflineMapPack> {
        ensureBundled()
        val updated = File(root, bundledId).isDirectory
        val installed = root.listFiles().orEmpty()
            .filter { it.isDirectory && idPattern.matches(it.name) }
            .filter { !updated || it.name != previousBundledId }
            .mapNotNull { runCatching { readInfo(it) }.getOrNull() }
            .sortedWith(compareByDescending<OfflineMapPack> { it.maxZoom }.thenBy { it.name })
        synchronized(mapChoiceLock) { installedIds=installed.map { it.id }.toSet() }
        return installed
    }

    /** Called by the map/management screen on IO. A valid bundled map is available on first launch offline. */
    private fun ensureBundled() {
        val target = File(root, bundledId)
        if (target.isDirectory) return
        val stage = File(root, ".west-lake-install")
        try {
            if (!root.isDirectory && !root.mkdirs()) return
            if (stage.exists()) stage.deleteRecursively()
            if (!stage.mkdir()) return
            val database = File(stage, "tiles.db")
            val digest = MessageDigest.getInstance("SHA-256")
            app.assets.open("offline/west-lake.mbtiles").use { stream ->
                java.security.DigestInputStream(stream, digest).use { input ->
                    database.outputStream().use { out -> input.copyTo(out, 128 * 1024); out.fd.sync() }
                }
            }
            if (digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) } != bundledId) return
            writeInfo(stage, inspect(database, bundledId, "杭州 · 西湖"))
            stage.renameTo(target)
        } catch (_: IOException) {
            // Other installed regions are still usable when storage is full.
        } catch (_: android.database.SQLException) {
            // A failed installation never enters the catalog and can be retried.
        } finally {
            if (stage.exists()) stage.deleteRecursively()
        }
    }

    private fun open(file: File) = SQLiteDatabase.openDatabase(file.path, null,
        SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
        DatabaseErrorHandler { /* Imported archives must remain read-only, including on SQLite errors. */ })

    fun tile(id: String, z: Int, x: Int, y: Int, dark: Boolean = false): OfflineMapTile? = synchronized(tileLock) {
        if (!idPattern.matches(id) || offlineTileRow(z, x, y, true) == null) return null
        try {
            val key = id to dark
            val (pack, reader) = handles[key] ?: run {
                val dir = File(root, id)
                if (!dir.isDirectory) return null
                if (handles.size >= 2) {
                    val oldest = handles.entries.first()
                    handles.remove(oldest.key)?.second?.close()
                }
                val info = readInfo(dir)
                val file = File(dir, "tiles.db")
                val handle = if (info.mapsforge) MapsforgeTiles.open(app, file, dark) else rasterReader(file, info.xyz)
                (info to handle).also { handles[key] = it }
            }
            if (z !in pack.minZoom..pack.maxZoom) return null
            reader.tile(z, x, y)
        } catch (_: IOException) { null }
          catch (_: RuntimeException) { null }
          catch (_: org.json.JSONException) { null }
    }

    private fun rasterReader(file: File, xyz: Boolean) = object : OfflineTileReader {
        private val db = open(file)
        override fun tile(z: Int, x: Int, y: Int): OfflineMapTile? {
            val row = offlineTileRow(z, x, y, xyz) ?: return null
            val bytes = tileBytes(db, z, x, row) ?: return null
            val mime = rasterMime(bytes) ?: return null
            return OfflineMapTile(mime, bytes)
        }
        override fun close() = db.close()
    }

    private fun tileBytes(db: SQLiteDatabase, z: Int, x: Int, row: Int): ByteArray? {
        val args = arrayOf(z.toString(), x.toString(), row.toString())
        val where = " FROM tiles WHERE zoom_level=? AND tile_column=? AND tile_row=? LIMIT 1"
        val size = db.rawQuery("SELECT length(tile_data)$where", args).use {
            if (it.moveToFirst()) it.getLong(0) else return null
        }
        if (size !in 1L..tileLimit.toLong()) return null
        // Old Android CursorWindow implementations cannot hold multi-megabyte images in one row.
        if (size <= 512 * 1024) return db.rawQuery("SELECT tile_data$where", args).use {
            if (it.moveToFirst()) it.getBlob(0) else null
        }
        val bytes = ByteArray(size.toInt())
        var offset = 0
        while (offset < bytes.size) {
            val chunk = db.rawQuery("SELECT substr(tile_data,?,524288)$where",
                arrayOf((offset + 1).toString(), *args)).use { if (it.moveToFirst()) it.getBlob(0) else return null }
            if (chunk.isEmpty() || chunk.size > bytes.size - offset) return null
            chunk.copyInto(bytes, offset)
            offset += chunk.size
        }
        return bytes
    }

    fun beginImport(uri: Uri) = startOperation(uri, null)
    fun beginDownload(region: MapRegion, mirror: Boolean) = startOperation(null, region, mirror)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Synchronized private fun startOperation(uri: Uri?, region: MapRegion?, mirror: Boolean = false, resume: Boolean = false) {
        if (job?.isCompleted == false) return
        val revision = status.value.revision
        fun report(n: Long, total: Long?, stage: String) {
            status.value = MapImportState(true, n, total, revision = revision,
                phase = listOfNotNull(stage, region?.name).joinToString(" · "))
        }
        report(0, null, if (region == null) "正在导入" else "准备下载")
        // Even an immediate cancel must enter the cleanup below. All file and download work runs on IO.
        job = importScope.launch(start = kotlinx.coroutines.CoroutineStart.ATOMIC) {
            var readyId: String? = null
            val message = try {
                currentCoroutineContext().ensureActive()
                val source = if (region != null) {
                    if (!resume) downloads.enqueue(region, mirror)
                    downloads.awaitFile(::report)
                } else requireNotNull(uri)
                val pack = importPack(source, region?.name) { n, total -> report(n, total, "正在安装地图") }
                synchronized(mapChoiceLock) { installedIds = installedIds + pack.id }
                readyId = pack.id
                "已就绪 · " + pack.name
            } catch (_: CancellationException) { "已取消" }
              catch (e: IOException) { e.localizedMessage ?: "无法读取文件，请检查可用空间后重试。" }
              catch (_: SecurityException) { "文件访问权限已失效，请重新选择文件。" }
              catch (_: RuntimeException) { "无法打开地图，请检查下载服务或重新选择完整的地图文件。" }
              finally {
                  if (region != null) downloads.clear()
              }
            status.value = MapImportState(result = message, revision = revision + 1, readyId = readyId)
        }
    }

    @Synchronized fun cancelImport() { job?.cancel() }

    internal suspend fun importPack(uri: Uri, preferredName: String? = null, progress: (Long, Long?) -> Unit): OfflineMapPack = withContext(Dispatchers.IO) {
        importLock.withLock {
            if (!root.isDirectory && !root.mkdirs()) throw IOException("无法创建离线地图目录。")
            // An interrupted copy never appears in the installed catalog.
            root.listFiles().orEmpty().filter { it.name.startsWith(".import-") }.forEach { it.deleteRecursively() }
            val stage = File(root, ".import-" + UUID.randomUUID())
            if (!stage.mkdir()) throw IOException("无法创建地图临时文件。")
            try {
                val file = File(stage, "tiles.db")
                val resolver = app.contentResolver
                var fallbackName = "离线地图"
                var total: Long? = null
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                    if (it.moveToFirst()) {
                        fallbackName = it.getString(0)?.substringBeforeLast('.')?.take(120) ?: fallbackName
                        total = it.getLong(1).takeIf { n -> n > 0L }
                    }
                }
                val reserve = 16L * 1024 * 1024
                if (total?.let { it > root.usableSpace - reserve } == true) throw IOException("手机剩余空间不足以保存此地图包。")
                val digest = MessageDigest.getInstance("SHA-256")
                var copied = 0L
                var lastProgress = 0L
                progress(0, total)
                val input = resolver.openInputStream(uri) ?: throw IOException("文件无法打开，请重新选择地图包。")
                input.use { stream ->
                    file.outputStream().use { out ->
                        val buffer = ByteArray(128 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = stream.read(buffer)
                            if (n < 0) break
                            if (n == 0) continue
                            out.write(buffer, 0, n)
                            digest.update(buffer, 0, n)
                            copied += n
                            if (copied - lastProgress >= 4 * 1024 * 1024) {
                                if (root.usableSpace < reserve) throw IOException("手机剩余空间不足，未导入地图。")
                                progress(copied, total); lastProgress = copied
                            }
                        }
                        out.fd.sync()
                    }
                }
                if (total != null && copied != total) throw IOException("文件长度不完整，请重新下载。")
                val id = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
                val target = File(root, id)
                if (target.exists()) return@withLock readInfo(target)
                progress(copied, copied)
                val pack = try { inspect(file, id, preferredName ?: fallbackName) }
                    catch (_: android.database.SQLException) { throw IOException("无法读取 MBTiles 数据库，请确认文件完整并重新选择。") }
                writeInfo(stage, pack)
                currentCoroutineContext().ensureActive()
                if (!stage.renameTo(target)) throw IOException("无法保存地图包，请检查可用空间。")
                pack
            } finally {
                if (stage.exists()) stage.deleteRecursively()
            }
        }
    }

    @Synchronized fun remove(id: String): Boolean {
        if (!idPattern.matches(id) || id == bundledId) return false
        val dir = File(root, id)
        val discarded = File(root, ".removed-" + UUID.randomUUID())
        synchronized(tileLock) {
            handles.remove(id to false)?.second?.close()
            handles.remove(id to true)?.second?.close()
            if (dir.exists() && !dir.renameTo(discarded)) return false
        }
        synchronized(mapChoiceLock) {
            installedIds=installedIds-id
            updateMapSources(settings) { it.removed(id) }
        }
        discarded.deleteRecursively()
        return true
    }

    private fun inspect(file: File, id: String, fallbackName: String): OfflineMapPack {
        val prefix = ByteArray(20)
        if (file.length() < prefix.size) throw IOException("文件太小，请选择完整的地图包。")
        DataInputStream(file.inputStream()).use { it.readFully(prefix) }
        val header = String(prefix, Charsets.US_ASCII)
        return when {
            header == "mapsforge binary OSM" -> MapsforgeTiles.inspect(file, id, fallbackName)
            header.startsWith("SQLite format 3\u0000") -> inspectMbtiles(file, id, fallbackName)
            header.startsWith("PK") -> throw IOException("请先解压，再选择其中的 .map 或 .mbtiles 文件。")
            else -> throw IOException("请选择 Mapsforge .map 或栅格 .mbtiles 地图文件。")
        }
    }

    private fun inspectMbtiles(file: File, id: String, fallbackName: String): OfflineMapPack = open(file).use { db ->
        val metadata = mutableMapOf<String,String>()
        db.rawQuery("SELECT name,substr(value,1,4096) FROM metadata WHERE name IN ('name','format','bounds','scheme','attribution') LIMIT 32", null).use {
            while (it.moveToNext()) if (!it.isNull(1)) metadata[it.getString(0)] = it.getString(1).trim()
        }
        val format = metadata["format"]?.lowercase(Locale.ROOT)
        if (format !in setOf(null, "", "png","jpg","jpeg","webp","mixed","image/png","image/jpeg","image/webp")) {
            throw IOException("此包使用 ${format?.take(16)} 格式，请选择 PNG、JPEG 或 WebP 栅格 MBTiles。")
        }
        val xyz = when (metadata["scheme"]?.lowercase(Locale.ROOT)) {
            null, "", "tms" -> false
            "xyz" -> true
            else -> throw IOException("此包的瓦片坐标方案无法识别，需要 TMS 或 XYZ。")
        }
        val (minZoom, maxZoom) = db.rawQuery("SELECT min(zoom_level),max(zoom_level) FROM tiles", null).use {
            if (!it.moveToFirst() || it.isNull(0)) throw IOException("此地图包没有瓦片。")
            it.getInt(0) to it.getInt(1)
        }
        if (minZoom !in 0..30 || maxZoom !in minZoom..30) throw IOException("地图缩放级别无效。")
        val sample = db.rawQuery("SELECT zoom_level,tile_column,tile_row FROM tiles LIMIT 1", null).use {
            if (!it.moveToFirst()) throw IOException("此地图包没有瓦片。")
            Triple(it.getInt(0), it.getInt(1), it.getInt(2))
        }
        if (offlineTileRow(sample.first, sample.second, sample.third, xyz) == null) throw IOException("地图行列编号无效。")
        val probe = tileBytes(db, sample.first,sample.second,sample.third)
            ?: throw IOException("地图瓦片为空或超出单片读取上限。")
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(probe, 0, probe.size, options)
        if (rasterMime(probe) == null || options.outHeight <= 0 || options.outWidth <= 0)
            throw IOException("瓦片不是可读取的 PNG、JPEG 或 WebP 图片。")

        val bounds = metadata["bounds"]?.split(',')?.mapNotNull { it.trim().toDoubleOrNull() }?.takeIf {
            it.size == 4 && it[0] in -180.0..180.0 && it[2] in -180.0..180.0 &&
                it[1] in -90.0..90.0 && it[3] in -90.0..90.0 && it[1] < it[3] && it[0] != it[2]
        } ?: inferBounds(db, maxZoom, xyz)
        // Retain the credit as text. Imported HTML must never become executable map content.
        val credit = Html.fromHtml(metadata["attribution"].orEmpty(), Html.FROM_HTML_MODE_LEGACY)
            .toString().trim()
        OfflineMapPack(id, metadata["name"].orEmpty().take(160).ifBlank { fallbackName }, credit,
            minZoom, maxZoom, bounds[0], bounds[1], bounds[2], bounds[3], file.length(), xyz)
    }

    private fun inferBounds(db: SQLiteDatabase, z: Int, xyz: Boolean): List<Double> {
        val count = (1L shl z).toDouble()
        fun lng(col: Long) = col * 360.0 / count - 180
        fun lat(row: Long) = Math.toDegrees(atan(sinh(PI * (1 - 2 * row / count))))
        return db.rawQuery("SELECT min(tile_column),max(tile_column),min(tile_row),max(tile_row) FROM tiles WHERE zoom_level=?",
            arrayOf(z.toString())).use {
            it.moveToFirst()
            val firstX = it.getInt(0); val lastX = it.getInt(1)
            val a = offlineTileRow(z, firstX, it.getInt(2), xyz) ?: throw IOException("地图范围无效。")
            val b = offlineTileRow(z, lastX, it.getInt(3), xyz) ?: throw IOException("地图范围无效。")
            listOf(lng(firstX.toLong()), lat(maxOf(a,b) + 1L), lng(lastX + 1L), lat(minOf(a,b).toLong()))
        }
    }

    private fun writeInfo(dir: File, p: OfflineMapPack) = File(dir, "info.json").writeText(JSONObject()
        .put("name", p.name).put("credit", p.attribution).put("min", p.minZoom).put("max", p.maxZoom)
        .put("west", p.west).put("south", p.south).put("east", p.east).put("north", p.north)
        .put("size", p.bytes).put("xyz", p.xyz).put("mapsforge", p.mapsforge).toString())

    private fun readInfo(dir: File): OfflineMapPack {
        val j = JSONObject(File(dir, "info.json").readText())
        return OfflineMapPack(dir.name, j.getString("name"), j.getString("credit"), j.getInt("min"), j.getInt("max"),
            j.getDouble("west"), j.getDouble("south"), j.getDouble("east"), j.getDouble("north"), j.getLong("size"),
            j.getBoolean("xyz"), j.optBoolean("mapsforge", false))
    }
}
