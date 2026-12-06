package cn.roadmeter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.*
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.CRC32
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Validate the complete PNG, including its IEND and chunk CRCs; several decoders accept partial images. */
internal fun validTerrainPng(bytes: ByteArray): Boolean {
    if (bytes.size !in 57..terrainTileByteLimit) return false
    val input = DataInputStream(bytes.inputStream())
    if (input.readLong() != -8552249625308161526L) return false
    var offset = 8
    var imageData = false
    val crc = CRC32()
    while (bytes.size - offset >= 12) {
        val length = input.readInt()
        if (length < 0 || length > bytes.size - offset - 12) return false
        val type = input.readInt()
        if (offset == 8 && (type != 0x49484452 || length != 13)) return false
        if (type == 0x49484452) {
            if (offset != 8) return false
            val header = DataInputStream(ByteArrayInputStream(bytes, offset + 8, length))
            if (header.readInt() != 256 || header.readInt() != 256 || header.readUnsignedByte() != 8 ||
                header.readUnsignedByte() !in setOf(2, 3, 6)) return false
        }
        crc.reset()
        crc.update(bytes, offset + 4, length + 4)
        input.skipBytes(length)
        if (crc.value != (input.readInt().toLong() and 0xffffffffL)) return false
        offset += length + 12
        if (type == 0x49444154 && length > 0) imageData = true
        if (type == 0x49454e44) return length == 0 && offset == bytes.size && imageData
    }
    return false
}

private fun decodeTerrain(bytes: ByteArray): IntArray? {
    if (!validTerrainPng(bytes)) return null
    val options = BitmapFactory.Options().apply {
        inPreferredConfig = Bitmap.Config.ARGB_8888
        inScaled = false
        inPremultiplied = false
    }
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
    return try {
        if (bitmap.width != 256 || bitmap.height != 256) null
        else IntArray(256 * 256).also { bitmap.getPixels(it, 0, 256, 0, 0, 256, 256) }
            .takeIf { pixels -> pixels.any { terrainElevation(it) != null } }
    } finally { bitmap.recycle() }
}

internal class TransferLimit(val limit: Long) {
    var bytes = 0L
    fun check(amount: Long) {
        if (amount > limit - bytes) throw InvalidTerrainTile("已达到本次下载上限，可重试未完成的部分。")
    }
}
private class InvalidTerrainTile(message: String): IOException(message)

internal data class TerrainRouteFiles(val entry: CourseEntry, val tiles: Set<TerrainTile>, val savedTiles:Set<TerrainTile>?) {
    val managed get() = savedTiles != null
}
internal data class TerrainRemoval(val routeId: String?, val files: Map<TerrainTile, Long>,
    val common: Map<TerrainTile,Long>, val usedBy: List<String>, private val savedTiles:Set<TerrainTile>?,
    val areaId:String?=null, private val savedArea:TerrainArea?=null, val selectedTiles:Set<TerrainTile>?=null) {
    val shared get() = common.size
    val estimatedBytes get() = files.values.sum()
    val canRemove get() = if(areaId!=null) savedArea!=null else if(routeId == null) files.isNotEmpty() else savedTiles != null
}
internal data class TerrainInventory(val sizes: Map<TerrainTile, Long>, val usable: Set<TerrainTile>, val routes: List<TerrainRouteFiles>,
    val areas: List<TerrainArea> = emptyList()) {
    val totalBytes get() = sizes.values.sum()
    val managedRoutes = routes.filter { it.managed }
    private val owned = managedRoutes.flatMapTo(HashSet()) { it.savedTiles.orEmpty() }.apply {
        for(area in areas) addAll(area.tiles)
    }
    private val unassigned = sizes.filterKeys { it !in owned }
    val unassignedBytes get() = unassigned.values.sum()
    val unassignedTiles get() = unassigned.size
    fun estimatedMissingBytes(route: TerrainRouteFiles):Long {
        if(route.tiles.size !in 1..terrainTileLimit) return 0L
        val local=route.tiles.filter(usable::contains).mapNotNull(sizes::get)
        return (route.tiles.size-local.size)*typicalTileBytes(local,sizes.values)
    }
    fun removal(id: String?) = removalPreview(id,null,null)
    fun removalForArea(id:String) = removalPreview(null,id,null)
    fun removalForTiles(tiles:Set<TerrainTile>) = removalPreview(null,null,tiles.toSet())

    private fun removalPreview(id:String?, areaId:String?, selected:Set<TerrainTile>?): TerrainRemoval {
        val saved = id?.let { routes.firstOrNull { it.entry.id == id }?.savedTiles }
        val area = areaId?.let { areas.firstOrNull { it.id == areaId } }
        val target = when {
            id != null -> saved.orEmpty()
            areaId != null -> area?.tiles.orEmpty()
            selected != null -> selected
            else -> unassigned.keys
        }
        val present = target.intersect(sizes.keys)
        val retained = HashSet<TerrainTile>()
        val names = mutableListOf<String>()
        for(route in routes) {
            if(route.entry.id == id) continue
            // Also protect coverage borrowed by a route that was never explicitly downloaded.
            val shared = (route.tiles + route.savedTiles.orEmpty()).intersect(present)
            if(shared.isNotEmpty()) {
                retained += shared
                names += route.entry.name
            }
        }
        for (other in areas) {
            if (other.id == areaId) continue
            val shared = other.tiles.intersect(present)
            if (shared.isNotEmpty()) { retained += shared; names += other.name }
        }
        return TerrainRemoval(id, sizes.filterKeys { it in present && it !in retained },
            sizes.filterKeys(retained::contains), names, saved, areaId, area, selected)
    }
}

private fun typicalTileBytes(local: List<Long>, nearby: Collection<Long>):Long {
    val sample=local.ifEmpty { nearby.asSequence().filter { it in 57L..terrainTileByteLimit.toLong() }.take(128).toList() }
    return sample.sorted().getOrNull(sample.size/2) ?: 40L*1024
}

internal class TerrainElevationStore(
    private val directory: File,
    private val decode: (ByteArray) -> IntArray?,
    private val load: suspend (TerrainTile, TransferLimit) -> ByteArray,
    private val backup: suspend (TerrainTile, TransferLimit) -> ByteArray = load,
    private val courseForTerrain: (CourseLibrary, String) -> BikeCourse? = CourseLibrary::load,
    private val libraryForWrites:CourseLibrary?=null
) {
    constructor(context: Context) : this(directory(context),
        ::decodeTerrain, { tile, budget -> fetchTerrainTile(tile, budget, "elevation-tiles-prod.s3.us-east-1.amazonaws.com") },
        { tile, budget -> fetchTerrainTile(tile, budget, "elevation-tiles-prod.s3.amazonaws.com") },
        { library, id -> library.loadForNavigation(context.applicationContext, id) },CourseLibrary(context))
    private fun file(x: Int, y: Int) = File(directory, "${x}_${y}.png")
    private val owners = File(directory, "routes-v1")
    private val areaOwners = File(directory, "areas-v1")

    private fun areaFile(id:String):File {
        require(Regex("[A-Za-z0-9_-]{1,100}").matches(id)) { "高程地区标识无效。" }
        // Stable on both case-sensitive and case-insensitive filesystems.
        val key=java.util.UUID.nameUUIDFromBytes(id.toByteArray(Charsets.UTF_8))
        return File(areaOwners,"$key.area")
    }

    private fun readArea(path:File):TerrainArea? {
        if (!path.exists()) return null
        fun invalid():Nothing = throw IOException("高程地区清单无法读取。")
        if (path.length() !in 44L..2048) invalid()
        val bytes=path.readBytes()
        val length=bytes.size-4
        val crc=CRC32().apply { update(bytes,0,length) }
        return DataInputStream(bytes.inputStream()).use { input ->
            if(input.readInt()!=1) invalid()
            val id=input.readUTF()
            val name=input.readUTF()
            val region=input.readUTF().ifEmpty { null }
            val bounds=TerrainBounds(input.readDouble(),input.readDouble(),input.readDouble(),input.readDouble())
            val area=TerrainArea(id,name,bounds,region)
            if (input.readInt()!=crc.value.toInt() || input.read()!=-1 || area.manifest.issue!=null ||
                areaFile(id)!=path) invalid()
            area
        }
    }

    private fun listAreas():List<TerrainArea> = synchronized(ownerLock) {
        if(!areaOwners.isDirectory) return emptyList()
        Files.newDirectoryStream(areaOwners.toPath(),"*.area").use { files ->
            files.mapNotNull { readArea(it.toFile()) }.sortedWith(compareBy({ it.name }, { it.id }))
        }
    }

    private fun saveArea(area:TerrainArea,request:TerrainSaveRequest?):Boolean = synchronized(ownerLock) {
        val path=areaFile(area.id)
        checkRequest(path,request)
        val existing=readArea(path)
        if(existing==area) return false
        if(existing!=null) throw IOException("此地区的保存范围已变化，请重新选择。")
        if(!areaOwners.isDirectory && !areaOwners.mkdirs() && !areaOwners.isDirectory) throw IOException("无法保存高程地区清单。")
        val data=ByteArrayOutputStream()
        DataOutputStream(data).use { out ->
            out.writeInt(1); out.writeUTF(area.id); out.writeUTF(area.name); out.writeUTF(area.regionId.orEmpty())
            val (west,south,east,north)=area.bounds
            out.writeDouble(west);out.writeDouble(south);out.writeDouble(east);out.writeDouble(north)
        }
        val body=data.toByteArray()
        val pending=File.createTempFile("area-",".part",areaOwners)
        try {
            FileOutputStream(pending).use { stream ->
                val out=DataOutputStream(stream)
                out.write(body); out.writeInt(CRC32().apply { update(body) }.value.toInt())
                stream.fd.sync()
            }
            Files.move(pending.toPath(),path.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            true
        } finally { pending.delete() }
    }

    private fun ownerFile(id:String):File {
        require(ownerId.matches(id)) { "路书标识无效。" }
        return File(owners,"$id.tiles")
    }

    private fun savedTiles(id:String):Set<TerrainTile>? {
        val path=ownerFile(id)
        return try {
            DataInputStream(path.inputStream().buffered()).use { input ->
                val count=input.readInt()
                if(count !in 1..terrainTileLimit) throw IOException("高程离线清单无法读取。")
                val result=HashSet<TerrainTile>(count)
                repeat(count) {
                    val x=input.readUnsignedShort()
                    val y=input.readUnsignedShort()
                    if(x>4095 || y>4095 || !result.add(TerrainTile(x,y))) throw IOException("高程离线清单无法读取。")
                }
                if(input.read()!=-1) throw IOException("高程离线清单无法读取。")
                result
            }
        } catch(e:FileNotFoundException) {
            if(!path.exists()) null else throw e
        }
    }

    private fun currentRequest(id:String, request:TerrainSaveRequest?) {
        checkRequest(ownerFile(id),request)
    }
    private fun checkRequest(file:File,request:TerrainSaveRequest?) {
        if(synchronized(ownerLock) { requests[request] != file }) throw IOException("离线清单已变化，请重新确认。")
    }

    private fun saveOwner(id:String, tiles:Set<TerrainTile>, request:TerrainSaveRequest?):Boolean = synchronized(ownerLock) {
        currentRequest(id,request)
        if(savedTiles(id)==tiles) return false
        if(!owners.isDirectory && !owners.mkdirs() && !owners.isDirectory) throw IOException("无法保存高程离线清单。")
        val pending=File.createTempFile("route-", ".part", owners)
        try {
            FileOutputStream(pending).use { stream ->
                val out=DataOutputStream(stream.buffered())
                out.writeInt(tiles.size)
                for(tile in tiles) { out.writeShort(tile.x); out.writeShort(tile.y) }
                out.flush()
                stream.fd.sync()
            }
            Files.move(pending.toPath(),ownerFile(id).toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            true
        } finally { pending.delete() }
    }

    /** Tiles are published only after decoding and checksum validation. No network is used by readers. */
    fun cachedTile(x: Int, y: Int): File? = if (x in 0..4095 && y in 0..4095)
        file(x, y).takeIf { it.isFile && it.length() in 57L..terrainTileByteLimit.toLong() } else null
    fun hasCachedTiles(): Boolean = directory.isDirectory && Files.newDirectoryStream(directory.toPath(), "*.png").use {
        paths -> paths.iterator().hasNext()
    }

    private fun storedTileSizes(forEstimate:Boolean=false):Map<TerrainTile,Long> {
        val sizes=mutableMapOf<TerrainTile,Long>()
        if (directory.isDirectory) Files.newDirectoryStream(directory.toPath(), "*.png").use { paths ->
            for (path in paths) {
                val name = path.fileName.toString().removeSuffix(".png").split('_')
                if (name.size != 2) continue
                val x = name[0].toIntOrNull() ?: continue
                val y = name[1].toIntOrNull() ?: continue
                if (x in 0..4095 && y in 0..4095 && path.fileName.toString() == "${x}_${y}.png" && Files.isRegularFile(path)) {
                    val bytes=Files.size(path)
                    if(!forEstimate || bytes in 57L..terrainTileByteLimit.toLong()) sizes[TerrainTile(x,y)]=bytes
                    if(forEstimate && sizes.size>=128) break
                }
            }
        }
        return sizes
    }

    /** Used from the local map request thread. Legacy and unassociated files have real map bounds too. */
    fun cachedTiles():List<TerrainTile> = storedTileSizes().keys.filter { validatedSize(it)!=null }

    /** A legacy or draft tile remains available without putting a coincident route on the download list. */
    private fun inventorySnapshot(library: CourseLibrary, checkActive: ()->Unit): TerrainInventory {
        val sizes=storedTileSizes()
        val entries=library.withStableEntries {
            val list=library.list()
            // Removing a course makes its remaining tiles ordinary cache. Do not revive the old
            // entry when a course with the same content ID is subsequently imported again.
            if(owners.isDirectory) synchronized(ownerLock) {
                val ids=list.mapTo(HashSet()) { it.id }
                Files.newDirectoryStream(owners.toPath(),"*.tiles").use { paths ->
                    for(path in paths) {
                        val id=path.fileName.toString().removeSuffix(".tiles")
                        if(ownerId.matches(id) && id !in ids && library.get(id)==null) Files.deleteIfExists(path)
                    }
                }
            }
            list
        }
        val routes = entries.map { entry ->
            checkActive()
            val course=courseForTerrain(library,entry.id) ?: throw IOException("路书已变化，请重新查看高程。")
            TerrainRouteFiles(entry, terrainManifest(course).tiles,savedTiles(entry.id))
        }
        val usable=sizes.keys.filterTo(HashSet()) { tile -> checkActive();validatedSize(tile)!=null }
        return TerrainInventory(sizes, usable, routes, listAreas())
    }

    suspend fun inventory(library: CourseLibrary): TerrainInventory = withContext(Dispatchers.IO) {
        val context=currentCoroutineContext()
        inventorySnapshot(library) { context.ensureActive() }
    }

    suspend fun remove(library: CourseLibrary, approved: TerrainRemoval) = withContext(Dispatchers.IO) {
        val context=currentCoroutineContext()
        transferLock.withLock {
            library.withStableEntries {
                val inventory = inventorySnapshot(library) { context.ensureActive() }
                val current = when {
                    approved.areaId!=null -> inventory.removalForArea(approved.areaId)
                    approved.selectedTiles!=null -> inventory.removalForTiles(approved.selectedTiles)
                    else -> inventory.removal(approved.routeId)
                }
                if (current != approved) throw IOException("本机高程或路书已变化，请重新查看后移除。")
                if (current.canRemove) {
                    var changed = false
                    try {
                        for (tile in current.files.keys) {
                            context.ensureActive()
                            val path = file(tile.x, tile.y)
                            if (Files.deleteIfExists(path.toPath())) changed = true
                            synchronized(validationCache) { validationCache.remove(path.absolutePath) }
                        }
                        // Keep the entry retryable if removal failed partway. Shared files always stay on disk.
                        current.routeId?.let { if(clearOwner(directory,it)) changed=true }
                        current.areaId?.let { id -> synchronized(ownerLock) {
                            val file=areaFile(id)
                            requests.entries.removeAll { it.value==file }
                            if(Files.deleteIfExists(file.toPath())) changed=true
                        } }
                    } finally { if(changed) changedRevision.update { it+1 } }
                }
            }
        }
    }

    private fun cachedData(tile: TerrainTile): IntArray? {
        val f = cachedTile(tile.x, tile.y) ?: return null
        return try { decode(f.readBytes()) } catch (_: IOException) { null }
    }

    // A cache file is immutable between atomic replacements. Reuse its validation result across screens.
    private fun validatedSize(tile: TerrainTile): Long? {
        val file = cachedTile(tile.x, tile.y) ?: return null
        val stamp = FileStamp(file.length(), file.lastModified())
        val key = file.absolutePath
        if (synchronized(validationCache) { validationCache[key] } == stamp) return stamp.bytes
        if (cachedData(tile) == null) return null
        synchronized(validationCache) { validationCache[key] = stamp }
        return stamp.bytes
    }

    suspend fun inspect(course: BikeCourse, courseId:String?=null): TerrainPlan = withContext(Dispatchers.IO) {
        val request=courseId?.let { id ->
            fun create()=synchronized(ownerLock) { TerrainSaveRequest().also { requests[it]=ownerFile(id) } }
            libraryForWrites?.withStableEntries {
                if(libraryForWrites.get(id)==null) throw IOException("这条路书已移除。")
                create()
            } ?: create()
        }
        inspectManifest(terrainManifest(course),courseId,courseId?.let(::savedTiles)!=null,request)
    }

    suspend fun inspect(area:TerrainArea):TerrainPlan = withContext(Dispatchers.IO) {
        val manifest=area.manifest
        if (manifest.issue!=null) return@withContext TerrainPlan(manifest,0,0,0,area=area)
        val (managed,request)=synchronized(ownerLock) {
            val file=areaFile(area.id)
            val existing=readArea(file)
            if(existing!=null && existing!=area) throw IOException("此地区的保存范围已变化，请重新选择。")
            (existing!=null) to TerrainSaveRequest().also { requests[it]=file }
        }
        inspectManifest(manifest,null,managed,request,area)
    }

    private suspend fun inspectManifest(manifest:TerrainManifest,courseId:String?,managed:Boolean,
        request:TerrainSaveRequest?,area:TerrainArea?=null):TerrainPlan {
        val context=currentCoroutineContext()
        var missing = 0
        var bytes = 0L
        val sizes = mutableListOf<Long>()
        for (tile in manifest.tiles) {
            context.ensureActive()
            val size = validatedSize(tile)
            if (size == null) missing++
            else { bytes += size; sizes += size }
        }
        val nearby=if(sizes.isEmpty()) storedTileSizes(forEstimate=true).values else emptyList()
        return TerrainPlan(manifest, missing, bytes, typicalTileBytes(sizes,nearby),courseId,managed,request,area)
    }

    suspend fun download(plan: TerrainPlan, onProgress: (Int, Int) -> Unit = { _, _ -> }): Long =
        transfer(plan, false, onProgress)
    suspend fun refresh(plan: TerrainPlan, onProgress: (Int, Int) -> Unit = { _, _ -> }): Long =
        transfer(plan, true, onProgress)

    private suspend fun transfer(plan: TerrainPlan, refresh: Boolean, progress: (Int, Int) -> Unit): Long =
        withContext(Dispatchers.IO) {
            require(plan.canDownload) { plan.issue ?: "路书范围超出下载限制。" }
            var changed = false
            val budget = TransferLimit(if (refresh) plan.maxRefreshBytes else plan.maxDownloadBytes)
            transferLock.withLock {
                try {
                    if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory)
                        throw IOException("无法创建地形数据目录。")
                    Files.newDirectoryStream(directory.toPath(), ".dem-*.part").use { paths ->
                        for (path in paths) Files.deleteIfExists(path)
                    }
                    val pending = plan.manifest.tiles.filter { tile ->
                        ensureActive()
                        refresh || validatedSize(tile) == null
                    }
                    if(!refresh && pending.size>plan.missingTiles) throw IOException("本机高程已变化，请重新确认下载范围。")
                    plan.routeId?.let { if(saveOwner(it,plan.manifest.tiles,plan.saveRequest)) changed=true }
                    plan.area?.let { if(saveArea(it,plan.saveRequest)) {
                        changedRevision.update { revision -> revision+1 }
                        changed=true
                    } }
                    progress(0, pending.size)
                    var useBackup = false
                    suspend fun receive(tile: TerrainTile): ByteArray {
                        plan.routeId?.let { currentRequest(it,plan.saveRequest) }
                        val bytes = if (useBackup) backup(tile, budget) else load(tile, budget)
                        if (decode(bytes) == null) throw IOException("收到的高程数据无效，请重试。")
                        return bytes
                    }
                    for ((index, tile) in pending.withIndex()) {
                        ensureActive()
                        val bytes = try { receive(tile) }
                        catch (e: InvalidTerrainTile) { throw e }
                        catch (_: IOException) {
                            delay(650)
                            useBackup = !useBackup
                            receive(tile)
                        }
                        val temp = File.createTempFile(".dem-", ".part", directory)
                        try {
                            temp.writeBytes(bytes)
                            ensureActive()
                            val destination = file(tile.x, tile.y)
                            synchronized(ownerLock) {
                                plan.routeId?.let { currentRequest(it,plan.saveRequest) }
                                Files.move(temp.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING,
                                    StandardCopyOption.ATOMIC_MOVE)
                            }
                            synchronized(validationCache) {
                                validationCache[destination.absolutePath] = FileStamp(bytes.size.toLong(), destination.lastModified())
                            }
                            changed = true
                        } finally { temp.delete() }
                        progress(index + 1, pending.size)
                    }
                    budget.bytes
                } finally { if (changed) changedRevision.update { it + 1 } }
            }
        }

    suspend fun profile(plan: TerrainPlan): TerrainProfile = withContext(Dispatchers.IO) {
        val images = object : LinkedHashMap<TerrainTile, IntArray?>(12, .75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TerrainTile, IntArray?>?) = size > 12
        }
        val points = plan.manifest.points.map { point ->
            ensureActive()
            var valid = point.pixel != null
            var height = 0.0
            point.pixel?.visitPixels { tile, x, y, weight ->
                if (!images.containsKey(tile)) images[tile] = cachedData(tile)
                val elevation = images[tile]?.get(y * 256 + x)?.let(::terrainElevation)
                if (elevation == null) valid = false else height += elevation * weight
            }
            TerrainSample(point.distanceM, height.takeIf { valid }, point.segment)
        }
        analyzeTerrain(points)
    }

    companion object {
        private data class FileStamp(val bytes: Long, val modified: Long)
        // Keep stamps, never decoded bitmaps. An inventory scan followed by opening a
        // downloaded region should not decode that whole region a second time.
        private val validationCache = object : LinkedHashMap<String, FileStamp>(256, .75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FileStamp>?) = size > terrainAreaTileLimit * 8
        }
        private val transferLock = Mutex()
        private val ownerLock = Any()
        private val requests = java.util.WeakHashMap<TerrainSaveRequest, File>()
        private val ownerId = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        fun directory(context: Context) = File(context.applicationContext.noBackupFilesDir,"terrain-terrarium-z12")
        private fun clearOwner(directory:File,id:String):Boolean = synchronized(ownerLock) {
            require(ownerId.matches(id))
            val file=File(File(directory,"routes-v1"),"$id.tiles")
            requests.entries.removeAll { it.value==file }
            Files.deleteIfExists(file.toPath())
        }
        fun forgetRoute(directory:File,id:String) {
            clearOwner(directory,id)
            changedRevision.update { it+1 }
        }
        private val changedRevision = MutableStateFlow(0L)
        val revision: StateFlow<Long> get() = changedRevision
    }
}

/** The anonymous request contains only the public z/x/y tile address. */
private suspend fun fetchTerrainTile(tile: TerrainTile, budget: TransferLimit, host: String): ByteArray =
    withTimeoutOrNull(18_000L) { readTerrainTile(tile, budget, host) }
        ?: throw IOException("地形数据源响应超时，请重试。")

private suspend fun readTerrainTile(tile: TerrainTile, budget: TransferLimit, host: String): ByteArray =
    suspendCancellableCoroutine { continuation ->
        val conn = URL("https://$host/terrarium/12/${tile.x}/${tile.y}.png")
            .openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.connectTimeout = 7500
        conn.readTimeout = 9000
        conn.setRequestProperty("Accept-Encoding", "identity")
        continuation.invokeOnCancellation {
            Dispatchers.IO.dispatch(kotlin.coroutines.EmptyCoroutineContext, Runnable { conn.disconnect() })
        }
        try {
            budget.check(1)
            val status = conn.responseCode
            if (status == 404) throw InvalidTerrainTile("数据源暂未提供这块地形。")
            if (status != 200) throw IOException("地形数据源暂不可用（HTTP $status）。")
            val length = conn.contentLengthLong
            if (length > terrainTileByteLimit || length == 0L) throw InvalidTerrainTile("收到的高程数据大小无效。")
            if (length > 0) budget.check(length)
            val data = ByteArrayOutputStream(if (length > 0) length.toInt() else 32768)
            conn.inputStream.use { stream ->
                val buffer = ByteArray(8192)
                while (true) {
                    if (!continuation.isActive) throw CancellationException()
                    if (length >= 0 && data.size().toLong() == length) break
                    val allowance = minOf(buffer.size.toLong(), budget.limit - budget.bytes,
                        (terrainTileByteLimit - data.size()).toLong())
                    if (allowance <= 0) {
                        if (length < 0 && validTerrainPng(data.toByteArray())) break
                        throw InvalidTerrainTile("已达到本次传输上限，可重试未完成的部分。")
                    }
                    val n = stream.read(buffer, 0, allowance.toInt())
                    if (n < 0) break
                    budget.bytes += n
                    if (data.size() + n > terrainTileByteLimit) throw InvalidTerrainTile("收到的高程数据超出大小限制。")
                    data.write(buffer, 0, n)
                }
            }
            if (length > 0 && length != data.size().toLong()) throw IOException("高程数据下载中断，可重试未完成的部分。")
            continuation.resume(data.toByteArray())
        } catch (e: Exception) {
            if (continuation.isActive) continuation.resumeWithException(e)
        } finally { conn.disconnect() }
    }
