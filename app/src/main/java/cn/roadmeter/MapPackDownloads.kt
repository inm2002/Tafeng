package cn.roadmeter

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import kotlinx.coroutines.delay
import java.io.IOException
import java.util.UUID

internal data class MapRegion(val slug: String, val name: String, val approximateMb: String) {
    val path get() = (if (slug == "taiwan") "asia/" else "asia/china/") + slug + ".map"
}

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

/** DownloadManager can keep the user's one requested map across network and process interruptions. */
internal class MapPackDownloads(private val app: Context) {
    private val manager = app.getSystemService(DownloadManager::class.java)
    private val prefs = app.getSharedPreferences("offline-map-download", Context.MODE_PRIVATE)
    val pendingRegion get() = mapRegions.find { it.slug == prefs.getString("region", null) }

    fun enqueue(region: MapRegion, mirror: Boolean) {
        val host = if (mirror) "https://ftp-stud.hs-esslingen.de/pub/Mirrors/download.mapsforge.org"
            else "https://download.mapsforge.org"
        val url = "$host/maps/v5/${region.path}"
        val request = DownloadManager.Request(Uri.parse(url)).setTitle("踏风 · ${region.name}离线地图")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationInExternalFilesDir(app, "map-downloads", "${UUID.randomUUID()}.map")
            .setAllowedOverRoaming(false)
        val id = manager.enqueue(request)
        if (!prefs.edit().putString("region", region.slug).putLong("id", id).commit()) {
            manager.remove(id)
            throw IOException("无法保存下载任务，请检查手机空间。")
        }
    }

    suspend fun awaitFile(progress: (Long, Long?, String) -> Unit): Uri {
        val id = prefs.getLong("id", -1)
        while (true) {
            manager.query(DownloadManager.Query().setFilterById(id))?.use { c ->
                if (!c.moveToFirst()) throw IOException("下载任务已移除，可以重新选择地区。")
                fun number(column: String) = c.getLong(c.getColumnIndexOrThrow(column))
                val total = number(DownloadManager.COLUMN_TOTAL_SIZE_BYTES).takeIf { it > 0 }
                val bytes = number(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR).coerceAtLeast(0)
                when (number(DownloadManager.COLUMN_STATUS).toInt()) {
                    DownloadManager.STATUS_SUCCESSFUL -> return manager.getUriForDownloadedFile(id)
                        ?: throw IOException("下载文件已移除，请重试。")
                    DownloadManager.STATUS_FAILED -> throw IOException(when (number(DownloadManager.COLUMN_REASON).toInt()) {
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
