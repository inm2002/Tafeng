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
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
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
    val bytes: Long, val xyz: Boolean, val mapsforge: Boolean = false,
    val landmarkRevision: Long = 0L
) : java.io.Serializable {
    fun contains(lat: Double, lon: Double): Boolean {
        if (!lon.isFinite() || lat !in south..north) return false
        val x = if (lon in -180.0..180.0) lon else ((lon + 180) % 360 + 360) % 360 - 180
        return if (west <= east) x in west..east else x >= west || x <= east
    }
}

/** Only offer priorities when the installed files actually contain data in a shared area. */
internal fun confirmedOverlap(a: OfflineMapPack, b: OfflineMapPack, present: (OfflineMapPack, Double, Double) -> Boolean): Boolean {
    if (a.id == b.id) return false
    val bottom = maxOf(a.south, b.south)
    val top = minOf(a.north, b.north)
    if (bottom >= top) return false
    fun spans(p: OfflineMapPack) = if (p.west <= p.east) listOf(p.west to p.east)
        else listOf(p.west to 180.0, -180.0 to p.east)
    for (s in spans(a)) for (t in spans(b)) {
        val left = maxOf(s.first,t.first)
        val right = minOf(s.second,t.second)
        if (left >= right) continue
        val fractions = listOf(.5, .25, .75, .125, .875)
        for (y in fractions) for (x in fractions) {
            val lat = bottom + (top-bottom)*y
            val lon = left + (right-left)*x
            if (present(a,lat,lon) && present(b,lat,lon)) return true
        }
    }
    return false
}

internal fun pointTile(lat:Double,lon:Double,z:Int):Pair<Int,Int>{
    val n=1 shl z
    val rad=Math.toRadians(lat.coerceIn(-85.05112878,85.05112878))
    return ((lon+180.0)/360.0*n).toInt().coerceIn(0,n-1) to
        ((1.0-kotlin.math.asinh(kotlin.math.tan(rad))/PI)*.5*n).toInt().coerceIn(0,n-1)
}
internal enum class MapClarity(val label:String) {
    STANDARD("流畅"), AUTO("自动"), HIGH("高清");

    fun pixels(density:Float):Int = when(this) {
        STANDARD -> 256
        AUTO -> when { density<=1f -> 256; density<=1.5f -> 384; else -> 512 }
        HIGH -> if(density>2f) 768 else 512
    }
    companion object {
        const val preference="offlineMapClarity"
        fun from(key:String?)=entries.firstOrNull {it.name==key} ?: AUTO
        fun supported(pixels:Int)=pixels==256 || pixels==384 || pixels==512 || pixels==768
    }
}
private data class ReaderKey(val id:String,val dark:Boolean,val pixels:Int,val rideNames:Boolean)
internal data class OfflineMapTile(
    val mime: String, val bytes: ByteArray, val landmarks: LandmarkTile? = null
)
internal interface OfflineTileReader : Closeable {
    fun tile(z: Int, x: Int, y: Int): OfflineMapTile?
}
internal data class MapImportState(val running: Boolean = false, val read: Long = 0, val total: Long? = null,
    val result: String = "", val revision: Long = 0, val phase: String = "", val readyId: String? = null,
    val retryRegion:MapRegion?=null, val usedMirror:Boolean=false, val retryInstall:Boolean=false,
    val importTicket:String?=null, val cancelled:Boolean=false)

private val onlineMaps = setOf("vector", "street", "cycle")
private val packSource = Regex("pack-[0-9a-f]{64}")
private val mapChoiceLock = Any()
internal const val PREFER_OFFLINE_MAP = "preferOfflineMap"
internal data class MapSources(val preferOffline:Boolean, val online:String, val preferredRegionId:String?) {
    fun select(source:String) = if(source in onlineMaps) copy(online=source) else this
    fun preferRegion(id: String?) = when {
        id == null || packSource.matches("pack-$id") -> copy(preferredRegionId=id)
        else -> this
    }
    fun removed(id:String) = if(preferredRegionId==id) preferRegion(null) else this
    fun updatedRegion(previous:String?,current:String) =
        if(previous!=null && preferredRegionId==previous) preferRegion(current) else this
}

/** Read both older formats: first a single source, then a mode with two remembered choices. */
internal fun mapSources(offlineOnly:Boolean?, current:String?, online:String?, offline:String?, preferOffline:Boolean?=null):MapSources =
    MapSources(preferOffline ?: offlineOnly ?: (current == "offline" || current?.let(packSource::matches) == true),
        listOf(current,online).firstOrNull { it in onlineMaps } ?: "vector",
        listOfNotNull(current,offline).firstOrNull(packSource::matches)?.removePrefix("pack-"))

internal fun mapSources(p:SharedPreferences):MapSources = mapSources(p.getBoolean("offlineOnly",false).takeIf { p.contains("offlineOnly") },
    p.getString("mapSource",null),p.getString("lastOnlineMap",null),p.getString("lastOfflineMap",null),
    p.getBoolean(PREFER_OFFLINE_MAP,false).takeIf { p.contains(PREFER_OFFLINE_MAP) })

internal fun updateMapSources(p:SharedPreferences, change:(MapSources)->MapSources):Unit = synchronized(mapChoiceLock) {
    val before=mapSources(p)
    val after=change(before)
    if(after!=before || (!p.contains(PREFER_OFFLINE_MAP) && (p.contains("offlineOnly") || p.contains("mapSource"))))
        p.edit().writeMapSources(after).apply()
}

private fun SharedPreferences.Editor.writeMapSources(s: MapSources) = putBoolean(PREFER_OFFLINE_MAP,s.preferOffline)
    .remove("offlineOnly").putString("mapSource",s.online).putString("lastOnlineMap",s.online)
    .putString("lastOfflineMap",s.preferredRegionId?.let { "pack-$it" } ?: "offline")

internal fun replacedRegionCopy(previous: String?, current: String, otherOwners: Collection<String>, userImported: Boolean) =
    previous?.takeIf { it != current && !userImported && it !in otherOwners }

private val idPattern = Regex("[0-9a-f]{64}")
internal fun installedMapDirectories(files:Array<File>,retired:Set<String>):List<File> =
    files.filter { it.isDirectory && idPattern.matches(it.name) && it.name !in retired }

internal fun <T> publishMapDirectory(stage: File, target: File, record: (existed: Boolean) -> T): T {
    val existed=target.exists()
    if(!existed && !stage.renameTo(target)) throw IOException("无法保存地图包，请检查可用空间。")
    try {
        return record(existed)
    } catch(e:Exception) {
        if(!existed && !target.renameTo(stage)) target.deleteRecursively()
        throw e
    }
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

private fun readableRasterMime(bytes: ByteArray): String? {
    val mime = rasterMime(bytes) ?: return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    return mime.takeIf { bounds.outWidth > 0 && bounds.outHeight > 0 }
}

internal class OfflineMaps private constructor(private val app: Context) {
    companion object {
        private const val obsoleteCopies = "supersededMapCopies"
        private const val tileLimit = 6 * 1024 * 1024
        private fun regionDirectory(context:Context)=File(context.noBackupFilesDir,"regional-maps")
        /** Read existing vector resources without starting the download manager or installing a map. */
        fun installedRoadMaps(context:Context):List<Pair<OfflineMapPack,File>> {
            val retired=context.getSharedPreferences("settings",Context.MODE_PRIVATE).getStringSet(obsoleteCopies,emptySet()).orEmpty()
            return installedMapDirectories(regionDirectory(context).listFiles() ?: emptyArray(),retired).mapNotNull { dir ->
                val pack=try {readInfo(dir)}catch(_:Exception){return@mapNotNull null}
                val file=File(dir,"tiles.db")
                if(pack.mapsforge && file.isFile) pack to file else null
            }
        }
        private fun readInfo(dir: File): OfflineMapPack {
            val j = JSONObject(File(dir, "info.json").readText())
            val poi = File(dir, MapsforgePoi.FILE_NAME)
            return OfflineMapPack(dir.name, j.getString("name"), j.getString("credit"), j.getInt("min"), j.getInt("max"),
                j.getDouble("west"), j.getDouble("south"), j.getDouble("east"), j.getDouble("north"), j.getLong("size") + poi.length(),
                j.getBoolean("xyz"), j.optBoolean("mapsforge", false), poi.lastModified())
        }
        @Volatile private var instance: OfflineMaps? = null
        fun get(context: Context): OfflineMaps = instance ?: synchronized(this) {
            instance ?: OfflineMaps(context.applicationContext).also { instance = it }
        }
    }

    private val root = regionDirectory(app)
    private val importLock = Mutex()
    private val importScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val status = MutableStateFlow(MapImportState())
    val importState = status.asStateFlow()
    private var job: Job? = null
    private val tileLock = Any()
    private val handles = LinkedHashMap<ReaderKey, Pair<OfflineMapPack, OfflineTileReader>>(2, 0.75f, true)
    private val settings = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val inventoryChanges = MutableStateFlow(0L)
    val catalogRevision = inventoryChanges.asStateFlow()
    // All catalogue mutations hold mapChoiceLock, including discovery of files from a previous run.
    private var installedIds: Set<String> = emptySet()
        set(value) {
            if (field != value) {
                field = value
                inventoryChanges.value += 1
            }
        }
    private val downloads = MapPackDownloads(app)
    init {
        downloads.pendingRegion?.let { region ->
            if (downloads.heldForRetry) status.value = MapImportState(
                result=if(downloads.cachedForInstall) "${region.name}地图已下载，等待安装。" else "${region.name}下载任务等待继续。",
                retryRegion=region, usedMirror=downloads.pendingMirror, retryInstall=downloads.cachedForInstall)
            else startOperation(null, region, mirror=downloads.pendingMirror)
        }
    }

    fun selectSource(source:String):Boolean = synchronized(mapChoiceLock) {
        if(source !in onlineMaps) return false
        updateMapSources(settings) { it.select(source) }
        true
    }

    fun setPreferOffline(enabled:Boolean) = updateMapSources(settings) { it.copy(preferOffline=enabled) }

    fun preferRegion(id: String?): Boolean = synchronized(mapChoiceLock) {
        if (id != null && id !in installedIds) return false
        updateMapSources(settings) { it.preferRegion(id) }
        true
    }

    @Synchronized fun packs(): List<OfflineMapPack> {
        cleanupReplacedCopies()
        val files = root.listFiles() ?: if(root.exists()) return emptyList() else emptyArray()
        // A process can die after detaching an obsolete version but before freeing its data.
        files.filter { it.isDirectory && (it.name.startsWith(".removed-") || it.name==".west-lake-install") }
            .forEach { it.deleteRecursively() }
        val retired=settings.getStringSet(obsoleteCopies,emptySet()).orEmpty()
        val installed = installedMapDirectories(files,retired)
            .mapNotNull { runCatching { readInfo(it) }.getOrNull() }
            .sortedWith(compareByDescending<OfflineMapPack> { it.maxZoom }.thenBy { it.name })
        synchronized(mapChoiceLock) {
            installedIds=installed.map { it.id }.toSet()
            updateMapSources(settings) { sources ->
                val id = sources.preferredRegionId
                if(id!=null && id !in installedIds) sources.preferRegion(null) else sources
            }
        }
        return installed
    }

    private fun open(file: File) = SQLiteDatabase.openDatabase(file.path, null,
        SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
        DatabaseErrorHandler { /* Imported archives must remain read-only, including on SQLite errors. */ })

    fun tile(id: String, z: Int, x: Int, y: Int, dark: Boolean = false, pixels:Int = 256,
             rideNames: Boolean = false): OfflineMapTile? = synchronized(tileLock) {
        if (!idPattern.matches(id) || offlineTileRow(z, x, y, true) == null) return null
        try {
            if (!MapClarity.supported(pixels)) return null
            // Each renderer owns its bitmap and label caches. Never reuse a bitmap without
            // printed road names when switching back to an ordinary browsing page.
            val key = ReaderKey(id, dark, pixels, rideNames && z >= rideNamesZoom)
            val (pack, reader) = handles[key] ?: run {
                val dir = File(root, id)
                if (!dir.isDirectory) return null
                if (handles.size >= 2) {
                    val oldest = handles.entries.first()
                    handles.remove(oldest.key)?.second?.close()
                }
                val info = readInfo(dir)
                val file = File(dir, "tiles.db")
                val handle = if (info.mapsforge) MapsforgeTiles.open(app, file, dark, pixels, key.rideNames)
                    else rasterReader(file, info.xyz)
                (info to handle).also { handles[key] = it }
            }
            if (z !in pack.minZoom..(if(pack.mapsforge) 21 else pack.maxZoom)) return null
            reader.tile(z, x, y)
        } catch (_: IOException) { null }
          catch (_: RuntimeException) { null }
          catch (_: org.json.JSONException) { null }
    }

    /** One short-lived reader per installed region in this batch. No renderer, bitmap or stale POI handles. */
    fun landmarkOverlay(tileKeys: List<String>, rideNames: Boolean = false): Map<String, LandmarkTile> = buildMap {
        val installed = synchronized(mapChoiceLock) { installedIds }
        for ((id, requests) in tileKeys.groupBy { it.substringBefore('/') }) {
            if (id !in installed) continue
            synchronized(tileLock) {
                try {
                    val dir = File(root, id)
                    val file = File(dir, "tiles.db")
                    if (!file.isFile) return@synchronized
                    val pack = readInfo(dir)
                    if (!pack.mapsforge) return@synchronized
                    val map = org.mapsforge.map.reader.MapFile(file, "zh")
                    try {
                        MapsforgePoi.open(File(dir, MapsforgePoi.FILE_NAME)).use { poi ->
                            putAll(overlayTileLandmarks(requests, pack.minZoom,
                                { tile -> if (map.supportsTile(tile)) map.readMapData(tile) else null },
                                { tile -> poi?.points(tile).orEmpty() }, rideNames))
                        }
                    } finally { map.close() }
                } catch (_: Exception) {
                    // A damaged or removed region must not hide the other regions or the online map.
                }
            }
        }
    }

    internal fun <T> withCoverageReader(pack: OfflineMapPack, block: ((Int,Int,Int)->Boolean)->T): T {
        val file = File(File(root, pack.id), "tiles.db")
        return if (pack.mapsforge) {
                val map = org.mapsforge.map.reader.MapFile(file, "zh")
                try {
                    block { z, x, y ->
                        val tile = org.mapsforge.core.model.Tile(x, y, z.toByte(), 256)
                        map.supportsTile(tile) && map.readMapData(tile).hasTileData()
                    }
                } finally { map.close() }
            } else open(file).use { db ->
                block { z, x, y ->
                    val row=offlineTileRow(z,x,y,pack.xyz)
                    row!=null && hasRasterTile(db,z,x,row)
                }
            }
    }

    private fun hasRasterTile(db: SQLiteDatabase, z: Int, x: Int, row: Int): Boolean {
        // Route coverage can probe many tiles. Most image dimensions fit in the first few KiB.
        val headerSize=8192
        val args=arrayOf(z.toString(),x.toString(),row.toString())
        val query="SELECT length(tile_data),substr(tile_data,1,$headerSize) FROM tiles WHERE zoom_level=? AND tile_column=? AND tile_row=? LIMIT 1"
        db.rawQuery(query,args).use { cursor ->
            if(!cursor.moveToFirst() || cursor.getLong(0) !in 1L..tileLimit.toLong()) return false
            val header=cursor.getBlob(1)
            if(readableRasterMime(header)!=null) return true
            if(cursor.getLong(0)<=headerSize || rasterMime(header)==null) return false
        }
        // JPEG or WebP can carry large metadata sections ahead of the image dimensions.
        return tileBytes(db,z,x,row)?.let(::readableRasterMime)!=null
    }

    suspend fun overlapping(packs:List<OfflineMapPack>):List<OfflineMapPack> = withContext(Dispatchers.IO) {
        val matched=HashSet<String>()
        for ((i,a) in packs.withIndex()) for (b in packs.drop(i+1)) {
            ensureActive()
            if(a.id in matched && b.id in matched) continue
            // Reject disjoint extents before opening either file.
            if(!confirmedOverlap(a,b) { _,_,_->true }) continue
            val verified = try {
                withCoverageReader(a) { first -> withCoverageReader(b) { second ->
                    confirmedOverlap(a,b) { pack,lat,lon ->
                        ensureActive()
                        val z=14.coerceIn(pack.minZoom,pack.maxZoom)
                        val (x,y)=pointTile(lat,lon,z)
                        (if(pack.id==a.id) first else second)(z,x,y)
                    }
                } }
            } catch(e:CancellationException){throw e} catch(_:Exception){false}
            if(verified){matched+=a.id;matched+=b.id}
        }
        packs.filter { it.id in matched }
    }

    /** Check local data at riding scale without rendering or disturbing the live map cache. */
    suspend fun coverage(pack: OfflineMapPack, course: BikeCourse): RouteTileCoverage {
        val jobContext = currentCoroutineContext()
        return try {
            withCoverageReader(pack) { lookup -> routeTileCoverage(course, pack, {jobContext.ensureActive()}, lookup) }
        } catch (cancel: CancellationException) { throw cancel }
          catch (_: Exception) { RouteTileCoverage.UNVERIFIED }
    }

    suspend fun combinedCoverage(packs:List<OfflineMapPack>,course:BikeCourse):Boolean = withContext(Dispatchers.IO) {
        val normal=packs.filter { it.minZoom<=14 && (it.mapsforge || it.maxZoom>=12) }
        if(normal.size<2) return@withContext false
        val cells=linkedMapOf<Pair<Int,Int>,MutableList<OfflineMapPack>>()
        val world=normal.first().copy(west=-180.0,east=180.0,south=-85.05113,north=85.05113,minZoom=14,maxZoom=14)
        val check=routeTileCoverage(course,world,{ensureActive()}) { _,x,y -> cells[x to y]=mutableListOf();true }
        if(check!=RouteTileCoverage.COMPLETE) return@withContext false
        val n=16384.0
        fun lat(y:Int)=Math.toDegrees(atan(sinh(PI*(1.0-2*y/n))))
        for(pack in normal) {
            try {
                withCoverageReader(pack) { lookup ->
                    val z=minOf(14,pack.maxZoom)
                    val shift=14-z
                    for((xy,available) in cells){
                        ensureActive()
                        val (x,y)=xy
                        val west=x/n*360-180; val east=(x+1)/n*360-180
                        val south=lat(y+1);val north=lat(y)
                        if(pack.south>=north || pack.north<=south)continue
                        if(pack.west<=pack.east && (pack.west>=east || pack.east<=west))continue
                        if(lookup(z,x shr shift,y shr shift))available.add(pack)
                    }
                }
            }catch(e:CancellationException){throw e}catch(_:Exception){continue}
        }
        cells.all { (xy,available)->
            val (x,y)=xy
            unionTileBoundsCover(x/n*360-180,lat(y+1),(x+1)/n*360-180,lat(y),available)
        }
    }

    private fun rasterReader(file: File, xyz: Boolean) = object : OfflineTileReader {
        private val db = open(file)
        override fun tile(z: Int, x: Int, y: Int): OfflineMapTile? {
            val row = offlineTileRow(z, x, y, xyz) ?: return null
            val bytes = tileBytes(db, z, x, row) ?: return null
            val mime = readableRasterMime(bytes) ?: return null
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

    fun downloadedRegion(region: MapRegion, installed: List<OfflineMapPack>): OfflineMapPack? {
        val id = settings.getString("downloadedMap.${region.slug}", null) ?: return null
        return installed.firstOrNull { it.id == id }
    }

    // A picker can outlive the screen that opened it. Check admission again when the URI arrives.
    fun beginImport(uri: Uri, ticket:String):Boolean = startOperation(uri,null,importTicket=ticket)!=null
    fun beginDownload(region: MapRegion, mirror: Boolean):Boolean = startOperation(null, region, mirror)!=null

    @Synchronized fun retryLandmarks(region: MapRegion, id: String): Boolean {
        val last = status.value
        if (last.retryRegion != region || last.readyId != id || downloads.pendingRegion != null) return false
        return startOperation(null, region, landmarkOwner=id) != null
    }

    /** An itinerary owns only the operation it started; an unrelated retained file stays available. */
    @Synchronized fun startRouteDownload(region: MapRegion, mirror:Boolean): Deferred<MapImportState> {
        val pending=downloads.pendingRegion
        if(pending!=null && pending!=region) throw IOException("请先到离线地图处理已有的${pending.name}下载任务。")
        return startOperation(null,region,if(pending==region && downloads.cachedForInstall) downloads.pendingMirror else mirror)
            ?: throw IOException("另一项地图任务正在进行，请稍后重试。")
    }
    fun downloadSpace():MapDiskSpace=downloads.diskSpace()
    fun downloadOrigin(pack: OfflineMapPack) = mapRegions.firstOrNull {
        settings.getString("downloadedMap.${it.slug}", null) == pack.id
    }

    @Synchronized fun discardSavedDownload() {
        if (job?.isCompleted == false || !downloads.heldForRetry) return
        val revision=status.value.revision
        job=importScope.launch {
            downloads.clear()
            status.value=MapImportState(result="已移除下载任务",revision=revision+1)
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Synchronized private fun startOperation(uri: Uri?, region: MapRegion?, mirror: Boolean = false,
        importTicket:String?=null, landmarkOwner: String?=null): Deferred<MapImportState>? {
        if (job?.isCompleted == false) return null
        val revision = status.value.revision
        fun report(n: Long, total: Long?, stage: String) {
            status.value = MapImportState(true, n, total, revision = revision,
                phase = listOfNotNull(stage, region?.name).joinToString(" · "),importTicket=importTicket)
        }
        report(0, null, if (region == null) "正在导入" else "准备下载")
        // Even an immediate cancel must enter the cleanup below. All file and download work runs on IO.
        return importScope.async(start = kotlinx.coroutines.CoroutineStart.ATOMIC) {
            var readyId: String? = null
            var cancelled=false
            var ownsDownload=region != null && downloads.pendingRegion == region && downloads.pendingMirror == mirror
            var completeFile=ownsDownload && downloads.cachedForInstall
            var failure:Exception?=null
            val message = try {
                currentCoroutineContext().ensureActive()
                val previous=region?.let { settings.getString("downloadedMap.${it.slug}",null) }
                val owner=landmarkOwner ?: if (ownsDownload) downloads.poiOwner else null
                val pack = if (owner != null) {
                    // The .map is already usable. Never bring back a region removed during a transfer.
                    if (previous != owner) throw UnavailableMapDownload("地区地图已移除")
                    packs().firstOrNull { it.id == owner && it.mapsforge }
                        ?: throw UnavailableMapDownload("地区地图已移除")
                } else {
                    val downloaded = if (region != null) {
                        if (!ownsDownload) {
                            // A killed process can leave its partial install copy using the space needed for this download.
                            importLock.withLock { cleanImportStages() }
                            downloads.enqueue(region, mirror)
                            ownsDownload=true
                        }
                        downloads.awaitFile(::report).also { completeFile=true }
                    } else null
                    importPack(downloaded?.uri ?: requireNotNull(uri), region, downloaded?.bytes) { n, total ->
                        report(n, total, "正在安装地图")
                    }
                }
                readyId = pack.id
                if (region != null && region.poiBytes > 0L) {
                    currentCoroutineContext().ensureActive()
                    ownsDownload=true
                    val part = downloads.fetchLandmarks(region, mirror, pack, ::report)
                    report(0, null, "正在安装地名")
                    importLock.withLock {
                        cleanImportStages()
                        stageLandmarks(root, part.bytes, { app.contentResolver.openInputStream(part.uri) },
                            { MapsforgePoi.validate(it, pack) }, { publishLandmarks(region, pack, it) })
                    }
                }
                when {
                    previous==pack.id && region.poiBytes == 0L -> "与已安装的${pack.name}地图相同"
                    previous!=null -> "已更新 · " + pack.name
                    else -> "已就绪 · " + pack.name
                }
            } catch (e:Exception) {
                failure=e
                cancelled=e is CancellationException
                when {
                    readyId!=null -> "${region?.name.orEmpty()}地图可用，地名未更新"
                    cancelled -> "已取消"
                    e is IOException -> e.localizedMessage ?: "无法读取文件，请检查可用空间后重试。"
                    e is SecurityException -> "文件访问权限已失效，请重新选择文件。"
                    else -> "无法打开地图，请检查下载服务或重新选择完整的地图文件。"
                }
            } finally {
                if (ownsDownload) {
                    if (readyId!=null || (failure!=null && !keepMapTransferAfter(failure))) downloads.clear()
                    else downloads.holdForRetry(completeFile)
                }
            }
            val retained=downloads.pendingRegion
            val retry=retained ?: region.takeIf { failure!=null && !cancelled }
            MapImportState(result=message,revision=revision+1,readyId=readyId,
                retryRegion=retry,usedMirror=if(retained!=null) downloads.pendingMirror else mirror,
                retryInstall=retained!=null && downloads.cachedForInstall,importTicket=importTicket,
                cancelled=cancelled).also { status.value=it }
        }.also { job=it }
    }

    @Synchronized fun cancelImport() { job?.cancel() }

    @Synchronized private fun publishLandmarks(region: MapRegion, pack: OfflineMapPack, file: File) {
        if (settings.getString("downloadedMap.${region.slug}", null) != pack.id)
            throw IOException("地区地图已更换")
        synchronized(tileLock) {
            val target = File(File(root, pack.id), MapsforgePoi.FILE_NAME)
            closeReaders(pack.id)
            if (!file.renameTo(target)) throw IOException("无法保存地名")
        }
        synchronized(mapChoiceLock) { inventoryChanges.value += 1 }
    }

    private fun cleanImportStages() {
        root.listFiles().orEmpty().filter { it.name.startsWith(".import-") }.forEach { it.deleteRecursively() }
    }

    private suspend fun importPack(uri: Uri, region: MapRegion?, downloadedBytes: Long?,
                                   progress: (Long, Long?) -> Unit): OfflineMapPack = withContext(Dispatchers.IO) {
        importLock.withLock {
            if (!root.isDirectory && !root.mkdirs()) throw IOException("无法创建离线地图目录。")
            // An interrupted copy never appears in the installed catalog.
            cleanImportStages()
            val stage = File(root, ".import-" + UUID.randomUUID())
            if (!stage.mkdir()) throw IOException("无法创建地图临时文件。")
            try {
                val file = File(stage, "tiles.db")
                val resolver = app.contentResolver
                var fallbackName = "离线地图"
                var total = downloadedBytes
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                    if (it.moveToFirst()) {
                        val nameColumn=it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeColumn=it.getColumnIndex(OpenableColumns.SIZE)
                        if(nameColumn>=0) fallbackName = it.getString(nameColumn)?.substringBeforeLast('.')?.take(120) ?: fallbackName
                        if(total==null && sizeColumn>=0 && !it.isNull(sizeColumn)) total = it.getLong(sizeColumn).takeIf { n -> n > 0L }
                    }
                }
                val reserve = mapSpaceReserve
                if (total?.let { it > root.usableSpace - reserve } == true) throw IOException("手机剩余空间不足以保存此地图包。")
                val digest = MessageDigest.getInstance("SHA-256")
                var copied = 0L
                var lastProgress = 0L
                progress(0, total)
                val input = try { resolver.openInputStream(uri) } catch (_: java.io.FileNotFoundException) { null }
                    ?: throw UnavailableMapDownload("文件已移除或无法打开，请重新选择或下载。")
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
                if (total != null && copied != total) throw InvalidMapArchive("文件长度不完整，请重新下载。")
                val id = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
                val target = File(root, id)
                progress(copied, copied)
                val pack = try { inspect(file, id, region?.name ?: fallbackName) }
                    catch (e: IOException) { throw InvalidMapArchive(e.message ?: "地图文件无法读取。") }
                    catch (_: android.database.SQLException) { throw InvalidMapArchive("无法读取 MBTiles 数据库，请确认文件完整并重新选择。") }
                if(region!=null && !pack.mapsforge) throw InvalidMapArchive("下载文件不是此地区的 Mapsforge 地图，请换源重新下载。")
                writeInfo(stage, pack, region?.slug)
                currentCoroutineContext().ensureActive()
                publishMap(stage, target, pack, region)
            } finally {
                if (stage.exists()) stage.deleteRecursively()
            }
        }
    }

    /** The complete content-addressed file exists before the province and its priority switch together.
     * Old copies scheduled by that same commit can be safely reclaimed after process death. */
    @Synchronized private fun publishMap(stage: File, target: File, pack: OfflineMapPack, region: MapRegion?): OfflineMapPack {
        var retired: String? = null
        val installed=publishMapDirectory(stage,target) { existed ->
            val result=if(existed) readInfo(target) else pack
            retired=recordInstalledMap(result.id,target,region,existed)
            result
        }
        // Only a successfully retired, unshared map can donate its index. Rename on the
        // same private volume, after commit, so a failed map update never touches the old file.
        retired?.takeIf(idPattern::matches)?.let { old ->
            val from = File(File(root, old), MapsforgePoi.FILE_NAME)
            val to = File(target, MapsforgePoi.FILE_NAME)
            if (!to.exists() && from.isFile && MapsforgePoi.validate(from, installed)) {
                synchronized(tileLock) {
                    closeReaders(old)
                    closeReaders(installed.id)
                    from.renameTo(to)
                }
            }
        }
        cleanupReplacedCopies()
        return installed
    }

    private fun recordInstalledMap(id:String, target:File, region:MapRegion?, existed:Boolean): String? =
        synchronized(mapChoiceLock) {
            val key=region?.let { "downloadedMap.${it.slug}" }
            val previous=key?.let { settings.getString(it,null) }
            val otherOwners=mapRegions.filter { it!=region }.mapNotNull { settings.getString("downloadedMap.${it.slug}",null) }
            val oldRetired=settings.getStringSet(obsoleteCopies,emptySet()).orEmpty()
            val retire=replacedRegionCopy(previous,id,otherOwners,settings.getBoolean("importedMap.$previous",false))
            val newRetired=(oldRetired-id)+listOfNotNull(retire)
            val manualKey="importedMap.$id"
            val wasManual=settings.getBoolean(manualKey,false)
            val untracked=existed && previous!=id && id !in otherOwners && id !in oldRetired
            val fromDownload=untracked && JSONObject(File(target,"info.json").readText()).has("sourceRegion")
            val manual=wasManual || region==null || (untracked && !fromDownload)
            val before=mapSources(settings)
            val after=before.updatedRegion(previous,id)
            val edit=settings.edit().putStringSet(obsoleteCopies,newRetired)
            if(manual) edit.putBoolean(manualKey,true)
            if(key!=null) edit.putString(key,id)
            if(after!=before) edit.writeMapSources(after)
            if(!edit.commit()) {
                // SharedPreferences may change its in-memory map before reporting disk failure.
                val undo=settings.edit().putStringSet(obsoleteCopies,oldRetired)
                if(manual && !wasManual) undo.remove(manualKey)
                if(key!=null) undo.putString(key,previous)
                if(after!=before) undo.writeMapSources(before)
                undo.commit()
                throw IOException("未能保存安装状态，请释放空间后重试。")
            }
            installedIds=(installedIds-newRetired)+id
            retire
        }

    private fun cleanupReplacedCopies() {
        val retired=settings.getStringSet(obsoleteCopies,emptySet()).orEmpty()
        if(retired.isEmpty()) return
        val remaining=retired.filterTo(mutableSetOf()) { id -> idPattern.matches(id) && !discardFiles(id) }
        if(remaining!=retired) settings.edit().putStringSet(obsoleteCopies,remaining).apply()
    }

    private fun closeReaders(id: String) {
        handles.keys.filter {it.id==id}.forEach {handles.remove(it)?.second?.close()}
    }

    private fun discardFiles(id: String): Boolean {
        val dir=File(root,id)
        synchronized(tileLock) {
            closeReaders(id)
            if(!dir.exists()) return true
            // Hide it from the catalogue before deleting its files.
            val discarded=File(root,".removed-"+UUID.randomUUID())
            if(!dir.renameTo(discarded)) return false
            discarded.deleteRecursively()
        }
        return true
    }

    @Synchronized fun remove(id: String): Boolean {
        if (!idPattern.matches(id)) return false
        if(!discardFiles(id)) return false
        if (status.value.readyId == id) status.value=MapImportState(revision=status.value.revision+1)
        synchronized(mapChoiceLock) {
            installedIds=installedIds-id
            updateMapSources(settings) { it.removed(id) }
            val edit=settings.edit().remove("importedMap.$id")
            mapRegions.map { "downloadedMap.${it.slug}" }.filter { settings.getString(it,null)==id }.forEach(edit::remove)
            // Removal runs on IO. Persist the ownership change before the caller can exit.
            return edit.commit()
        }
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
        if (readableRasterMime(probe) == null)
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

    private fun writeInfo(dir: File, p: OfflineMapPack, sourceRegion:String?=null) {
        val data=JSONObject().putOpt("sourceRegion",sourceRegion)
        .put("name", p.name).put("credit", p.attribution).put("min", p.minZoom).put("max", p.maxZoom)
        .put("west", p.west).put("south", p.south).put("east", p.east).put("north", p.north)
        .put("size", p.bytes).put("xyz", p.xyz).put("mapsforge", p.mapsforge).toString()
        File(dir,"info.json").outputStream().use { out -> out.write(data.toByteArray(Charsets.UTF_8)); out.fd.sync() }
    }

}
