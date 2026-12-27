package cn.roadmeter

import java.io.File

internal const val importReserveBytes = 16L * 1024 * 1024

// Keep actual free space for ride checkpoints. StorageManager's allocatable bytes also
// count reclaimable caches. These optional imports should never ask Android to evict them.
@Suppress("UsableSpace")
internal fun File.freeImportBytes(): Long = usableSpace

/** One writer, one staging directory. Never trust an optional file picker length alone. */
internal class ImportSpace(
    private val freeBytes: () -> Long,
    private val insufficient: () -> Nothing
) {
    private var remaining = budget()
    private var written = 0L

    private fun budget() = freeBytes().coerceAtLeast(0L) - importReserveBytes

    fun checkSize(bytes: Long) {
        if (bytes < 0 || bytes > remaining) insufficient()
    }

    /** Account for each buffer before writing and resample if another task consumed space. */
    fun beforeWrite(bytes: Int) {
        if (written >= 4L * 1024 * 1024) {
            remaining = budget()
            written = 0
        }
        checkSize(bytes.toLong())
        remaining -= bytes
        written += bytes
    }
}
