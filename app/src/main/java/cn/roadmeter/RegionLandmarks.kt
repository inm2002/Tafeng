package cn.roadmeter

import android.os.SystemClock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.io.InputStream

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
    stageMapFile(root, MapPart.LANDMARKS, expected, input) { _, file ->
        if (!validate(file)) throw IOException("地名文件不完整或不匹配")
        currentCoroutineContext().ensureActive()
        publish(file)
    }
}
