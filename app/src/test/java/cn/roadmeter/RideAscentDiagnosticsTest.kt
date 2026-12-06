package cn.roadmeter

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RideAscentDiagnosticsTest {
    @get:Rule val folder=TemporaryFolder()

    @Test fun heightAccuracyKeepsTheReportedValueEvenWhenRejected() {
        assertEquals("altitude_missing",GnssHeightReading(null,2.0).rejection)
        assertEquals("altitude_invalid",GnssHeightReading(Double.NaN,2.0).rejection)
        assertEquals("vertical_accuracy_missing",GnssHeightReading(0.0,null).rejection)
        assertEquals("vertical_accuracy_invalid",GnssHeightReading(0.0,-1.0).rejection)
        val poor=GnssHeightReading(-10.0,12.2)
        assertEquals("vertical_accuracy_poor",poor.rejection)
        assertEquals(12.2,poor.accuracy!!,0.0)
        assertNull(GnssHeightReading(0.0,12.0).rejection)
    }

    @Test fun fiveSecondsOfMissingHeightPreserveTheTrendButLongerLapsesBreakItOnlyOnce() {
        val track=RideHeightContinuity()
        fun fix(t:Long,h:Double?)=track.record(t,10.0,10.0,false,h,"气压·相对高度",Double.NaN)
        track.clear("ride_start")
        assertEquals("ride_start",fix(1000,0.0).resetReason)
        assertEquals(3.0,fix(2000,3.0).gainM,1e-9)
        assertEquals("height_rejected",fix(5000,null).decision)
        val short=fix(7000,4.0)
        assertNull(short.resetReason)
        assertEquals(1.0,short.gainM,1e-9)
        assertEquals("height_gap",fix(12001,null).resetReason)
        assertNull(fix(14000,null).resetReason)
        assertNull(track.heightAt)
        val restored=fix(15000,80.0)
        assertEquals("baseline",restored.decision)
        assertEquals(0.0,restored.gainM,0.0)
        assertEquals(15000L,track.heightAt)
    }

    @Test fun longStationaryDriftTrackBreakAndSourceChangeNeverCreateClimb() {
        val track=RideHeightContinuity()
        fun fix(t:Long,h:Double,step:Double=10.0,mps:Double?=step,gap:Boolean=false,kind:String="气压·相对高度") =
            track.record(t,step,mps,gap,h,kind,Double.NaN)
        fix(1000,100.0)
        assertEquals(3.0,fix(2000,103.0).gainM,1e-9)
        for(second in 3..10)assertEquals(0.0,fix(second*1000L,104.0+second,0.0).gainM,0.0)
        // An unresolved speed is not a confirmed restart.
        assertNull(fix(11000,115.0,0.0,null).resetReason)
        val resume=fix(12000,116.0)
        assertEquals("long_stop",resume.resetReason)
        assertEquals(0.0,resume.gainM,0.0)
        val gap=fix(14000,190.0,0.0,0.0,true)
        assertEquals("track_gap",gap.resetReason)
        assertEquals(0.0,gap.gainM,0.0)
        val source=fix(15000,10.0,kind="气压·平均海平面")
        assertEquals("source_changed",source.resetReason)
        assertEquals(0.0,source.gainM,0.0)
        track.clear("provider_disabled")
        assertEquals("provider_disabled",fix(16000,90.0,0.0,0.0,true).resetReason)
    }

    @Test fun aSatelliteOnlyClimbDoesNotBridgeAnUnobservedChangeInAltitude() {
        val track=RideHeightContinuity()
        fun fix(t:Int,height:Double?)=track.record(t*1000L,5.0,5.0,false,height,"卫星·椭球高",4.0)
        var climb=0.0
        for(second in 1..80)climb+=fix(second,10.0+second*.5).gainM
        assertTrue(climb>20)
        val reasons=(81..90).mapNotNull { fix(it,null).resetReason }
        assertEquals(listOf("height_gap"),reasons)
        val plateau=(91..155).map { fix(it,170.0) }
        assertEquals("awaiting_trend",plateau.first().decision)
        assertEquals(0.0,plateau.sumOf {it.gainM},1e-6)
    }

    @Test fun oneSatelliteSpikeLeavesTheTrustedHeightUntouchedAndTwoAgreeingFixesStartANewBaseline() {
        val track=RideHeightContinuity()
        var now=0L
        DiagnosticRecorder(folder.newFolder("outlier"),{now},{now}).use { log ->
            fun fix(second:Int, height:Double):AscentObservation {
                now=second*1000L
                val sample=track.record(now,5.0,5.0,false,height,"卫星·椭球高",3.0)
                log.event("location","fix_accepted",mapOf("recording" to true,"fixElapsedMs" to now,
                    "heightRejection" to sample.heightRejection,"ascentResetReason" to sample.resetReason,
                    "altitudeM" to sample.acceptedHeight,"ascentDecision" to sample.decision,"ascentDeltaM" to sample.gainM))
                return sample
            }
            fix(1,50.0);fix(2,50.0)
            val spike=fix(3,130.0)
            assertEquals("height_outlier",spike.heightRejection)
            assertNull(spike.acceptedHeight)
            assertNull(spike.resetReason)
            assertEquals(2000L,track.heightAt)
            val recovered=fix(4,51.0)
            assertNull(recovered.heightRejection)
            assertNull(recovered.resetReason)
            assertEquals(51.0,recovered.acceptedHeight!!,0.0)
            assertEquals(4000L,track.heightAt)
            assertNull(fix(5,150.0).acceptedHeight)
            val newLevel=fix(6,151.0)
            assertEquals("height_jump",newLevel.resetReason)
            assertEquals(151.0,newLevel.acceptedHeight!!,0.0)
            assertEquals(0.0,newLevel.gainM,0.0)
            assertEquals(6000L,track.heightAt)
            val rows=log.snapshot(folder.newFolder("jump-export")).files.flatMap { it.readLines() }
            assertTrue(rows.any { "\"fixElapsedMs\":3000" in it && "\"heightRejection\":\"height_outlier\"" in it })
            assertTrue(rows.any { "\"fixElapsedMs\":4000" in it && "\"heightRejection\":null" in it })
            assertTrue(rows.any { "\"fixElapsedMs\":6000" in it && "\"ascentResetReason\":\"height_jump\"" in it })
        }
        track.clear("segment_start")
        track.record(10_000,5.0,5.0,false,30.0,"卫星·椭球高",3.0)
        track.record(14_000,5.0,5.0,false,130.0,"卫星·椭球高",3.0)
        assertEquals("height_gap",track.record(15_001,5.0,5.0,false,null,"卫星·椭球高",3.0).resetReason)
    }

    @Test fun defaultLogRetainsHeightTransitionsAndAccountsForEveryCoalescedGain() {
        var now=100_000L
        DiagnosticRecorder(folder.newFolder("logs"),{now},{now}).use { log ->
            log.setRide(4)
            fun fix(reason:String?=null,reset:String?=null,gain:Double=0.0) {
                log.event("location","fix_accepted",mapOf("recording" to true,"ascentDecision" to
                    (if(reason!=null)"height_rejected" else if(gain>0)"accumulating" else "baseline"),
                    "heightRejection" to reason,"ascentResetReason" to reset,"ascentDeltaM" to gain,
                    "verticalAccuracyM" to if(reason!=null)13.4 else 3.0))
                now+=1000
            }
            fix(reset="ride_start");fix(gain=.75);fix(gain=1.25)
            fix(reason="vertical_accuracy_poor");fix(reason="vertical_accuracy_poor")
            fix();fix(reset="source_changed")
            now+=30_000
            fix(gain=.5)
            val rows=log.snapshot(folder.newFolder("export")).files.flatMap { it.readLines() }
            val kept=rows.filter {it.contains("\"action\":\"fix_accepted\"")}
            assertEquals(5,kept.size)
            assertTrue(kept.any { it.contains("vertical_accuracy_poor") && it.contains("13.4") })
            assertTrue(kept.any { it.contains("source_changed") })
            assertTrue(kept.any { it.contains("\"ascentDeltaM\":0.5") })
            assertTrue(rows.any { it.contains("\"summarizedAscentDeltaM\":2.0") && it.contains("\"location.fix_accepted\":3") })
        }
    }
}
