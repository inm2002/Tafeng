package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class RecordedRouteTest {
    private val ride = Ride(7, 1_700_000_000_000, 1_700_000_060_000, 60, 55,
        220.0, 0.0, null, null, null, null, null, "saved", title = "沿河骑行")
    private val source = requireNotNull(RecordedRoute.from(ride))
    private val first = listOf(RoutePoint(0.0, 0.0), RoutePoint(0.0, .001))
    private val second = listOf(RoutePoint(0.0, .01), RoutePoint(0.0, .011))
    private val route = BikeCourse("沿河骑行", listOf(first, second))

    @Test fun savedReferenceIsStrictAndExcludesSimulatedAndUnfinishedRides() {
        assertEquals(source, RecordedRoute.parse(source.key))
        assertNull(RecordedRoute.from(ride.copy(isSimulated = true)))
        for (state in listOf("recording", "paused", "autoPaused", "recovery"))
            assertNull(RecordedRoute.from(ride.copy(status = state)))
        for (key in listOf(UUID.randomUUID().toString(), "", "history", "history/1/0",
            "history/007/2", "history/-1/2", "history/4/5/", "history/1/9223372036854775808"))
            assertNull(RecordedRoute.parse(key))
    }

    @Test fun recoveryKeepsUnconnectedLegsAndDoesNotCopyOrMutateTheLoadedCourse() {
        val selected = source.resolve({ ride }) { route }!!
        val restored = RecordedRoute.parse(source.key)!!.resolve({ ride }) { route }!!
        assertSame(route, selected.course)
        assertNotSame(selected.navigator, restored.navigator)
        assertEquals(selected.entry, restored.entry)
        assertEquals(source, restored.recorded)
        assertEquals(selected.entry.id, UUID.fromString(selected.entry.id).toString())
        assertEquals(222.4, restored.entry.distanceM, .5)
    }

    @Test fun staleOrDeletedSourcesNeverSupplyNavigation() {
        for (changed in listOf(null, ride.copy(id = 8), ride.copy(startMs = ride.startMs + 1),
            ride.copy(isSimulated = true), ride.copy(status = "paused"))) {
            assertNull(source.resolve({ changed }) { error("Stale record was read") })
            var current: Ride? = ride
            assertNull(source.resolve({ current }) { current = changed; route })
        }
    }

    @Test fun emptyStationaryAndDisconnectedFixesCannotProduceAPhantomRoute() {
        for (lines in listOf(emptyList(), listOf(listOf(first.first()), listOf(second.first())),
            listOf(listOf(first.first(), first.first()))))
            assertNull(source.resolve({ ride }) { route.copy(segments = lines) })
        val isolated = listOf(RoutePoint(.5, .5))
        val selected = source.resolve({ ride }) {
            route.copy(segments = listOf(isolated, first, isolated, second, isolated))
        }!!
        assertEquals(route.segments, selected.course.segments)
    }

    @Test fun temporaryRouteKeepsTheHistoryTitleAndDistinguishesUnnamedOutings() {
        val unnamed = ride.copy(title = null)
        val selected = RecordedRoute.from(unnamed)!!.resolve({ unnamed }) { route }!!
        assertTrue(selected.entry.name.startsWith(rideDisplayTitle(unnamed)))
        assertNotEquals(unnamed.recordedRouteTitle(), unnamed.copy(startMs = unnamed.startMs + 60000).recordedRouteTitle())
        assertEquals("沿河骑行", ride.recordedRouteTitle())
    }

    @Test fun renameKeepsTheNavigationReferenceAndUsesTheLatestTitle() {
        var current = ride
        val selected = source.resolve({ current }) { current = ride.copy(title = "新名称"); route }!!
        assertEquals("新名称", selected.entry.name)
        assertEquals("新名称", selected.course.name)
        assertEquals(source, selected.recorded)
        assertEquals("沿河骑行", route.name)
    }

    @Test fun categoryEditKeepsDistanceAndProfileCaches() {
        val selected = source.resolve({ ride }) { route }!!
        val updated = selected.withDetails(selected.entry.copy(category = "周末"))
        assertEquals("周末", updated.entry.category)
        assertSame(selected.course, updated.course)
        assertSame(selected.navigator, updated.navigator)
    }

    @Test fun previousSelectionMustBeConfirmedAndCannotChangeDuringPreparation() {
        val same = source.resolve({ ride }) { route }!!
        val library = ChosenCourse(same.entry, same.course, same.navigator)
        assertTrue(RepeatRequest.forRoute(source, null).canApply(null))
        assertTrue(RepeatRequest.forRoute(source, same).canApply(same))
        val request = RepeatRequest.forRoute(source, library)
        assertFalse(request.canApply(library))
        val confirmed = request.copy(confirmed = true)
        assertTrue(confirmed.canApply(library))
        assertFalse(confirmed.canApply(null))
        assertFalse(confirmed.canApply(same))
        assertFalse(confirmed.canApply(library.withDetails(library.entry.copy(name = "另一条路线"))))
    }
}
