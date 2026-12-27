package cn.roadmeter

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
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
import java.io.File
import java.io.IOException
import java.io.Closeable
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

/** Both MBTiles and POI files belong to an installed pack. Android's default
 * corruption handler must never delete either file when a read fails. */
internal fun File.openMapDatabase(): SQLiteDatabase = SQLiteDatabase.openDatabase(path, null,
    SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
    DatabaseErrorHandler { /* Leave the installed file untouched. */ })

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

internal class OfflineMaps private constructor(private val app: Application) {
    companion object {
        private const val obsoleteCopies = "supersededMapCopies"
        private fun regionDirectory(context:Context)=File(context.noBackupFilesDir,"regional-maps")
        /** Read existing vector resources without starting the download manager or installing a map. */
        fun installedRoadMaps(context:Context):List<Pair<OfflineMapPack,File>> {
            val retired=context.getSharedPreferences("settings",Context.MODE_PRIVATE).getStringSet(obsoleteCopies,emptySet()).orEmpty()
            return installedMapDirectories(regionDirectory(context).listFiles() ?: emptyArray(),retired).mapNotNull { dir ->
                val pack=try {readMapInfo(dir)}catch(_:Exception){return@mapNotNull null}
                val file=MapPart.ROADS.fileIn(dir)
                if(pack.mapsforge && file.isFile) pack to file else null
            }
        }
        @Volatile private var instance: OfflineMaps? = null
        fun get(context: Context): OfflineMaps = instance ?: synchronized(this) {
            instance ?: OfflineMaps(context.applicationContext as Application).also { instance = it }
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
            .mapNotNull { runCatching { readMapInfo(it) }.getOrNull() }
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
                val info = readMapInfo(dir)
                val file = MapPart.ROADS.fileIn(dir)
                val handle = if (info.mapsforge) MapsforgeTiles.open(app, file, dark, pixels, key.rideNames)
                    else MbtilesArchive.reader(file, info.xyz)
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
                    val file = MapPart.ROADS.fileIn(dir)
                    if (!file.isFile) return@synchronized
                    val pack = readMapInfo(dir)
                    if (!pack.mapsforge) return@synchronized
                    val map = org.mapsforge.map.reader.MapFile(file, "zh")
                    try {
                        MapsforgePoi.open(MapPart.LANDMARKS.fileIn(dir)).use { poi ->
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
        val file = MapPart.ROADS.fileIn(File(root, pack.id))
        if (!pack.mapsforge) return MbtilesArchive.withCoverageReader(file, pack.xyz, block)
        val map = org.mapsforge.map.reader.MapFile(file, "zh")
        try {
            return block { z, x, y ->
                val tile = org.mapsforge.core.model.Tile(x, y, z.toByte(), 256)
                map.supportsTile(tile) && map.readMapData(tile).hasTileData()
            }
        } finally { map.close() }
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
            val result=if(downloads.clear()) "已移除下载任务" else "未能清除下载状态，请释放空间后重试。"
            status.value=MapImportState(result=result,revision=revision+1)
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
            var transferSaved=true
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
                            importLock.withLock { cleanMapStages(root) }
                            downloads.enqueue(region, mirror)
                            ownsDownload=true
                        }
                        downloads.awaitFile(::report).also { completeFile=true }
                    } else null
                    importLock.withLock {
                        cleanMapStages(root)
                        stageRoadMap(root, app.contentResolver, downloaded?.uri ?: requireNotNull(uri),
                            region, downloaded?.bytes, { n, total -> report(n, total, "正在安装地图") },
                            ::publishMap)
                    }
                }
                readyId = pack.id
                if (region != null && region.poiBytes > 0L) {
                    currentCoroutineContext().ensureActive()
                    ownsDownload=true
                    val part = downloads.fetchLandmarks(region, mirror, pack, ::report)
                    report(0, null, "正在安装地名")
                    importLock.withLock {
                        cleanMapStages(root)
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
                    transferSaved=if (readyId!=null || (failure!=null && !keepMapTransferAfter(failure))) downloads.clear()
                    else downloads.holdForRetry(completeFile)
                }
            }
            val retained=downloads.pendingRegion
            val retry=retained ?: region.takeIf { failure!=null && !cancelled }
            val result=if(transferSaved) message else "$message · 下载状态未保存，请检查手机空间"
            MapImportState(result=result,revision=revision+1,readyId=readyId,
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
            val target = MapPart.LANDMARKS.fileIn(File(root, pack.id))
            closeReaders(pack.id)
            if (!file.renameTo(target)) throw IOException("无法保存地名")
        }
        synchronized(mapChoiceLock) { inventoryChanges.value += 1 }
    }

    /** The complete content-addressed file exists before the province and its priority switch together.
     * Old copies scheduled by that same commit can be safely reclaimed after process death. */
    @Synchronized private fun publishMap(stage: File, pack: OfflineMapPack, region: MapRegion?): OfflineMapPack {
        val target = File(root, pack.id)
        var retired: String? = null
        val installed=publishMapDirectory(stage,target) { existed ->
            val result=if(existed) readMapInfo(target) else pack
            retired=recordInstalledMap(result.id,target,region,existed)
            result
        }
        // Only a successfully retired, unshared map can donate its index. Rename on the
        // same private volume, after commit, so a failed map update never touches the old file.
        retired?.takeIf(idPattern::matches)?.let { old ->
            val from = MapPart.LANDMARKS.fileIn(File(root, old))
            val to = MapPart.LANDMARKS.fileIn(target)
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
            val fromDownload=untracked && hasDownloadOrigin(target)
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
                if (!undo.commit()) throw IOException("未能恢复地图设置，请释放空间后重试。")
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
}
