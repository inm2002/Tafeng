package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class JournalSnapshotTest {
    private val ride = Ride(1, 1000, 61_000, 60, 60, 85.0, 0.0, null, null, null, null, null, "saved")

    @Test fun emptyOrDemoOnlyNeedsASuccessfulRead() {
        for (rows in listOf(emptyList(), listOf(ride.copy(isSimulated = true)))) {
            assertFalse(JournalSnapshot(rows).available)
            assertFalse(JournalSnapshot(rows, JournalRead.Failed).available)
            assertTrue(JournalSnapshot(rows, JournalRead.Ready).available)
        }
    }

    @Test fun previousActivitiesRemainVisibleDuringRetryAndFailure() {
        val ready = JournalSnapshot(listOf(ride), JournalRead.Ready)
        assertTrue(ready.copy(read = JournalRead.Loading).available)
        assertTrue(ready.copy(read = JournalRead.Failed).available)
    }

    @Test fun failedRefreshCannotBringBackTheLastDeletedRide() {
        val snapshot = JournalSnapshot(listOf(ride), JournalRead.Ready).without(ride)
        assertEquals(JournalRead.Loading, snapshot.read)
        assertTrue(snapshot.rides.isEmpty())
        assertFalse(snapshot.copy(read = JournalRead.Failed).available)
    }

    @Test fun removingOldSummaryPreservesReusedIdsAndOtherActivities() {
        val replacement = ride.copy(startMs = 2000)
        val other = ride.copy(id = 2)
        val rows = listOf(replacement, other)
        assertEquals(rows, JournalSnapshot(rows).without(ride).rides)
        assertEquals(listOf(other), JournalSnapshot(listOf(ride, other)).without(ride.copy(title = "改名")).rides)
    }
}
