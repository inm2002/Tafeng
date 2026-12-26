package cn.roadmeter

import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class RideSuppliesTest {
    private fun point(x: Int, y: Int = 0) =
        RoutePoint(Math.toDegrees(y / 6_371_000.0), Math.toDegrees(x / 6_371_000.0))
    private val route = BikeCourse("骑行", listOf(listOf(point(0), point(12_000))))
    private fun window(course: BikeCourse = route, from: Double = 0.0) = SupplyCorridor(course, from) {}

    @Test fun firstOpenOffRouteCanUseTheNavigatorsLastMatch() {
        val offRoute = CourseProgress(CourseState.OFF_ROUTE, remainingM = 4_500.0)
        assertEquals(SupplyPosition(7_500.0, true), supplyPosition(12_000.0, offRoute, true) { null })
        assertNull(supplyPosition(12_000.0, offRoute.copy(remainingM = null), true) { null })
        assertNull(supplyPosition(12_000.0, CourseProgress(CourseState.JOINING), true) { null })
    }

    @Test fun aLostFixKeepsPassedStopsHiddenAndRecoveryUpdatesDistances() {
        var last: Double? = null
        fun at(progress: CourseProgress?, ready: Boolean = true): SupplyPosition? =
            supplyPosition(12_000.0, progress, ready) { last }?.also { last = it.meters }
        val onRoute = CourseProgress(CourseState.ON_ROUTE, remainingM = 4_000.0)
        assertEquals(SupplyPosition(8_000.0, false), at(onRoute))
        val held = SupplyPosition(8_000.0, true)
        assertEquals(held, at(onRoute.copy(matchPending = true)))
        assertEquals(held, at(onRoute, ready = false))
        assertEquals(held, at(CourseProgress()))
        assertEquals(held, at(null))
        assertEquals(SupplyPosition(8_600.0, false), at(onRoute.copy(remainingM = 3_400.0)))
        assertEquals(SupplyPosition(12_000.0, false), at(CourseProgress(CourseState.ARRIVED)))
        last = null // A new ride or direction starts without the previous route's saved position.
        assertNull(at(CourseProgress()))
    }

    @Test fun storesAndWaterUseRealMapsforgeTagsEvenWithoutNames() {
        val search = window()
        search.accept(point(600), "shop=bicycle")
        search.accept(point(500), "name:en=Hymall\rshop=supermarket")
        search.accept(point(400), "name=Kedi\rname:zh=可的\rshop=convenience")
        search.accept(point(300), "amenity=drinking_water")
        val stops = search.stops()
        assertEquals(listOf("饮水点", "便利店", "超市", "自行车店"), stops.map { it.kind })
        assertEquals(listOf("饮水点", "可的", "Hymall", "自行车店"), stops.map { it.name })
    }

    @Test fun noPrivateWaterOrIncidentalTags() {
        val search = window()
        for (tags in listOf("access=private\ramenity=drinking_water", "shop=bicycle\naccess=no",
            "amenity=drinking_water\rdrinking_water=no", "man_made=water_tap",
            "amenity=toilets\rdrinking_water=yes", "shop=bicycle_repair", "name=shop=supermarket")) {
            search.accept(point(300), tags)
        }
        assertTrue(search.stops().isEmpty())
        search.accept(point(300), "man_made=water_tap\ndrinking_water=yes")
        assertEquals("饮水点", search.stops().single().kind)
    }

    @Test fun stopsAreLimitedToTenKmAnd250mLateralOffset() {
        val search = window(from = 500.0)
        search.accept(point(10_499, 249), "shop=supermarket")
        search.accept(point(10_501), "shop=bicycle")
        search.accept(point(800, 251), "amenity=drinking_water")
        search.accept(point(400), "shop=convenience")
        val stop = search.stops().single()
        assertEquals(9_999.0, stop.aheadM, .05)
        assertEquals(249.0, stop.offsetM, .05)
        assertTrue(search.windows.any { it.contains(stop.point.lat, stop.point.lon) })
    }

    @Test fun denseTailCannotResurrectAPassedStoreButAnActualReturnCan() {
        val line = (0..1000 step 10).map { point(it) }
        val passed = point(400, 12)
        val oneWay = window(BikeCourse("单程", listOf(line)), 500.0)
        oneWay.accept(passed, "shop=convenience")
        assertTrue(oneWay.stops().isEmpty())
        val returning = window(BikeCourse("往返", listOf(line + line.asReversed())), 500.0)
        returning.accept(passed, "shop=convenience")
        assertEquals(1100.0, returning.stops().single().aheadM, .05)
    }

    @Test fun trackBreakIsNeverAStreetAndRepeatedPacksDoNotDuplicateAStore() {
        val course = BikeCourse("断点", listOf(listOf(point(0), point(500)), listOf(point(1500), point(2500))))
        val search = window(course)
        search.accept(point(1000), "shop=convenience")
        search.accept(point(1510, 50), "shop=supermarket\rname=邻里")
        search.accept(point(1511, 52), "shop=supermarket\rname=邻里")
        search.accept(point(1610), "shop=supermarket\rname=邻里")
        val stops = search.stops()
        assertEquals(2, stops.size)
        assertEquals(510.0, stops[0].aheadM, .05)
        assertEquals(610.0, stops[1].aheadM, .05)
    }

    @Test fun cancellationAndBudgetsStopWorkEvenOnUnrelatedRows() {
        assertThrows(CancellationException::class.java) {
            SupplyCorridor(route, 0.0) { throw CancellationException() }
        }
        val search = window()
        assertThrows(IllegalArgumentException::class.java) {
            repeat(16_385) { search.accept(point(500), "amenity=restaurant") }
        }
    }
}
