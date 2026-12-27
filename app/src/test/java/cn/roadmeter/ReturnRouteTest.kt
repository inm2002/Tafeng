package cn.roadmeter

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReturnRouteTest {
    @get:Rule val files = TemporaryFolder()
    private val ride = Ride(7, 1_700_000_000_000, null, 60, 55, 220.0, 0.0,
        null, null, null, null, null, "recording")
    private val noRoads: PauseRoadLookup = { _, _, _ -> PauseRoadMatch.Unavailable }
    private val a = RoutePoint(0.0, 0.0)
    private val b = RoutePoint(0.0, .001)
    private val c = RoutePoint(.001, .001)
    private val track = BikeCourse("山路", listOf(listOf(a, b, c)))

    private fun fix(second: Long, point: RoutePoint, segment: Int = 1) =
        Sample(ride.startMs + second * 1_000, second, 0.0, null, null, null, null, null, null, point.lat, point.lon, segment)

    @Test fun reverseRebuildsTurnsAndKeepsLandmarksInVisitOrder() {
        val outbound = track.copy(cues = listOf(CourseCue(a, "起点"), CourseCue(a, "驿站"),
            CourseCue(b, "左转进入南路"), CourseCue(b, "过路口后靠左"), CourseCue(b, "桥头"),
            CourseCue(c, "Finish")))
        val inbound = outbound.reversedRoute("返程")
        assertEquals(listOf(c, b, a), inbound.segments.single())
        assertEquals(listOf("桥头", "驿站"), inbound.cues.map { it.name })
        assertEquals(CourseTurn.RIGHT_BEND, CourseNavigator(inbound).update(.0008, .001, 4.0, 1000).maneuver?.turn)
        assertEquals(listOf(a, b, c), outbound.segments.single())
    }

    @Test fun reverseDropsFreeFormDirectionsEvenWhenTheyContainPlaceNames() {
        val places = listOf("River Bank", "Hilltop Café", "山顶咖啡店", "补水点")
        val instructions = listOf("Keep left", "Slight right", "Left at the bank", "Finish here",
            "Finish!", "终点线。", "Right onto Left Bank", "到终点咖啡店后右转", "过路口后靠左")
        val cues = (places + instructions).map { CourseCue(b, it) }
        val reversed = track.copy(cues = cues).reversedRoute("返程")
        assertEquals(places.reversed(), reversed.cues.map { it.name })
    }

    @Test fun reverseDropsExplicitExitsWithoutGuessingAtLandmarks() {
        val exits = listOf("1st Exit", "2nd exit", "23rd EXIT.", "第2个出口", "第 3 个出口！", "Take the 4th exit")
        val places = listOf("2nd exit café", "第2个出口咖啡店", "Exit 2", "12nd exit")
        val cues = (exits + places).map { CourseCue(b, it) }
        val reversed = track.copy(cues = cues).reversedRoute("返程")
        assertEquals(places.reversed(), reversed.cues.map { it.name })
    }

    @Test fun reverseMapsOnlyVerifiedPauseBoundariesAndNeverDrawsMissingRoads() {
        val legs = listOf(listOf(a, b), listOf(b, c), listOf(RoutePoint(2.0, 2.0), RoutePoint(2.0, 2.001)))
        val outbound = BikeCourse("断点", legs, pauseJoins = mapOf(1 to 20_000L, 2 to 15_000L))
        val reverse = outbound.reversedRoute("返程")
        assertEquals(legs.reversed().map { it.reversed() }, reverse.segments)
        assertEquals(mapOf(2 to 20_000L), reverse.pauseJoins)
        assertEquals(outbound.distanceM, reverse.distanceM, .001)
    }

    @Test fun recoveryUsesOriginalOutboundCutoffEvenAfterPauseAndReturnSamples() {
        val rows = listOf(fix(1, a), fix(3, b), fix(5, c))
        val source = requireNotNull(ReturnRoute.capture(ride, rows))
        val first = source.resolve(ride, rows, emptyList(), noRoads)!!
        val all = rows + listOf(fix(14, b, 2), fix(15, a, 2))
        val events = listOf(RideEvent(ride.startMs + 6000, false, "manual"), RideEvent(ride.startMs + 13000, true))
        val restored = ReturnRoute.parse(source.key)!!.resolve(ride.copy(status = "recovery"), all, events, noRoads)!!
        assertEquals(first.entry, restored.entry)
        assertEquals(first.course, restored.course)
        assertEquals(source, restored.returning)
        assertEquals(listOf(c, b, a), restored.course.segments.single())
        assertEquals(source, restored.withDetails(restored.entry).returning)
    }

    @Test fun aClosedLoopStartsWithTheWholeDistanceAndDoesNotImmediatelyArrive() {
        val loop = BikeCourse("环线", listOf(listOf(a, b, c, RoutePoint(.001, 0.0), a))).reversedRoute("返程")
        val nav = CourseNavigator(loop)
        val first = nav.update(a.lat, a.lon, 4.0, 1000)
        assertEquals(CourseState.ON_ROUTE, first.state)
        assertEquals(loop.distanceM, first.remainingM!!, .5)
        nav.resume()
        val resumed = nav.update(.0001, 0.0, 4.0, 65000)
        assertEquals(CourseState.ON_ROUTE, resumed.state)
        assertTrue(resumed.remainingM!! > 420)
    }

    @Test fun recoveryAtACrossingWaitsForMotionBeforeSelectingTheCorrectLeg() {
        val outbound = listOf(RoutePoint(.001, -.001), RoutePoint(-.001, .001),
            RoutePoint(.001, .001), RoutePoint(-.001, -.001))
        val nav = CourseNavigator(BikeCourse("交叉线", listOf(outbound)).reversedRoute("返程"))
        assertEquals(CourseState.JOINING, nav.update(0.0, 0.0, 4.0, 1000).state)
        val resolved = nav.update(.00012, .00012, 4.0, 4000)
        assertEquals(CourseState.ON_ROUTE, resolved.state)
        assertTrue(resolved.remainingM!! > 500)
    }

    @Test fun originalSitePauseResumesContinuouslyUnlessTheMapRejectsIt() {
        val rows = listOf(fix(1, a), fix(3, b), fix(15, b, 2), fix(17, c, 2))
        val events = listOf(RideEvent(ride.startMs + 4000, false, "manual"), RideEvent(ride.startMs + 14000, true))
        val source = ReturnRoute.capture(ride, rows)!!
        val joined = source.resolve(ride, rows, events, noRoads)!!
        assertEquals(listOf(c, b, a), joined.course.segments.single())
        val blocked = source.resolve(ride, rows, events) { _, _, _ -> PauseRoadMatch.Conflict }!!
        assertEquals(listOf(listOf(c, b), listOf(b, a)), blocked.course.segments)
        assertEquals(2, source.resolve(ride, rows, emptyList(), noRoads)!!.course.segments.size)
    }

    @Test fun invalidOrReusedRideCannotHijackNavigation() {
        val rows = listOf(fix(1, a), fix(3, b))
        val source = ReturnRoute.capture(ride, rows)!!
        assertTrue(source.belongsTo(ride.id, ride.startMs))
        assertFalse(source.belongsTo(null, null))
        assertFalse(source.belongsTo(ride.id, ride.startMs + 1000L))
        for (bad in listOf("", "return/2/3", "return/1/4/2/3", "return/01/2/3/4", "history/7/123",
            "return/1/2/-3/4", source.key + "/")) assertNull(ReturnRoute.parse(bad))
        for (invalid in listOf(ride.copy(id = 8), ride.copy(startMs = ride.startMs + 1),
            ride.copy(status = "saved"), ride.copy(isSimulated = true)))
            assertNull(source.resolve(invalid, rows, emptyList(), noRoads))
        assertNull(source.resolve(ride, rows.drop(1), emptyList(), noRoads))
        assertNull(source.resolve(ride, listOf(fix(1,a), fix(4,b)), emptyList(), noRoads))
    }

    @Test fun stationaryOrDisconnectedFixesCannotCreateFalseReturnAndGapsStayOpen() {
        fun prepare(rows: List<Sample>) = ReturnRoute.capture(ride, rows)?.resolve(ride, rows, emptyList(), noRoads)
        assertNull(prepare(emptyList()))
        assertNull(prepare(listOf(fix(1, a), fix(2, a))))
        assertNull(prepare(listOf(fix(1, a), fix(2, RoutePoint(0.0, .00002)))))
        assertNull(prepare(listOf(fix(1, a), fix(30, b))))
        val d = RoutePoint(.001, .002)
        val track = prepare(listOf(fix(1, a), fix(3, b), fix(30, c), fix(32, d)))!!.course
        assertEquals(listOf(listOf(d, c), listOf(b, a)), track.segments)
        assertEquals(222.4, track.distanceM, .5)
    }

    @Test fun reverseCopyIsAtomicCategorisedAndNeverOverwritesExistingCourses() {
        val library = CourseLibrary(files.root)
        val original = library.save(track)
        val copy = library.saveReversed(original, track, " 返程 ", " 通勤 ")
        assertNotEquals(original.id, copy.id)
        assertEquals("通勤", CourseLibrary(files.root).get(copy.id)?.category)
        assertEquals(track.reversedRoute("返程"), library.load(copy.id))
        assertThrows(IllegalArgumentException::class.java) { library.saveReversed(original, track, "山路", "") }
        assertThrows(IllegalArgumentException::class.java) { library.saveReversed(original, track, "返程", "另一个分类") }
        assertThrows(IllegalArgumentException::class.java) { library.saveReversed(original, track, "坏\n名字", "") }
        assertEquals(setOf(original, copy), library.list().toSet())
        assertEquals(track, library.load(original.id))
    }
}
