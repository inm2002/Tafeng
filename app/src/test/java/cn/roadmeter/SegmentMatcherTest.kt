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

    @Test fun closelyAlignedFixesOnABendCanRejoinAfter153MetresAndCrossOffsetTimingLines() {
        // Synthetic circular arc, with lateral offsets based on the ride diagnostics.
        val radius=520.0
        fun arc(s:Int,offset:Double=0.0):RoutePoint {
            val angle=s/radius
            val x=(radius-offset)*kotlin.math.sin(angle)
            val y=radius-(radius-offset)*kotlin.math.cos(angle)
            return RoutePoint(Math.toDegrees(y/6371000.0),Math.toDegrees(x/6371000.0))
        }
        val track=matcher(*(0..720 step 6).map {arc(it)}.toTypedArray())
        val events=mutableListOf<String>()
        track.diagnosticEvent={action,_->events.add(action)}
        val pass=(-6..726 step 6).mapIndexedNotNull {i,s->
            val offset=when(s) {
                in -6..6 -> 12.4
                12 -> 9.0
                18,204,366 -> 6.36
                in 210..360 -> 8.3+1.58*kotlin.math.sin((s-210)*Math.PI/150)
                696 -> 5.0
                702 -> 8.2
                708 -> 10.0
                714,720,726 -> 12.4
                else -> 0.0
            }
            track.update(arc(s,offset),1000L+i*1000,3.79)
        }.single()
        assertTrue(pass.eligible)
        assertTrue(pass.start in 1950L..2050L)
        assertTrue(pass.end in 121_950L..122_050L)
        assertTrue("corridor_rejoined" in events)
        assertFalse("attempt_interrupted" in events)
        assertFalse("finish_gate_missed" in events)
    }

    @Test fun wideningEndpointLinesDoesNotAcceptParallelSidewaysOrTooDistantPasses() {
        fun passes(path:List<RoutePoint>)=matcher(p(0),p(180)).follow(path)
        val beforeFinish=(0..150 step 6).map {p(it)}
        assertTrue(passes((-6..186 step 6).map {p(it,12)}).isEmpty())
        assertTrue(passes((0..108 step 6).map {p(it)}+(114..186 step 6).map {p(it,10)}).isEmpty())
        assertTrue(passes(beforeFinish+listOf(p(156,3),p(162,7),p(168,10),p(174,14),p(183,16))).isEmpty())
        assertTrue(passes(beforeFinish+listOf(p(156),p(162),p(170),p(176),p(179,10),p(181,14))).isEmpty())
        assertTrue(passes(beforeFinish+listOf(p(156,3),p(162,7),p(168,10),p(174,12),p(178,12))).isEmpty())
        val uncertain=matcher(p(0),p(180))
        val path=beforeFinish+listOf(p(156,3),p(162,7),p(168,10),p(174,12),p(184,12),p(190,12))
        val results=path.mapIndexedNotNull {i,fix->
            uncertain.update(fix,1000L+i*1000,if(i==path.size-3)23.0 else 3.79)
        }
        assertTrue(results.isEmpty())
    }

    @Test fun nearParallelProgressStillRequiresRejoiningWithinTimeDistanceAndCourseFraction() {
        for((length,step,offsetLength) in listOf(Triple(1000,3,150),Triple(1000,7,240),Triple(360,4,120))) {
            val track=matcher(p(0),p(length))
            val path=(0..length+step step step).map {x->p(x,when(x) {
                in 42 until 52 -> 6
                in 52 until 52+offsetLength -> 10
                else -> 0
            })}
            assertTrue("length=$length",track.follow(path).isEmpty())
            assertFalse(requireNotNull(track.takeInterruption()).eligible)
        }
    }

    // Long GPX chords under-sample the road near the finish. Use the same approach
    // for the positive case and the parallel-road / missed-line counterexamples.
    private fun rideSparseApproach(tracker:SegmentMatcher,stopAt:Int=1196) {
        for(x in -4..stopAt step 8) {
            val offset=when {
                x<=1020 -> 0
                x<=1084 -> (x-1020)/5
                x in 1120..1155 -> 15
                else -> 12
            }
            assertNull(tracker.update(p(x,offset),(x+4)/8*1000L+1000,4.0))
        }
    }

    @Test fun sparseFinishUsesTheCrossingTimeOnceTwoFixesConfirmTheExit() {
        val tracker=matcher(p(0),p(820),p(1040),p(1200))
        rideSparseApproach(tracker)
        val t=151_000L // x=1196
        assertNull(tracker.update(p(1204,12),t+1000,4.0))
        assertNull(tracker.update(p(1212,10),t+2000,4.0))
        assertNull(tracker.update(p(1220,7),t+3000,4.0))
        val pass=tracker.update(p(1228,5),t+4000,4.0)!!
        assertTrue(pass.eligible)
        assertEquals(t+500,pass.end)
        assertNull(tracker.update(p(1236,4),t+5000,4.0))
        assertNull(tracker.takeInterruption())
    }

    @Test fun sparseFinishNeedsFreshOrderedFixesOnBothSidesOfTheLine() {
        for(mode in listOf("parallel","turnAway","reverse","jump","poorAccuracy","noLine","endAtGate","pause",
            "lateMerge","denseTrack","lostApproach")) {
            val route=if(mode=="denseTrack")(0..1200 step 10).map {p(it)} else listOf(p(0),p(820),p(1040),p(1200))
            val tracker=matcher(*route.toTypedArray())
            rideSparseApproach(tracker,if(mode=="lostApproach")1180 else 1196)
            val t=151_000L
            if(mode=="lostApproach") {
                tracker.update(p(1188,12),t-1000,18.0)
                tracker.update(p(1196,12),t,4.0)
            }
            val results=mutableListOf<SegmentResult>()
            if(mode=="noLine") {
                tracker.update(p(1198,12),t+1000,4.0)?.let(results::add)
            } else {
                tracker.update(p(1204,12),t+1000,4.0)?.let(results::add)
                if(mode=="pause"){tracker.pause(t+1100,true);tracker.resume(t+1900)}
                for(i in 2..15) {
                    if(mode=="endAtGate")break
                    val x=when(mode) {"reverse"->1204-i*3; "jump"->1200+i*40; else->1196+i*8}
                    val y=when(mode) {"parallel"->12;"turnAway"->12+i*4;"lateMerge"->if(i<10)12 else 3;else->maxOf(4,14-i*2)}
                    tracker.update(p(x,y),t+i*1000,if(mode=="poorAccuracy" && i==2)18.0 else 4.0)?.let(results::add)
                }
            }
            tracker.interrupt("骑行结束")
            assertTrue(mode,results.isEmpty())
            assertFalse(mode,requireNotNull(tracker.takeInterruption()){mode}.eligible)
        }
    }

    @Test fun twoSecondSamplesCanConfirmAnExitObservedInsideTheWindow() {
        for(insideAt52m in listOf(true,false)) {
            val tracker=matcher(p(0),p(820),p(1040),p(1200))
            rideSparseApproach(tracker)
            val points=listOf(p(1204,12),p(1220,12),p(1236,10),p(1252,if(insideAt52m)6 else 10),
                p(1268,6),p(1284,5))
            val results=points.mapIndexedNotNull {i,pt->tracker.update(pt,152_000L+i*2000,4.0)}
            if(insideAt52m)assertEquals(151_500L,results.single().end)
            else assertTrue(results.isEmpty())
        }
    }

    @Test fun theNextFreshFixCanRejoinAcrossBudgetBoundaryButAnExtraOutsideFixCannot() {
        for (perSecond in listOf(4,5)) for (next in listOf("rejoin","outside","delayed","jump","reverse")) {
            val tracker=matcher(p(0),p(900))
            val events=mutableListOf<Pair<String,Map<String,Any?>>>()
            tracker.diagnosticEvent={action,fields->events.add(action to fields)}
            tracker.follow((0..95 step 5).map {p(it)})
            var time=21_000L
            var x=100
            tracker.update(p(x,6),time,3.79)
            // At 4 m/s the last outer fix is exactly 45 s old. At 5 m/s progress
            // reaches 220 m a second before the time limit.
            repeat(if(perSecond==4)45 else 44) {
                time+=1000
                x+=perSecond
                tracker.update(p(x,10),time,3.79)
            }
            assertNotNull("last permitted fix $perSecond",tracker.started)
            time+=if(next=="delayed")3200 else 1000
            x+=when(next) {"jump"->24; "reverse"->-8; else->perSecond}
            tracker.update(p(x,if(next=="outside")10 else 6),time,3.79)
            val result=tracker.follow(((x+perSecond)..(900+perSecond) step perSecond).map {p(it)},time+1000)
            if(next=="rejoin") {
                assertTrue(result.single().eligible)
                assertTrue(events.any {(action,fields)->action=="corridor_rejoined" && fields["boundaryRejoin"]==true})
            } else {
                assertTrue("$perSecond $next",result.isEmpty())
                assertFalse(requireNotNull(tracker.takeInterruption()).eligible)
            }
        }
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
