package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class FitExportTargetTest {
    private val ride = Ride(7, 1_700_000_000_000L, 1_700_000_060_000L, 60, 60, 130.0,
        2.0, null, null, null, null, 24.0, "saved")
    private val target = FitExportTarget(ride.id, ride.startMs)

    @Test fun pickerReturnRejectsDeletedReplacedOrUnfinishedRidesBeforeLoadingSamples() {
        for (current in listOf(null,ride.copy(id=8),ride.copy(startMs=ride.startMs+1),
            ride.copy(status="paused"),ride.copy(status="recording"),ride.copy(status="recovery"))) {
            assertNull(target.encodeIfCurrent({ current }) { error("must not load samples") })
        }
    }

    @Test fun deletionOrIdReuseWhileReadingSamplesDoesNotEmitBytes() {
        for (changed in listOf(null,ride.copy(startMs=ride.startMs+1),ride.copy(status="recording"))) {
            var current: Ride? = ride
            val result = target.encodeIfCurrent({ current }) {
                current = changed
                byteArrayOf(1,2,3)
            }
            assertNull(result)
        }
    }

    @Test fun restoredSelectionAllowsSameRideAfterRenameAndExportsExactlyOnce() {
        val restored = FitExportTarget(target.id, target.startMs)
        var encodes = 0
        val data = restored.encodeIfCurrent({ id ->
            assertEquals(ride.id, id)
            ride.copy(title = "新名称")
        }) { current ->
            assertEquals("新名称", current.title)
            encodes++
            byteArrayOf(4,5,6)
        }
        assertEquals(1, encodes)
        assertArrayEquals(byteArrayOf(4,5,6), data)
    }
}
