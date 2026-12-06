package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class SegmentMatcherTest {
    private fun p(x:Int,y:Int=0)=RoutePoint(Math.toDegrees(y/6371000.0), Math.toDegrees(x/6371000.0))
    private fun matcher(vararg points:RoutePoint):SegmentMatcher {
        val course=BikeCourse("赛段",listOf(points.toList()))
        return SegmentMatcher(CourseEntry("test",course.name,course.distanceM),course)
    }
    private fun SegmentMatcher.follow(points:List<RoutePoint>,from:Long=1000L)=
        points.mapIndexedNotNull {i,point->update(point,from+i*1000L,6.0)}
    private fun observation(time:Long,point:RoutePoint,distance:Int,speed:Double?,pressure:Double?=null)=
        Sample(time,0,distance.toDouble(),speed,null,null,null,null,null,point.lat,point.lon,1,pressureHpa=pressure)

    @Test fun timingInterpolatesBothLinesBetweenSamples() {
        val pass=matcher(p(0),p(200)).follow((-12..208 step 20).map {p(it)}).single()
        assertEquals(1600,pass.start)
        assertEquals(11600,pass.end)
    }
    @Test fun renamingAnActiveSegmentKeepsItsTimingAndStableResultId() {
        val tracker=matcher(p(0),p(200))
        val path=(-12..208 step 20).map {p(it)}
        assertTrue(tracker.follow(path.take(6)).isEmpty())
        assertEquals(1600L,tracker.started)
        tracker.updateEntry(tracker.entry.copy(name="晨练折返",category="训练"))
        val result=tracker.follow(path.drop(6),7000).single()
        assertEquals(SegmentResult("test","晨练折返",1600,11600),result)
    }
    @Test fun smallSidewaysEndpointNoiseDoesNotRotateTheTimingGate() {
        val pass=matcher(p(0),p(0,1),p(99,1),p(100,1),p(100))
            .follow((-10..110 step 10).map {p(it)}).single()
        assertTrue(pass.end-pass.start in 9900L..10100L)
    }
    @Test fun crossingStartFromSideAndJoiningInTheMiddleDoNotCount() {
        val tracker=matcher(p(0),p(150))
        val crossing=(-40..40 step 8).map {p(0,it)}
        val detour=(0..75 step 15).map {p(it,40)}+(40 downTo 0 step 10).map {p(75,it)}
        assertTrue(tracker.follow(crossing+detour+(75..155 step 10).map {p(it)}).isEmpty())
    }
    @Test fun aGapAPauseOrLeavingTheCorridorDiscardsTheAttempt() {
        for(interruption in listOf("gap","pause","detour")) {
            val tracker=matcher(p(0),p(150))
            tracker.follow((0..60 step 10).map {p(it)})
            assertNotNull(tracker.started)
            var resume=9000L
            when(interruption) {
                "gap" -> resume+=9000
                "pause" -> tracker.reset()
                else -> tracker.update(p(60,32),8000,6.0)
            }
            assertTrue(tracker.follow((65..155 step 10).map {p(it)},resume).isEmpty())
        }
    }
    @Test fun outAndBackAndConsecutiveCircuitsAreSeparatePasses() {
        val tracker=matcher(p(0),p(100),p(0))
        val lap=(10..100 step 10).map {p(it)}+(90 downTo 0 step 10).map {p(it)}
        val complete=tracker.follow(listOf(p(0))+lap+lap)
        assertEquals(2,complete.size)
        assertEquals(complete[0].end,complete[1].start)
        assertEquals(20_000,complete[0].end-complete[0].start)
    }
    @Test fun crossingAndOverlappingSegmentsMaintainIndependentAttempts() {
        val east=matcher(p(0),p(200))
        val short=matcher(p(40),p(130))
        val crossing=matcher(p(40,-80),p(40,80))
        val track=(-10..210 step 10).map {p(it)}
        val a=east.follow(track).single()
        val b=short.follow(track).single()
        assertTrue(b.start>a.start && b.end<a.end)
        assertTrue(crossing.follow(track).isEmpty())
    }
    @Test fun passingTheFinishAtAnInteriorCrossingDoesNotSkipTheLoop() {
        val tracker=matcher(p(0),p(100),p(100,60),p(50,60),p(50))
        assertTrue(tracker.follow((0..100 step 10).map {p(it)}).isEmpty())
        val continuation=(10..60 step 10).map {p(100,it)}+
            (90 downTo 50 step 10).map {p(it,60)}+(50 downTo 0 step 10).map {p(50,it)}
        val pass=tracker.follow(continuation,12_000).single()
        assertEquals(28_000,pass.end)
    }
    @Test fun stoppingBeforeFinishDoesNotCountAndStationaryNoiseCannotRestart() {
        val tracker=matcher(p(0),p(100))
        val before=(0..90 step 10).map {p(it)}+List(10){p(94)}
        assertTrue(tracker.follow(before).isEmpty())
        val completed=tracker.follow(listOf(p(103))+List(12){p(99)},21_000)
        assertEquals(1,completed.size)
    }

    @Test fun shortAutomaticStopAtSameLocationPreservesElapsedButExcludesStoppedTimeFromRiding() {
        val tracker=matcher(p(0),p(150))
        tracker.follow((0..60 step 10).map {p(it)})
        tracker.pause(7200,true)
        assertTrue(tracker.resume(27_200))
        assertNull(tracker.update(p(62),27_500,6.0))
        val result=tracker.follow((70..150 step 10).map {p(it)},28_000).single()
        assertTrue(result.eligible)
        assertEquals(35_000L,result.end-result.start)
        assertEquals(15_000L,result.ridingMs)
        assertNull(tracker.takeInterruption())
    }
    @Test fun resumeWithoutARecordedPauseCannotBridgeARecoveredRecordingSection() {
        val tracker=matcher(p(0),p(150))
        tracker.follow((0..60 step 10).map {p(it)})
        assertFalse(tracker.resume(7200))
        tracker.interrupt("记录不连续")
        assertFalse(requireNotNull(tracker.takeInterruption()).eligible)
        assertTrue(tracker.follow((70..150 step 10).map {p(it)},8000).isEmpty())
    }
    @Test fun uncertainAttemptCanBeReviewedWithoutBecomingAFinishOrBest() {
        for(reason in listOf("manual","long","relocated","poor","missing","unverified","reversal","gap","end")) {
            val tracker=matcher(p(0),p(150))
            tracker.follow((0..60 step 10).map {p(it)})
            when(reason) {
                "gap"->tracker.expire(15_000)
                "end"->tracker.interrupt("骑行结束")
                "reversal"->tracker.follow(listOf(p(45),p(25)),8000)
                "manual"->tracker.pause(7200,false)
                else->{
                    tracker.pause(7200,true)
                    tracker.resume(if(reason=="long")110_000 else 27_200)
                    when(reason) {
                        "long"->tracker.expire(117_000)
                        "relocated"->tracker.update(p(92),28_000,6.0)
                        "poor"->tracker.update(p(60),28_000,19.0)
                        "unverified"->tracker.update(p(60),28_000,12.0,false)
                        "missing"->tracker.expire(35_000)
                    }
                }
            }
            val result=requireNotNull(tracker.takeInterruption()){reason}
            assertFalse(reason,result.eligible)
            assertNotNull(result.interruption)
            assertTrue(result.ridingMs in 6000L..7000L)
            assertNull(tracker.takeInterruption())
            assertNull(tracker.started)
        }
    }

    @Test fun legacyRideCanContinueAfterLongRedLightOrShortCornerWithoutBarometer() {
        for(corner in listOf(false,true)) {
            val endY=if(corner)20 else 0
            val tracker=matcher(p(0),p(70),p(70,endY),p(150,endY))
            val duration=if(corner)11_000L else 198_000L
            for(x in 0..60 step 10) {
                val time=1000L+x*100
                tracker.update(p(x),time,12.0,false,observation(time,p(x),x,if(x==60)0.0 else 30.0))
            }
            tracker.pause(7200,true)
            tracker.expire(7200+duration)
            assertTrue(tracker.resume(7200+duration))
            val point=if(corner)p(70,20) else p(62)
            val restart=7500+duration
            tracker.update(point,restart,12.0,false,observation(restart,point,60,null))
            val result=tracker.follow((70..150 step 10).map {p(it,endY)},restart+1000).single()
            assertEquals(duration,result.end-result.start-result.ridingMs)
            assertNull(tracker.takeInterruption())
        }
    }

    @Test fun missingAccuracyCannotMaskMovingBeforeStopOdometerRelocationOrDifferentDeck() {
        for(reason in listOf("moving","distance","deck","poorFix","stale","relocated","longRelocation")) {
            val tracker=matcher(p(0),p(200))
            tracker.follow((0..50 step 10).map {p(it)})
            val stopped=observation(7000,p(60),60,if(reason=="moving")22.0 else 0.0,1000.0)
            tracker.update(p(60),7000,if(reason=="poorFix")21.0 else 12.0,reason=="poorFix",stopped)
            tracker.pause(7200,true)
            val restart=if(reason=="longRelocation")205_200L else 28_000L
            tracker.resume(restart)
            val point=when(reason) {"relocated" -> p(97); "longRelocation"->p(85); else->p(63)}
            val returned=observation(restart+500,point,if(reason=="distance")210 else 60,
                null,if(reason=="deck")996.0 else 1000.0)
            val sample=if(reason=="stale")returned.copy(timeMs=returned.timeMs+9000) else returned
            tracker.update(point,restart+500,12.0,false,sample)
            assertNull(reason,tracker.started)
            assertFalse(reason,requireNotNull(tracker.takeInterruption()){reason}.eligible)
        }
    }

    @Test fun shortcutToFinishAcrossUnriddenFinalBendDoesNotCompleteThePass() {
        val route=arrayOf(p(0),p(80),p(80,12),p(97,12),p(97),p(114))
        val approach=(0..80 step 10).map {p(it)}
        val shortcut=matcher(*route)
        shortcut.follow(approach)
        assertNull(shortcut.update(p(115),11_000,6.0))
        assertTrue(shortcut.follow(listOf(p(120),p(134)),12_000).isEmpty())
        val full=matcher(*route)
        full.follow(approach)
        val correct=listOf(p(80,6),p(80,12),p(87,12),p(97,12),p(97,6),p(97),p(105),p(116))
        assertEquals(1,full.follow(correct,10_000).size)
    }

    @Test fun openSegmentHasOneTimePerFullDirectedPassAmidPartialAndReverseVisits() {
        val startAtMiddle=(50..110 step 10).map {p(it)}
        val westbound=(100 downTo -10 step 10).map {p(it)}
        val eastbound=(0..110 step 10).map {p(it)}
        val tracker=matcher(p(0),p(100))
        val all=tracker.follow(startAtMiddle+westbound+eastbound+westbound+eastbound+westbound+eastbound.take(5))
        assertEquals(2,all.size)
        assertTrue(all.first().end<all.last().start)
        assertTrue(all.all { it.eligible && it.end-it.start==10_000L })
    }

    @Test fun crossingTheFinishDuringAPauseAndUnmarkedGpsBreaksRemainIneligible() {
        val stopped=matcher(p(0),p(100))
        stopped.follow((0..90 step 10).map {p(it)})
        stopped.pause(10_200,true)
        assertTrue(stopped.resume(30_000))
        assertNull(stopped.update(p(105),30_500,6.0))
        assertFalse(requireNotNull(stopped.takeInterruption()).eligible)

        val course=BikeCourse("多段 GPX",listOf(listOf(p(0),p(60)),listOf(p(61),p(150))))
        val gap=SegmentMatcher(CourseEntry("gpx",course.name,course.distanceM),course)
        assertTrue(gap.follow((0..150 step 10).map {p(it)}).isEmpty())
    }

    @Test fun twoRecordedTracksCanSeparateBrieflyWhileAdvancingThenRejoinBeforeFinish() {
        val tracker=matcher(p(0),p(650))
        // Reported accuracy was absent on the old ride. At 6 m/s the traces run
        // 17 metres apart for about 19 s and then converge well before the finish.
        val path=(0..660 step 6).map {x->
            val y=when(x){in 240..248 -> 9; in 249..365 -> 17; in 366..375 -> 11; else -> 0}
            p(x,y)
        }
        val passes=path.mapIndexedNotNull { i,point->tracker.update(point,i*1000L,12.0,false) }
        assertEquals(1,passes.size)
        assertNull(tracker.takeInterruption())
    }

    @Test fun aParallelRoadNeverStartsOrFinishesAndASustainedDepartureEndsTheAttempt() {
        for(mode in listOf("time","distance","fraction","far","side","finish","reverse")) {
            val length=if(mode=="fraction")160 else 650
            val tracker=matcher(p(0),p(length))
            val path=when(mode) {
                "time" -> (0..90 step 6).map {p(it)}+(92..150 step 2).map {p(it,16)}+(156..654 step 6).map {p(it)}
                "distance" -> (0..100 step 10).map {p(it)}+(110..270 step 10).map {p(it,16)}+(280..650 step 10).map {p(it)}
                "fraction" -> (0..60 step 6).map {p(it)}+(66..114 step 6).map {p(it,16)}+(120..162 step 6).map {p(it)}
                "far" -> (0..90 step 6).map {p(it)}+p(96,28)+(102..654 step 6).map {p(it)}
                "side" -> (0..660 step 6).map {p(it,16)}
                "finish"-> (0..600 step 6).map {p(it)}+(606..654 step 6).map {p(it,16)}
                else -> (0..90 step 6).map {p(it)}+listOf(p(96,16),p(89,16),p(82,16))+(90..654 step 6).map {p(it)}
            }
            val passes=path.mapIndexedNotNull {i,point->tracker.update(point,1000L+i*1000,12.0,false)}
            assertTrue(mode,passes.isEmpty())
        }
    }

    @Test fun repeatedlyGrazingBothSidesOfTheStartDoesNotTimeAnAttempt() {
        val tracker=matcher(p(0),p(150))
        val grazing=List(20){i->p(if(i%2==0)-2 else 2,if(i%3==0)6 else -6)}
        for((i,point) in grazing.withIndex()) {
            assertNull(tracker.update(point,i*1000L,8.0))
            assertNull(tracker.started)
        }
        val detour=listOf(p(0,25),p(24,32),p(47,33),p(63,25),p(72,5))
        assertTrue(tracker.follow(detour+(82..152 step 10).map {p(it)},21_000).isEmpty())
    }

    @Test fun aLongStopIsConfirmedAtTheSamePlaceAndDoesNotCreditUnobservedRiding() {
        for(shift in listOf(2,9)) {
            val tracker=matcher(p(0),p(150))
            tracker.follow((0..50 step 10).map {p(it)})
            tracker.update(p(60),7000,6.0,sample=observation(7000,p(60),60,0.0))
            tracker.pause(7200,true)
            tracker.expire(1_807_100)
            assertTrue(tracker.resume(1_807_200))
            val point=p(60+shift)
            tracker.update(point,1_807_500,6.0,sample=observation(1_807_500,point,60,null))
            val passes=tracker.follow((70..150 step 10).map {p(it)},1_808_000)
            if(shift==2) {
                val pass=passes.single()
                assertEquals(1_800_000,pass.end-pass.start-pass.ridingMs)
            } else {
                assertTrue(passes.isEmpty())
                assertFalse(requireNotNull(tracker.takeInterruption()).eligible)
            }
        }
    }

    @Test fun repeatedShortMovesWhilePausedCannotAccountForMostOfASegment() {
        val tracker=matcher(p(0),p(150))
        tracker.follow((0..50 step 10).map {p(it)})
        var time=7000L
        for(x in listOf(60,85)) {
            tracker.update(p(x),time,12.0,false,observation(time,p(x),60,0.0))
            tracker.pause(time+150,true)
            tracker.resume(time+5150)
            tracker.update(p(x+20),time+5500,12.0,false,observation(time+5500,p(x+20),60,null))
            time+=7000
        }
        assertNull(tracker.started)
        assertFalse(requireNotNull(tracker.takeInterruption()).eligible)
        assertTrue(tracker.follow((110..150 step 10).map {p(it)},time).isEmpty())
    }
}
