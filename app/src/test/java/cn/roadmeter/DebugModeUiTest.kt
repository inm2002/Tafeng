package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class DebugModeUiTest {
    @Test fun activitySelectionUsesOnlyTheAssociatedSessionsAndRespectsTheCoordinatesChoice() {
        val notesOnly=debugExportOptions(longArrayOf(),false,"重连",true)
        assertTrue(notesOnly.includePreviousSessions)
        assertFalse(notesOnly.includeLocation)
        assertEquals("重连",notesOnly.note)
        val activities=debugExportOptions(longArrayOf(8,9,8),true,"",true)
        assertEquals(listOf(8L,9L),activities.rideIds)
        assertTrue(activities.includeLocation)
        assertFalse(activities.includePreviousSessions)
    }
}
