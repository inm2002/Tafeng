package cn.roadmeter

import android.os.SystemClock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID

// The optional part must not leave an itinerary waiting indefinitely on a stalled connection.
internal class LandmarkProgress(private val clock: () -> Long) {
    private var last = clock()
    private var received = 0L

    fun observe(bytes: Long) {
        val now = clock()
        if (bytes > received) {
            last = now
            received = bytes
        } else if (now - last >= 60_000L) throw IOException("地名下载超时")
    }
}

/** Read an already issued transfer on process restart. Never issue a second download on resume. */
internal suspend fun MapPackDownloads.fetchLandmarks(
    region: MapRegion, mirror: Boolean, pack: OfflineMapPack, report: (Long, Long?, String) -> Unit
): DownloadedMapFile {
    report(0, region.poiBytes, "地图已就绪，正在补充地名")
    prepareLandmarks(region, mirror, pack.id)
    if (!hasTransfer) enqueue(region, mirror, pack.id)
    val progress = LandmarkProgress(SystemClock::elapsedRealtime)
    return awaitFile { n, total, _ ->
        progress.observe(n)
        report(n, total ?: region.poiBytes, "地图已就绪，正在补充地名")
    }
}

/** Stage separately from the live reader. A cancelled or invalid update keeps any prior file. */
internal suspend fun stageLandmarks(
    root: File, expected: Long?, input: () -> InputStream?, validate: (File) -> Boolean, publish: (File) -> Unit
) {
    val stage = File(root, ".import-" + UUID.randomUUID())
    if (!stage.mkdir()) throw IOException("无法准备地名文件")
    try {
        val file = File(stage, MapsforgePoi.FILE_NAME)
        val limit = root.usableSpace - mapSpaceReserve
        if (expected != null && expected !in 1..limit) throw IOException("地名文件所需空间不足")
        var copied = 0L
        val source = input() ?: throw IOException("无法打开地名文件")
        source.use { stream ->
            file.outputStream().use { out ->
                val buffer = ByteArray(128 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = stream.read(buffer)
                    if (n < 0) break
                    copied += n
                    if (copied > (expected ?: limit)) throw IOException("地名文件大小异常")
                    out.write(buffer, 0, n)
                }
                out.fd.sync()
            }
        }
        if (copied == 0L || (expected != null && copied != expected) || !validate(file))
            throw IOException("地名文件不完整或不匹配")
        currentCoroutineContext().ensureActive()
        publish(file)
    } finally {
        stage.deleteRecursively()
    }
}
