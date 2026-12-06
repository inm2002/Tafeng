package cn.roadmeter

import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test

class DashboardLayoutTest {
    @Test fun previewAndLiveUseTheStoredPageOrderAndOnlyOverviewChangesSize() {
        assertEquals(listOf("总览", "训练", "爬坡", "地图"), dashboardPageNames)
        assertEquals(listOf(4, 6, 6, 6), DashboardPage.entries.map { it.readoutCount(4) })
        assertEquals(listOf(6, 6, 6, 6), DashboardPage.entries.map { it.readoutCount(6) })
        assertEquals(3, DashboardPage.Map.ordinal)
    }

    @Test fun tallSixCellGridUsesWiderCellsWhenAThirdRowFits() {
        assertEquals(2, rideReadoutColumns(6,false,370.dp,410.dp,1f))
        assertEquals(3, rideReadoutColumns(6,false,370.dp,230.dp,1f))
        assertEquals(2, rideReadoutColumns(4,false,370.dp,410.dp,1f))
        assertEquals(2, rideReadoutColumns(6,true,370.dp,230.dp,1f))
        assertEquals(2, rideReadoutColumns(6,false,370.dp,400.dp,1.3f))
    }

    @Test fun newOverviewUsesLargeCellsAndLegacyPreferencesRetainAllSix() {
        assertEquals(4, dashboardOverviewCount(0, false))
        assertEquals(6, dashboardOverviewCount(0, true))
        assertEquals(4, dashboardOverviewCount(4, true))
        assertEquals(6, dashboardOverviewCount(6, false))
    }

    @Test fun existingPreferencesKeepOrderAndFillInvalidSlots() {
        assertEquals(defaultDashboardFields, normalizedDashboardFields(null))
        assertEquals(listOf("powerMax", "distance", "hr", "cadence", "grade", "ascent"),
            normalizedDashboardFields("powerMax, invalid, distance, distance, hr"))
    }

    @Test fun choosingExistingFieldSwapsExactlyThoseTwoCells() {
        val old = defaultDashboardFields
        val updated = replaceDashboardField(old, 0, "ascent")
        assertEquals(listOf("ascent", "cadence", "grade", "distance", "hr", "altitude"), updated)
        assertEquals(defaultDashboardFields, old)
        assertEquals(6, updated.distinct().size)
    }

    @Test fun replacingWithNewFieldPreservesOtherFiveCellsAndAllChoicesRoundTrip() {
        for (id in dashboardMetricNames.keys) {
            val next = replaceDashboardField(defaultDashboardFields, 3, id)
            assertEquals(id, next[3])
            assertEquals(next, normalizedDashboardFields(next.joinToString(",")))
            assertEquals(6, next.distinct().size)
        }
        assertEquals(defaultDashboardFields, replaceDashboardField(defaultDashboardFields, -1, "hr"))
        assertEquals(defaultDashboardFields, replaceDashboardField(defaultDashboardFields, 0, "removed-field"))
    }
}
