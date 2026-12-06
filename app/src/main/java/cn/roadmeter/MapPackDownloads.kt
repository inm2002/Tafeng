package cn.roadmeter

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.storage.StorageManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.util.Locale
import java.util.UUID

internal data class MapRegion(val slug: String, val name: String, val approximateMb: String) {
    val path get() = (if (slug == "taiwan") "asia/" else "asia/china/") + slug + ".map"
    val estimatedBytes get() = kotlin.math.ceil(approximateMb.toDouble() * 1024 * 1024).toLong()
}

internal const val mapSpaceReserve = 16L * 1024 * 1024

internal fun neededMapSpace(bytes:Long, sharedVolume:Boolean):Long {
    val copies=if(sharedVolume) 2 else 1
    return if(bytes>(Long.MAX_VALUE-mapSpaceReserve)/copies) Long.MAX_VALUE else bytes*copies+mapSpaceReserve
}

internal fun mapSize(bytes: Long): String = when {
    bytes < 1024L * 1024 -> "${(bytes + 1023) / 1024} KB"
    bytes < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
    else -> String.format(Locale.US, "%.2f GB", bytes / 1073741824.0)
}

// A completed system download and its validated private copy coexist until installation commits.
internal fun enoughSpaceForMap(bytes: Long, downloadFree: Long, installFree: Long, sharedVolume: Boolean): Boolean {
    if (bytes <= 0) return false
    return if (sharedVolume) bytes <= (minOf(downloadFree, installFree) - mapSpaceReserve) / 2
    else bytes <= downloadFree - mapSpaceReserve && bytes <= installFree - mapSpaceReserve
}

internal class UnavailableMapDownload(message: String) : IOException(message)
internal class InvalidMapArchive(message: String) : IOException(message)
internal fun keepMapTransferAfter(failure: Exception?) = failure != null && failure !is CancellationException &&
    failure !is UnavailableMapDownload && failure !is InvalidMapArchive

internal data class DownloadedMapFile(val uri: Uri, val bytes: Long?)
internal data class MapDiskSpace(val downloadFree: Long, val installFree: Long, val shared: Boolean)

// Mapsforge's China directory uses these English filenames. Offer only listed regions.
internal val mapRegions = """
anhui 安徽 52
beijing 北京 34
chongqing 重庆 36
fujian 福建 48
gansu 甘肃 104
guangdong 广东 169
guangxi 广西 66
guizhou 贵州 38
hainan 海南 19
hebei 河北 127
heilongjiang 黑龙江 82
henan 河南 64
hong-kong 香港 28
hubei 湖北 64
hunan 湖南 58
inner-mongolia 内蒙古 171
jiangsu 江苏 94
jiangxi 江西 57
jilin 吉林 46
liaoning 辽宁 40
macau 澳门 2.3
ningxia 宁夏 14
qinghai 青海 46
shaanxi 陕西 118
shandong 山东 86
shanghai 上海 28
shanxi 山西 42
sichuan 四川 127
taiwan 台湾 243
tianjin 天津 16
tibet 西藏 100
xinjiang 新疆 134
yunnan 云南 99
zhejiang 浙江 96
""".trim().lines().map {
    val (slug, name, mb) = it.split(' ')
    MapRegion(slug, name, mb)
}

internal fun provinceName(filename: String) = mapRegions.find { it.slug.equals(filename, true) }?.name

internal fun regionMapUrl(region: MapRegion, mirror: Boolean): String {
    val host = if (mirror) "https://ftp-stud.hs-esslingen.de/pub/Mirrors/download.mapsforge.org"
        else "https://download.mapsforge.org"
    return "$host/maps/v5/${region.path}"
}

/** DownloadManager can keep the user's one requested map across network and process interruptions. */
internal class MapPackDownloads(private val app: Context) {
    private val manager = app.getSystemService(DownloadManager::class.java)
    private val prefs = app.getSharedPreferences("offline-map-download", Context.MODE_PRIVATE)
    val pendingRegion get() = mapRegions.find { it.slug == prefs.getString("region", null) }
    val pendingMirror get() = prefs.getBoolean("mirror",false)
    val heldForRetry get() = prefs.getBoolean("retry",false)
    val cachedForInstall get() = prefs.getBoolean("cached",false)

    fun holdForRetry(cached: Boolean) { prefs.edit().putBoolean("retry",true).putBoolean("cached",cached).commit() }

    fun diskSpace(): MapDiskSpace {
        val external = app.getExternalFilesDir("map-downloads") ?: throw IOException("下载存储暂不可用。")
        val internal = app.noBackupFilesDir
        val volumes = app.getSystemService(StorageManager::class.java)
        val shared = try { volumes.getUuidForPath(external) == volumes.getUuidForPath(internal) }
            catch (_: IOException) { true } // Treat an unidentified volume conservatively.
            catch (_: RuntimeException) { true }
        return MapDiskSpace(external.usableSpace,internal.usableSpace,shared)
    }

    fun enqueue(region: MapRegion, mirror: Boolean) {
        val space=diskSpace()
        if (!enoughSpaceForMap(region.estimatedBytes, space.downloadFree, space.installFree, space.shared))
            throw IOException(if(space.shared) "手机空间不足，下载和安装约需 ${mapSize(neededMapSpace(region.estimatedBytes,true))} 可用空间。"
                else "空间不足，下载位置和应用存储各需约 ${mapSize(neededMapSpace(region.estimatedBytes,false))} 可用空间。")
        val url = regionMapUrl(region,mirror)
        val request = DownloadManager.Request(Uri.parse(url)).setTitle("踏风 · ${region.name}离线地图")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationInExternalFilesDir(app, "map-downloads", "${UUID.randomUUID()}.map")
            .setAllowedOverRoaming(false)
        val previous = prefs.getLong("id", -1)
        val previousRegion=pendingRegion
        val previousMirror=pendingMirror
        val previousRetry=heldForRetry
        val previousCached=cachedForInstall
        val id = manager.enqueue(request)
        if (!prefs.edit().clear().putString("region", region.slug).putLong("id", id).putBoolean("mirror",mirror).commit()) {
            manager.remove(id)
            val restore=prefs.edit().clear()
            if(previousRegion!=null && previous>=0) restore.putString("region",previousRegion.slug).putLong("id",previous)
                .putBoolean("mirror",previousMirror).putBoolean("retry",previousRetry).putBoolean("cached",previousCached)
            restore.commit()
            throw IOException("无法保存下载任务，请检查手机空间。")
        }
        if (previous >= 0) runCatching { manager.remove(previous) }
    }

    suspend fun awaitFile(progress: (Long, Long?, String) -> Unit): DownloadedMapFile {
        val id = prefs.getLong("id", -1)
        while (true) {
            manager.query(DownloadManager.Query().setFilterById(id))?.use { c ->
                if (!c.moveToFirst()) throw UnavailableMapDownload("下载任务已移除，请重新下载。")
                fun number(column: String) = c.getLong(c.getColumnIndexOrThrow(column))
                val total = number(DownloadManager.COLUMN_TOTAL_SIZE_BYTES).takeIf { it > 0 }
                val bytes = number(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR).coerceAtLeast(0)
                when (number(DownloadManager.COLUMN_STATUS).toInt()) {
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        val uri=manager.getUriForDownloadedFile(id) ?: throw UnavailableMapDownload("下载文件已移除，请重新下载。")
                        return DownloadedMapFile(uri,total ?: bytes.takeIf { it>0 })
                    }
                    DownloadManager.STATUS_FAILED -> throw UnavailableMapDownload(when (number(DownloadManager.COLUMN_REASON).toInt()) {
                        DownloadManager.ERROR_INSUFFICIENT_SPACE -> "下载空间不足，请释放手机空间后重试。"
                        else -> "下载未完成，请重试或切换下载源。"
                    })
                    DownloadManager.STATUS_PAUSED -> progress(bytes, total, "等待网络或系统重试")
                    else -> progress(bytes, total, "正在下载")
                }
            } ?: throw IOException("系统下载服务暂不可用。")
            delay(650)
        }
    }

    fun clear() {
        val id = prefs.getLong("id", -1)
        if (id >= 0) runCatching { manager.remove(id) }
        prefs.edit().clear().commit()
    }
}
