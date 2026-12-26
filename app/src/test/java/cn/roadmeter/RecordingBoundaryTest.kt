package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class RecordingBoundaryTest {
    private val start=1_700_000_000_000L
    private val origin=50_000L
    private fun checkpoint(ms:Long, state:String="paused") =
        Checkpoint(7,start,start+ms,ms,ms,80.0,2.0,1,1,start,0,0,0.0,state)

    private fun point(m:Int) = RoutePoint(0.0,Math.toDegrees(m/6371000.0))
    private fun row(ms:Long,x:Int,watts:Int=200) =
        Sample(start+ms,ms/1000,(x+12).toDouble(),28.8,null,null,watts,80,120,
            point(x).lat,point(x).lon,1,fixObservedMs=start+ms-550,horizontalAccuracyM=3.0)

    @Test fun pendingOrInvalidPositionsNeverConsumeTheNextObservation() {
        val gate=ObservationGate()
        fun fix(ms:Long, lat:Double?=0.0, accuracy:Double?=3.0) =
            gate.boundaryFix(checkpoint(10_500),10,origin+10_500,origin+5000,origin+ms,
                lat,point(68).lon,accuracy,28.8)
        assertNull(fix(4999))
        assertNull(fix(10_501))
        assertNull(fix(10_500,null))
        assertNull(fix(10_500,Double.NaN))
        assertNull(fix(10_500,accuracy=null))
        assertNull(fix(10_500,accuracy=31.0))
        assertTrue(gate.accept(origin+9500,origin))
        assertNull(fix(9500))
        val tail=checkNotNull(fix(10_500))
        assertEquals(start+10_500,tail.fixObservedMs)
        assertEquals(80.0,tail.distanceM,0.0)
        assertNull(tail.power)
        assertNull(tail.cadence)
        assertNull(tail.hr)
        assertNull(tail.cyclingEstimateW)
        assertNull(fix(10_500))
        assertFalse(gate.accept(origin+10_500,origin))
    }

    @Test fun closingFixRetainsTheFinishCrossingEvenWhenTheStopHasTheSameMillisecond() {
        val course=BikeCourse("终点",listOf(listOf(point(0),point(64))))
        val entry=CourseEntry("finish",course.name,course.distanceM)
        val ticks=(-12..60 step 8).mapIndexed { i,x -> row(1050L+i*1000L,x) }
        for ((reason,state) in listOf("manual" to "paused","auto" to "autoPaused",
                "finish" to "saved","interrupted" to "recovery")) {
            for (delay in listOf(0L,2L)) {
                val stop=checkpoint(10_500+delay,state)
                val events=listOf(RideEvent(start,true),RideEvent(stop.last,false,reason))
                val tail=checkNotNull(ObservationGate().boundaryFix(stop,10,origin+stop.elapsedMs,origin,
                    origin+10_500,0.0,point(68).lon,3.0,28.8))
                assertEquals(start+10_500,tail.fixObservedMs)
                fun passes(rows:List<Sample>,route:Boolean):List<SegmentResult> {
                    val replay=RecordedSegmentReplay(listOf(SegmentMatcher(entry,course)),events,route)
                    rows.forEach(replay::sample)
                    return replay.finish().single().filter { it.eligible }
                }
                for (route in listOf(false,true)) {
                    assertTrue(passes(ticks,route).isEmpty())
                    val pass=passes(ticks+tail,route).single()
                    assertEquals(start+10_000,pass.end)
                    assertEquals(8_000L,pass.ridingMs)
                    assertTrue(passes(ticks+tail.copy(fixObservedMs=stop.last+1),route).isEmpty())
                }
            }
        }
    }

    @Test fun subsecondTailKeepsRealPowerTimeWorkAndSensorCoverage() {
        val clock=RecordingClock()
        assertEquals(0L,clock.boundarySlot(210))
        assertEquals(1L,clock.take(999))
        assertEquals(1L,clock.boundarySlot(999))
        assertEquals(2L,clock.take(2050))
        val ticks=listOf(row(1050,52,100),row(2050,60,200))
        val tail=checkNotNull(ObservationGate().boundaryFix(checkpoint(2994),clock.boundarySlot(2994),
            origin+2994,origin,origin+2993,0.0,point(68).lon,3.0,31.2,hasTerrain=true))
        val positions=recordedSlots((ticks+tail).asSequence()).toList()
        assertEquals(ticks.map { it.timeMs },positions.map { it.timeMs })
        assertEquals(ticks.map { it.power },positions.map { it.power })
        assertEquals(measuredPowerIntegral(ticks),measuredPowerIntegral(positions))
        assertEquals(2,recordedSecondCount(positions,0,3))
        assertEquals(120,positions.last().hr)
        assertEquals(80,positions.last().cadence)
        assertEquals(31.2,positions.last().speedKmh!!,0.0)
        assertEquals(point(68).lon,positions.last().lon!!,0.0)
        assertEquals(start+2993,positions.last().fixObservedMs)
        assertEquals(2.0,positions.last().cumulativeAscentM!!,0.0)
        assertEquals(80.0,positions.last().distanceM,0.0)
        assertEquals(3,recordedSlots((ticks+tail.copy(segment=2)).asSequence()).count())
        assertEquals(3,recordedSlots((ticks+tail.copy(elapsedSec=3)).asSequence()).count())
        assertEquals(3L,clock.boundarySlot(2995))
        clock.resume(3000)
        assertNull(clock.take(3010))
        assertEquals(4L,clock.take(4000))
    }

    @Test fun immediateRestartKeepsBothBlocksButOnlyOnePowerSlotAndOneTimerSecond() {
        val clock=RecordingClock()
        val regular=listOf(row(1000,52,150),row(2000,60,200))
        regular.forEach { assertEquals(it.elapsedSec,clock.take(it.timeMs-start)) }
        clock.resume(2350)
        val stop=checkpoint(2560).copy(segment=2,activeMs=2330)
        val next=checkNotNull(ObservationGate().boundaryFix(stop,clock.boundarySlot(2560),
            origin+2560,origin+2350,origin+2460,0.0,point(68).lon,3.0,20.0))
        val rows=recordedSlots((regular+next).asSequence()).toList()
        val ride=Ride(7,start,stop.last,2,2,80.0,2.0,175.0,200,120.0,120,28.8,
            "saved",exactActiveMs=2330)
        val report=trainingReview(ride,rows,listOf(Lap(1,start,stop.last,80.0,2,2)),200)
        assertEquals(listOf(1,1,2),report.samples.map { it.segment })
        assertEquals(2L,report.endSec)
        assertEquals(2330L,report.ride.timerMs)
        assertEquals(2,recordedSecondCount(report.samples,0,3))
        assertEquals(PowerCoverage(2,2,2,1000L),report.powerCoverage)
        assertEquals(175.0,report.laps.single().power!!,0.0)
        assertEquals(measuredPowerIntegral(regular),measuredPowerIntegral(report.samples))
        assertEquals(2,trainingTrace(report.samples,TrainingMetric.POWER,0,3).count)
        assertEquals(heartDistribution(regular),heartDistribution(report.samples))
        // Historical repeated readings with a new sensor packet keep the old last-wins rule.
        val replacement=next.copy(power=110)
        assertEquals(listOf(regular.first(),replacement),historyObservations(regular+replacement))
    }

    @Test fun delayedTickAndLaterStopSharingSlotElevenRetainBothFixesAndTheMeasuredSlot() {
        val clock=RecordingClock()
        assertEquals(9L,clock.take(9000))
        assertEquals(11L,clock.take(10_600))
        assertEquals(11L,clock.boundarySlot(11_700))
        val regular=listOf(row(9000,52,150),row(10_600,60,200).copy(elapsedSec=11))
        val tail=checkNotNull(ObservationGate().boundaryFix(checkpoint(11_700),11,
            origin+11_700,origin,origin+11_600,0.0,point(68).lon,3.0,30.0))
        val history=historyObservations(recordedSlots((regular+tail).asSequence()).toList())
        assertEquals(regular+tail,history)
        assertEquals(2,recordedSecondCount(history,0,11))
        assertEquals(2,trainingTrace(history,TrainingMetric.POWER,0,11).count)
        assertEquals(heartDistribution(regular),heartDistribution(history))
        assertNull(measuredPowerIntegral(history))
        assertFalse((regular+tail.copy(power=220)).supplementalPosition(2))
        assertFalse((regular+tail.copy(fixObservedMs=regular.last().fixObservedMs)).supplementalPosition(2))
    }
}
