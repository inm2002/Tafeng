package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class RecordedSegmentReplayTest {
    private fun point(m:Int)=RoutePoint(0.0,Math.toDegrees(m/6371000.0))
    private fun track(start:Int=0,end:Int=150):SegmentMatcher {
        val course=BikeCourse("测试",listOf(listOf(point(start),point(end))))
        return SegmentMatcher(CourseEntry("$start-$end",course.name,course.distanceM),course)
    }
    private fun row(t:Long,x:Int,block:Int=1,kmh:Double?=30.0)=Sample(t,t/1000,x.toDouble(),kmh,
        null,null,null,null,null,point(x).lat,point(x).lon,block)

    @Test fun sharesOneScanAcrossCoursesAndTimesGatesOnTheObservationClock() {
        val review=RecordedSegmentReplay(listOf(track(0,150),track(30,100)),emptyList())
        for((i,x) in (-10..160 step 10).withIndex()) {
            val time=1000L+1000L*i
            review.sample(row(time+400,x).copy(fixObservedMs=time,horizontalAccuracyM=6.0))
        }
        val passes=review.finish().map { it.single() }
        assertTrue(review.hasLocations)
        assertTrue(passes.all { it.eligible })
        assertEquals(2000L,passes[0].start)
        assertEquals(17_000L,passes[0].end)
        assertEquals(5000L,passes[1].start)
        assertEquals(12_000L,passes[1].end)
    }

    @Test fun newReviewReplaysCloseParallelExcursionAndOffsetFinishUsingOriginalFixTimes() {
        val review=RecordedSegmentReplay(listOf(track(0,700)),emptyList())
        for((i,x) in (-6..714 step 6).withIndex()) {
            val offset=when(x) {
                90,258,678 -> 6
                in 96..252 -> 9
                684 -> 8
                690 -> 10
                in 696..714 -> 12
                else -> 0
            }
            val t=1000L+i*1000L
            review.sample(row(t+400,x).copy(lat=Math.toDegrees(offset/6371000.0),fixObservedMs=t,horizontalAccuracyM=3.79))
        }
        val pass=review.finish().single().single()
        assertTrue(pass.eligible)
        assertEquals(2000L,pass.start)
        assertEquals(118_667L,pass.end)
        assertEquals(pass.end-pass.start,pass.ridingMs)
    }

    @Test fun legacyPauseWithoutAccuracyKeepsActualOdometerEvidencePastAnEmptyResumeSlot() {
        val events=listOf(RideEvent(7200,false,"auto"),RideEvent(27_200,true,"auto"))
        val review=RecordedSegmentReplay(listOf(track()),events)
        for(x in 0..60 step 10) review.sample(row(1000L+x*100,x,kmh=if(x==60)0.0 else 30.0))
        review.sample(row(27_250,60,2,null).copy(lat=null,lon=null))
        review.sample(row(27_500,62,2,null).copy(distanceM=60.0))
        for(x in 70..150 step 10)review.sample(row(28_000L+(x-70)*100,x,2))
        val pass=review.finish().single().single()
        assertTrue(pass.eligible)
        assertEquals(20_000L,pass.end-pass.start-pass.ridingMs)
    }

    @Test fun pausedSamplesCannotStartAnotherAttemptAndFewFixesCannotEraseKnownResults() {
        val review=RecordedSegmentReplay(listOf(track()),listOf(RideEvent(2000,false,"manual"),RideEvent(30_000,true)))
        for(x in 0..160 step 10)review.sample(row(1000L+x*100,x))
        assertTrue(review.finish().single().isEmpty())
        assertFalse(review.hasLocations)
    }

    @Test fun finalGateMayShareFinishTimeButPostFinishPositionsCannotCompleteAPass() {
        fun replay(end:Long):List<SegmentResult> {
            val review=RecordedSegmentReplay(listOf(track()),listOf(RideEvent(end,false,"finish")))
            for(x in 0..160 step 10)review.sample(row(1000L+x*100,x))
            return review.finish().single()
        }
        assertTrue(replay(16_000L).single().eligible)
        assertFalse(replay(10_000L).single().eligible)
    }

    @Test fun revisionTracksLegacyGeometryButNeitherRenameNorCategoryReplacesRecordedTitles() {
        val original=BikeCourse("原名",listOf(listOf(point(0),point(100))))
        val entry=CourseEntry("id","原名",100.0,legacyGeometry=true)
        val renamed=entry.copy(name="新名",category="训练")
        assertEquals("4",segmentReviewKey(entry.copy(legacyGeometry=false),original))
        assertEquals(segmentReviewKey(entry,original),segmentReviewKey(renamed,original.copy(name="新名")))
        assertNotEquals(segmentReviewKey(entry,original),segmentReviewKey(entry,original.copy(segments=listOf(listOf(point(0),point(105))))))
        val pass=SegmentResult("id","原名",1000,40_000)
        assertTrue(sameSegmentTimes(listOf(pass),listOf(pass.copy(name="新名"))))
        assertFalse(sameSegmentTimes(listOf(pass),listOf(pass.copy(interruption="定位中断"))))
        assertFalse(sameSegmentTimes(listOf(pass),emptyList()))
    }
}
