package cn.roadmeter

import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class RecordFixClockTest {
    @Test fun mixedAndroidIntervalsKeepRealMovingFixesAcrossSecondBoundaries() {
        val ms=listOf(0L,999,2001,2759,3762,4263,5003,5757,6755,7754,8260,9007,9755,10262,11009,11756,12755)
        val c=RecordFixClock()
        assertEquals(listOf(0L,999,2001,3762,5003,5757,6755,7754,9007,9755,11009,11756,12755),
            ms.filter {c.take(it,true)})
        val regular=RecordFixClock()
        val selected=(0L..120_000L step 667L).filter {regular.take(it,true)}
        assertTrue(selected.size in 119..121)
        assertTrue(selected.zipWithNext().all { (a,b) -> b-a>=650 })
    }

    @Test fun fastPairRequiresEvidenceAtBothEndsAndDoesNotAcceptBurstsOrDuplicates() {
        fun fix(v:Double?,err:Double?)=TrackFix(0,0L,5.0,v,err).reliableMotionForTiming
        assertTrue(fix(5.0,0.5))
        assertFalse(fix(0.0,0.5))
        assertFalse(fix(1.0,0.5))
        assertFalse(fix(null,0.5))
        assertFalse(fix(5.0,null))
        assertFalse(fix(5.0,1.1))
        assertFalse(fix(Double.NaN,0.2))
        for (a in listOf(false,true)) for (b in listOf(false,true)) {
            val c=RecordFixClock()
            c.take(0);c.take(500);assertTrue(c.take(1250,a))
            assertEquals(a && b,c.take(1950,b))
            assertFalse(c.take(1950,true))
            c.reset()
            assertFalse(c.take(1950,true))
            assertTrue(c.take(2100,false))
        }
        val burst=RecordFixClock()
        assertEquals(listOf(0L,1250,2050),listOf(0L,500,1250,1820,1950,2050).filter {burst.take(it,true)})
    }

    @Test fun halfSecondFixesWithJitterKeepTheOriginalNearSecondMeasurements() {
        val clock = RecordFixClock()
        val input = listOf(0L, 495, 974, 1510, 2030, 2470, 2940, 3485, 4010)
        assertEquals(listOf(0L, 974, 2030, 2940, 4010), input.filter(clock::take))
        val longRide = RecordFixClock()
        val jitter = listOf(0, -45, -67, 12, 52, 46, -38, -12)
        val times = (0..1200).map { it * 500L + jitter[it % jitter.size] }
        assertEquals(times.filterIndexed { index, _ -> index % 2 == 0 }, times.filter(longRide::take))
    }

    @Test fun slightlyEarlyOneHzHardwareDoesNotSkipEveryOtherFix() {
        for (intervals in listOf(listOf(990L), listOf(965L, 1005, 1029), listOf(830L,1170))) {
            val input = (0..120).runningFold(0L) { t,i -> t+intervals[i % intervals.size] }
            assertEquals(input,input.filter(RecordFixClock()::take))
        }
    }

    @Test fun duplicatesReorderingBatchesAndRestartDoNotInventMeasurementTimes() {
        val clock=RecordFixClock()
        val mixed=listOf(-1L,0,250,500,750,1000,1000,500,1250,1500,1750,2000)
        assertEquals(listOf(0L,1000,2000),mixed.filter(clock::take))
        clock.reset()
        assertFalse(clock.take(2000)) // last fix before pause is delivered again
        assertFalse(clock.take(1750))
        assertTrue(clock.take(2180)) // a new segment takes its first real observation
        assertFalse(clock.take(2250))
        assertTrue(clock.take(20_000))
        assertFalse(clock.take(20_001))
        assertFalse(clock.take(20_050))
        assertTrue(clock.take(21_000))
    }

    @Test fun boundaryBurstsCannotProduceTwoCloselySpacedRecordingObservations() {
        val input=listOf(0L,500,880,930,1000,1500,1780,1800,1960,1990,2000,2100,2500,2940,3000)
        assertEquals(listOf(0L,930,1960,2940),input.filter(RecordFixClock()::take))
        // A late observation in one slot plus an early one in the next must not pass as two fixes.
        val late=listOf(0L,400,820,875,1490,1920,1980,2450,2980)
        assertEquals(listOf(0L,1490,2450),late.filter(RecordFixClock()::take))
    }

    private class Ride {
        val motion=GnssMotion<Double> { a,b -> abs(a-b) }
        val autoPause=AutoPauseDetector()
        var total=0.0
        var recorded=0.0
        var breaks=0
        var state="recording"
        val transitions=mutableListOf<Pair<String,Long>>()

        fun update(ms:Long,position:Double,speed:Double) {
            val time=100_000L+ms
            val fix=motion.update(TrackFix(position,time,3.0,speed,.25)) ?: return
            total+=fix.meters
            if(state=="recording")recorded+=fix.meters
            if(fix.gap)breaks++
            if(autoPause.transition(state,fix.mps?.times(3.6),time)){
                state=if(state=="recording")"autoPaused" else "recording"
                transitions+=state to ms
                motion.reset()
                autoPause.reset()
            }
        }
    }

    @Test fun eightStationaryExcursionPhasesMatchTheOneHzOdometerAndPauseBaseline() {
        for(shift in 0L..875L step 125L) for(offset in listOf(12.0,75.0)) {
            val clock=RecordFixClock()
            val selected=Ride()
            val reference=Ride()
            for(t in 0L..40_000L step 250L) {
                val x=if(t in (19_000L+shift) until (19_750L+shift)) offset else 0.0
                if(clock.take(100_000L+t))selected.update(t,x,0.0)
                if(t%1000L==0L)reference.update(t,x,0.0)
            }
            val case="shift=$shift offset=$offset"
            assertEquals(case,reference.total,selected.total,0.0)
            assertEquals(case,0.0,selected.total,0.0)
            assertEquals(case,reference.recorded,selected.recorded,0.0)
            assertEquals(case,0,selected.breaks)
            assertEquals(case,reference.breaks,selected.breaks)
            assertEquals(case,listOf("autoPaused" to 8000L),selected.transitions)
            assertEquals(case,reference.transitions,selected.transitions)
        }
    }

    @Test fun movingHistoryCreditsNormalIntervalsAndNeverBridgesTheLongOutage() {
        for(gap in listOf(0L,3000L,8000L)){
            val clock=RecordFixClock()
            val selected=Ride()
            val reference=Ride()
            for(t in 0L..60_000L step 250L) {
                if(t>20_000L && t<20_000L+gap)continue
                if(clock.take(100_000L+t,true))selected.update(t,t*.004,4.0)
                if(t%1000L==0L)reference.update(t,t*.004,4.0)
            }
            assertEquals(if(gap==8000L) 208.0 else 240.0, selected.recorded, 1e-8)
            assertEquals(reference.recorded,selected.recorded,1e-8)
            assertEquals(if(gap==8000L) 1 else 0, selected.breaks)
            assertEquals(reference.breaks,selected.breaks)
            assertEquals(reference.transitions,selected.transitions)
        }
    }

    @Test fun actualStopAndRestartKeepBothTransitionsAndRecordedDistance() {
        val clock=RecordFixClock()
        val selected=Ride()
        val reference=Ride()
        for(t in 0L..40_000L step 250L){
            val velocity=when { t<10_125L -> 5.0; t<22_375L -> 0.0; else -> 6.0 }
            val x=t.coerceAtMost(10_125L)*.005+(t-22_375L).coerceAtLeast(0L)*.006
            if(clock.take(100_000L+t,velocity>1.0))selected.update(t,x,velocity)
            if(t%1000L==0L)reference.update(t,x,velocity)
        }
        assertEquals(listOf("autoPaused" to 19_000L, "recording" to 26_000L),selected.transitions)
        assertEquals(reference.transitions,selected.transitions)
        assertEquals(128.0,selected.recorded,1e-8)
        assertEquals(reference.recorded,selected.recorded,1e-8)
        assertEquals(0,selected.breaks)
    }
}
