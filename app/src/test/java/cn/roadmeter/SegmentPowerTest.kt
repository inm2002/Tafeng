package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class SegmentPowerTest {
    private val profile=RiderPhysicsProfile()
    private fun point(m:Double,north:Double=0.0)=RoutePoint(Math.toDegrees(north/6371000),Math.toDegrees(m/6371000))
    private fun matcher():SegmentMatcher {
        val course=BikeCourse("测试坡",listOf(listOf(point(0.0),point(100.0),point(200.0))))
        return SegmentMatcher(CourseEntry("id",course.name,course.distanceM),course)
    }

    @Test fun trimUsesRiddenDistanceAndInterpolatesSparseTrackEnds() {
        val track=SegmentSlice(listOf(point(0.0),point(10.0),point(210.0)))
        val start=track.position(.25f)
        val end=track.position(.75f)
        assertEquals(1.2125,start,1e-5)
        val selected=track.section(start,end)
        assertEquals(2,selected.size)
        assertEquals(track.length*.5,BikeCourse("区间",listOf(selected)).distanceM,0.1)
        assertTrue(track.section(start,start).isEmpty())
        val across=SegmentSlice(listOf(RoutePoint(0.0,179.0),RoutePoint(0.0,-179.0)))
        assertEquals(179.5,across.section(.25,.75).first().gpsLongitude(),1e-8)
        assertEquals(-179.5,across.section(.25,.75).last().gpsLongitude(),1e-8)
    }

    @Test fun fullPassRepeatsButReverseMidwayAndParallelNeverFinish() {
        val tracker=matcher()
        var time=0L
        fun ride(points:List<RoutePoint>)=points.mapNotNull {time+=1000;tracker.update(it,time,5.0)}
        fun path(range:IntProgression,north:Double=0.0)=range.map {point(it.toDouble(),north)}
        assertTrue(ride(path(60..200 step 10)).isEmpty())
        assertTrue(ride(path(200 downTo 0 step 10)).isEmpty())
        assertEquals(1,ride(path(0..200 step 10)).size)
        assertTrue(ride(path(200 downTo 0 step 10)).isEmpty())
        assertEquals(1,ride(path(0..200 step 10)).size)
        tracker.reset()
        assertTrue(ride(path(0..200 step 10,22.0)).isEmpty())
        tracker.reset()
        assertTrue(ride(listOf(point(0.0),point(10.0),point(199.0))).isEmpty())
    }
    @Test fun estimationStaysSeparateAndRequiresContinuousWindows() {
        val model=RidePowerEstimate()
        fun add(i:Int,speed:Double,grade:Double)=estimateResistancePower(speed,grade,90.0,0.0,null,profile)!!.also {
            model.add(i*1000L,speed,grade,it,profile)
        }
        add(1,12.0,0.0);add(2,14.0,0.0)
        assertNull(model.short)
        val flat=add(3,16.0,0.0)
        assertTrue(model.instant!!>flat.steadyPowerWatts)
        for(i in 4..30) {
            val hill=add(i,19.0,4.0)
            assertEquals(hill.steadyPowerWatts,model.instant!!,1e-8)
        }
        assertNotNull(model.long)
        add(33,14.0,0.0);assertNull(model.short);assertNull(model.long)
        model.add(34000,null,null,null,null);assertNull(model.instant)
    }
    @Test fun calibrationNeedsTwoIndependentImprovingRides() {
        val scores=120 to listOf(40.0,35.0,21.0,26.0,30.0)
        assertEquals(.78,choosePowerFactor(List(3){scores}),0.0)
        assertEquals(.5,choosePowerFactor(List(4){scores}),0.0)
        assertEquals(.78,choosePowerFactor(List(3){scores}+(120 to listOf(34.0,29.0,28.0,23.0,31.0))),0.0)
    }
    @Test fun deviationRepeatsOnlyOnceAfterAnotherHundredMeters() {
        val s=CourseAnnouncements()
        fun at(m:Double,t:Long)=s.next("id",CourseProgress(CourseState.OFF_ROUTE,offRouteM=m,deviationFixMs=t),18.0,true,true)
        assertNotNull(at(44.0,0));assertNull(at(60.0,1000));assertNull(at(160.0,2000))
        assertNotNull(at(162.0,4000));assertNull(at(280.0,6000))
    }
    @Test fun commonCityQueriesFindProvincePacks() {
        assertEquals("四川", mapRegions.single {it.matchesPlace("成都市")}.name)
        for (term in listOf("浙江", "浙江省", "杭州", "杭州市"))
            assertEquals("浙江", mapRegions.single {it.matchesPlace(term)}.name)
    }
    @Test fun missingWindUsesStillAirAndMeasuredZeroKeepsPriority() {
        val profile = RiderPhysicsProfile()
        val model = RidePowerEstimate()
        val base = cyclingResistance(18.0, 5.0, null, null, null, profile, null, null)
        for (i in 1..3) model.add(i*1000L, 18.0, 5.0, base, profile)
        val live = Live(estimate3 = model.short)
        assertTrue(live.usingEstimatedPower)
        assertTrue(live.displayPower3s!! > 0)
        assertEquals(0, live.copy(power3s=0).displayPower3s)
        assertFalse(live.copy(power3s=0).usingEstimatedPower)
        assertNull(cyclingResistance(18.0, null, null, null, null, profile, null, null))
    }
    @Test fun onlyFreshZeroCadenceConfirmsCoastingWhileMoving() {
        val profile = RiderPhysicsProfile()
        val model = RidePowerEstimate()
        val base = cyclingResistance(18.0, 3.0, null, null, null, profile, null, null)
        model.add(1000,18.0,3.0,base,profile,cadenceRpm=0)
        assertEquals(0.0,model.instant!!,0.0)
        model.add(2000,18.0,3.0,base,profile)
        assertTrue(model.instant!! > 0.0)
        model.add(3000,18.0,3.0,base,profile,cadenceRpm=82)
        assertTrue(model.instant!! > 0.0)
        model.add(4000,null,null,null,profile,cadenceRpm=0)
        assertNull(model.instant)
    }

    @Test fun missingEstimateReasonTracksTheInputsThatActuallyFailed() {
        val model=RidePowerEstimate()
        val profile=RiderPhysicsProfile()
        model.add(1000,16.0,null,null,null)
        assertEquals("profile_missing",model.missingReason)
        model.add(2000,null,null,null,profile,missingSpeed="no_new_fix")
        assertEquals("no_new_fix",model.missingReason)
        model.add(3000,2.7,null,null,profile)
        assertEquals("too_slow",model.missingReason)
        model.add(4000,18.0,null,null,profile,missingGrade="vertical_accuracy_poor")
        assertEquals("vertical_accuracy_poor",model.missingReason)
        for (n in 5..7) model.add(n*1000L,0.0,null,null,profile)
        assertNull(model.missingReason)
        assertEquals(0.0,model.short!!,0.0)
        assertNull(model.long)
        val live=Live(state="recording",preferPowerEstimate=true,estimate3=model.short,
            grade=0.0,recordedSpeedKmh=18.0)
        assertEquals("正在累计 30 秒",live.estimateNote(30))
        assertEquals("等待附近风况",live.resistanceNote)
        assertEquals("模型估算",live.powerNote)
        assertEquals("骑行已暂停",live.copy(state="autoPaused",estimate3=null).powerNote)
        assertEquals("高度精度不足",live.copy(heightMissing="vertical_accuracy_poor").ascentNote)
        assertEquals("",live.copy(hasClimbData=true,heightMissing="vertical_accuracy_poor").ascentNote)
    }
    @Test fun stationaryExternalWorkCanBeZeroBeforeSlopeIsAvailable() {
        val profile=RiderPhysicsProfile()
        val model=RidePowerEstimate()
        for(i in 1..3)model.add(i*1000L,0.0,null,null,profile)
        assertEquals(0.0,model.short!!,0.0)
        model.add(4000,null,null,null,profile)
        assertNull(model.short)
        model.add(5000,5.0,null,null,profile)
        assertNull(model.instant)
    }
    @Test fun individualSensorStampsSurviveRecordingSlotJitter() {
        assertEquals(100_920L,observationOnRideClock(101_000,16_000,15_920))
        assertEquals(100_905L,observationOnRideClock(101_000,16_000,15_905))
        assertNull(observationOnRideClock(101_000,16_000,16_100))
        assertNull(observationOnRideClock(101_000,16_000,null))
    }
}
