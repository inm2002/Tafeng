package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class RouteTerminalStopTest {
    private fun point(east: Double, north: Double = 0.0) =
        RoutePoint(Math.toDegrees(north / 6371000.0), Math.toDegrees(east / 6371000.0))

    private val course = BikeCourse("公园环线", listOf(listOf(point(0.0), point(150.0))))
    private val entry = CourseEntry("r", course.name, course.distanceM)

    private fun fix(second: Int, x: Double, y: Double = 0.0, speed: Double = 0.0): Sample {
        val p = point(x,y)
        val time = second * 1000L
        return Sample(time + 120, second.toLong(), x, speed, null, null, null, null, null,
            p.lat, p.lon, 1, fixObservedMs = time, horizontalAccuracyM = 5.0)
    }
    private val approach = (0..24).map { fix(it+1, it * 6.0, speed = 21.6) }
    private fun stop(count: Int = 6, x: Double = 149.87, y: Double = 0.0) =
        List(count) { fix(26 + it, x, y) }
    private fun score(samples: List<Sample>, roadBook: Boolean = true,
                      events: List<RideEvent> = listOf(RideEvent(samples.last().timeMs + 400,false,"manual"))): List<SegmentResult> {
        val replay = RecordedSegmentReplay(listOf(SegmentMatcher(entry,course)),events,roadBook)
        samples.forEach(replay::sample)
        return replay.finish().single().filter { it.eligible }
    }

    @Test fun roundedPositionCanFinishOnlyAnEntireRoadBook() {
        val samples = approach + stop()
        val result = score(samples).single()
        assertEquals(26000L,result.end)
        assertEquals(result.end-result.start,result.ridingMs)
        assertTrue(score(samples,roadBook=false).isEmpty())
        assertTrue(score(approach.drop(10) + stop()).isEmpty())
        assertTrue(score(approach.dropLast(6) + stop()).isEmpty())
        assertEquals(1,score(approach + fix(26,151.0,speed=21.6),roadBook=false).size)
    }

    @Test fun tenMinuteWaitDoesNotAddTimeOrInventAnEarlierArrival() {
        assertEquals(score(approach + stop(5)),score(approach + stop(601)))
        assertEquals(26000L,score(approach + stop(601)).single().end)
        assertTrue(score(approach + stop(4)).isEmpty())
    }

    @Test fun insufficientOrStalePositionAndOdometerEvidenceFailClosed() {
        val good = stop()
        val x = good[2]
        for (bad in listOf(x.copy(horizontalAccuracyM = null),x.copy(horizontalAccuracyM = 12.0),
            x.copy(fixObservedMs = null),x.copy(fixObservedMs = 26000),x.copy(timeMs = 31000),
            x.copy(speedKmh = null),x.copy(speedKmh = 4.0),x.copy(distanceM = x.distanceM + 4),
            x.copy(lat = null),x.copy(segment = 2),x.copy(distanceM = Double.NaN))) {
            val tail = good.toMutableList().apply { set(2,bad) }
            assertTrue(score(approach + tail).isEmpty())
        }
        assertTrue(score(approach + good.take(2) + good.drop(4)).isEmpty())
        assertTrue(score(approach + good,events=listOf(RideEvent(40000,false,"finish"))).isEmpty())
    }

    @Test fun rejectsParallelStopsSidewaysApproachesAndDepartures() {
        assertTrue(score(approach + stop(x=147.0)).isEmpty())
        assertTrue(score(approach + stop(y=2.0)).isEmpty())
        assertTrue(score(approach.dropLast(1) + fix(25,144.0,6.0,21.6) + stop()).isEmpty())
        assertTrue(score(approach.dropLast(1) + fix(25,137.0,speed=21.6) + stop()).isEmpty())
        assertTrue(score(approach + stop() + fix(32,147.0,speed=8.0)).isEmpty())
        assertTrue(score(approach + stop() + fix(32,149.87,2.0)).isEmpty())
    }

    @Test fun interruptionsOrAnUnconfirmedRestartInvalidateTheFinalStop() {
        val samples = approach + stop()
        assertTrue(score(samples,events=listOf(RideEvent(31500,false,"interrupted"))).isEmpty())
        assertTrue(score(samples,events=listOf(RideEvent(31500,false,"manual"),RideEvent(32000,true))).isEmpty())
        assertTrue(score(samples,events=emptyList()).isEmpty())
        assertEquals(1,score(samples,events=listOf(RideEvent(31500,false,"finish"))).size)
    }

    @Test fun subMetreLastStepNeedsAForwardApproachAndARealStationaryFix() {
        val near = fix(26, 149.65, speed=16.8)
        val arrived = fix(27, 150.04, speed=16.8)
        fun stopped(start: Int) = List(8) { fix(start+it,150.04) }
        val empty = fix(28,150.04).copy(lat=null,lon=null,fixObservedMs=null,
            speedKmh=null,horizontalAccuracyM=null)
        val direct = approach + near + stopped(27)
        val delayed = approach + near + arrived + empty + stopped(29)
        assertEquals(27000L,score(direct).single().end)
        assertEquals(29000L,score(delayed).single().end)
        assertTrue(score(direct,roadBook=false).isEmpty())
        assertTrue(score(delayed,roadBook=false).isEmpty())
        for (bad in listOf(empty.copy(speedKmh=0.0),empty.copy(horizontalAccuracyM=25.0),
            empty.copy(distanceM=151.0),empty.copy(segment=2))) {
            assertTrue(score(approach + near + arrived + bad + stopped(29)).isEmpty())
        }
        assertTrue(score(approach + near + arrived + empty + stopped(30)).isEmpty())
        assertTrue(score(approach + near + arrived + empty + empty.copy(timeMs=28500) + stopped(29)).isEmpty())
        // Stay before the line. A subsequent real forward crossing still has its usual precedence.
        val reverse = approach + near + fix(27,148.8,speed=8.0)
        assertTrue(score(reverse + List(8) { fix(28+it,149.87) }).isEmpty())
        assertEquals(1,score(reverse + stopped(28),roadBook=false).size)
        assertTrue(score(approach + near.copy(lat=point(0.0,1.5).lat) + stopped(27)).isEmpty())
        assertTrue(score(approach + near + arrived + stopped(28) + fix(36,148.5,speed=7.0)).isEmpty())
    }
}
