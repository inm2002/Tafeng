package cn.roadmeter

import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class RouteReplayRegressionTest {
    // Synthetic metres relative to the first junction. One fix per second at 18 km/h.
    private fun point(east: Int, north: Int) = RoutePoint(
        Math.toDegrees(north / 6_371_000.0), Math.toDegrees(east / 6_371_000.0)
    )

    private inner class Replay(secondTurn: String, finishNorth: Int) {
        private val navigator: CourseNavigator
        private val speech = CourseAnnouncements()
        private val prompts = TurnPromptTracker()
        private var active: TurnPrompt? = null
        private var second = 0L
        val words = mutableListOf<String>()
        val imminent = mutableListOf<CourseTurn>()
        var destination: RideDestination? = null
            private set

        init {
            val first = point(0, 0)
            val secondJunction = point(65, 0)
            val course = BikeCourse("连续路口",
                listOf(listOf(point(0, -180), first, secondJunction, point(65, finishNorth))),
                listOf(CourseCue(first, "右转进入河岸路"), CourseCue(secondJunction, secondTurn)))
            val gpx = ByteArrayOutputStream().also { CourseGpx.write(course, it) }
            navigator = CourseNavigator(CourseGpx.read(gpx.toByteArray().inputStream(), "junctions.gpx"))
        }

        fun fix(east: Int, north: Int): RideDirection {
            val p = point(east, north)
            val now = (second + 1) * 1000L
            val live = Live(state = "recording", gps = gnssFixSignal(3f),
                speedKmh = 18.0, rideAvgSpeedKmh = 18.0, movingSec = second, distanceM = second * 5.0)
            second++
            val progress = navigator.update(p.lat, p.lon, 3.0, now)
            val prompt = prompts.next(progress, live.speedKmh, now)
            if (prompt?.stage == TurnStage.IMMINENT) imminent.add(prompt.turn)
            active = prompt ?: active?.takeIf { it.isCurrent(progress, now) }
            speech.next("junctions", progress, live.speedKmh, true, true)?.let(words::add)
            destination = rideDestination(live, progress)
            return rideDirection(live, progress,
                turn = active?.let { TurnHint(it, requireNotNull(progress.nextCueM).toInt()) },
                deviation = progress.deviationNotice(true, active != null, now))
        }
    }

    @Test fun consecutiveTurnsSwitchRoadAndDirectionThenAnnounceArrivalOnceWhileRidingThrough() {
        val ride = Replay("左转", 150)
        for (y in -180..-125 step 5) ride.fix(0, y)
        val preview = ride.fix(0, -120)
        assertEquals("沿路线前行", preview.action)
        assertEquals("120 米后右转 · 河岸路", preview.detail)
        for (y in -115..-15 step 5) ride.fix(0, y)
        val right = ride.fix(0, -10)
        assertEquals("现在", right.distance)
        assertEquals("进入河岸路", right.detail)
        ride.fix(0, -5)
        ride.fix(0, 0)
        val left = ride.fix(5, 0)
        assertEquals("左转", left.action)
        assertEquals("60 米后", left.distance)
        assertNull(left.detail)
        for (x in 10..65 step 5) ride.fix(x, 0)
        for (y in 5..170 step 5) ride.fix(65, y)
        assertEquals("已到达终点", ride.fix(65, 175).action)
        assertNull(ride.destination)
        assertEquals(listOf(CourseTurn.RIGHT, CourseTurn.LEFT), ride.imminent)
        assertEquals(listOf("已进入路线。", "右转进入河岸路。", "左转。", "已到达终点。"),
            ride.words.filterNot { it.startsWith("前方") })
    }

    @Test fun missedRightTurnRequiresOppositeTurnOnReturnAndKeepsTheNextRight() {
        val ride = Replay("右转", -120)
        for (y in -180..0 step 5) ride.fix(0, y)
        assertNotNull(ride.destination?.etaMinutes)
        for (y in 5..65 step 5) ride.fix(0, y)
        assertEquals("已偏离路线", ride.fix(0, 70).action)
        assertNull(ride.destination)
        for (y in 65 downTo 15 step 5) ride.fix(0, y)
        val rejoin = ride.fix(0, 10)
        assertEquals("左转", rejoin.action)
        assertEquals("现在", rejoin.distance)
        assertEquals("接回原路线", rejoin.detail)
        assertNull(ride.destination)
        ride.fix(0, 5)
        ride.fix(0, 0)
        for (x in 5..15 step 5) ride.fix(x, 0)
        assertEquals("右转", ride.fix(20, 0).action)
        assertEquals(165.0, requireNotNull(ride.destination).remainingM, 0.1)
        assertNotNull(ride.destination?.etaMinutes)
        for (x in 25..65 step 5) ride.fix(x, 0)
        assertEquals(listOf(CourseTurn.RIGHT, CourseTurn.LEFT, CourseTurn.RIGHT), ride.imminent)
        assertEquals(listOf("已进入路线。", "右转进入河岸路。", "已偏离路线。", "左转。", "已回到原路线。", "右转。"),
            ride.words.filterNot { it.startsWith("前方") })
    }
}
