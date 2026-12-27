package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class RidePreparationTest {
    private fun gps(age:Long=0,accuracy:Float?=8f,mock:Boolean=false,rejection:String?=null,access:GpsAccess=GpsAccess.READY)=
        GnssDetail(access,10_000,GnssFixInfo(10_000-age,30.0,120.0,accuracy,null,mock,rejection),null,null,null,true)

    @Test fun courseStartHintUsesApproximateStraightLineDistanceOnlyWithReliableGps() {
        val start=RoutePoint(30.0,120.0)
        assertEquals("已在起点附近",courseStartHint(gps(),start))
        assertEquals("已在起点附近",courseStartHint(gps(),RoutePoint(30.0004,120.0)))
        assertEquals("直线距起点约 110 m",courseStartHint(gps(),RoutePoint(30.001,120.0)))
        assertEquals("直线距起点约 "+courseDistanceLabel(1110.0),courseStartHint(gps(),RoutePoint(30.01,120.0)))
        for(fix in listOf(gps(age=5001),gps(accuracy=26f),gps(mock=true),gps(rejection="精度不足"),
            gps(access=GpsAccess.DISABLED),gps().copy(fix=null)))assertNull(courseStartHint(fix,start))
    }

    @Test fun unpairedSensorsAreOptionalAndZeroPowerIsReady() {
        assertTrue(rideReadiness(gps(),false,false,null,null).ready)
        val zero=rideReadiness(gps(),true,true,0,75)
        assertTrue(zero.ready)
        assertFalse(zero.pendingSensors)
    }

    @Test fun selectedSensorsRequireFreshReportedValues() {
        val missing=rideReadiness(gps(),true,true,null,0)
        assertTrue(missing.gpsReady)
        assertFalse(missing.ready)
        assertTrue(missing.pendingSensors)
        assertFalse(rideReadiness(gps(),false,true,null,null).ready)
    }

    @Test fun staleRejectedMockAndUnknownAccuracyCannotClaimGpsReady() {
        for(fix in listOf(gps(age=5001),gps(age=-1),gps(accuracy=null),gps(accuracy=Float.NaN),
            gps(accuracy=26f),gps(accuracy=-1f),gps(mock=true),gps(rejection="过滤定位跳点"),gps(access=GpsAccess.DISABLED))) {
            assertFalse(rideReadiness(fix,false,false,null,null).gpsReady)
        }
        assertTrue(rideReadiness(gps(age=5000,accuracy=25f),false,false,null,null).gpsReady)
    }

    @Test fun deniedDisabledAndSearchingHaveDistinctHonestInstructions() {
        assertEquals("需要精确位置权限",preparationGpsTitle(gps(access=GpsAccess.NO_PERMISSION),false))
        assertEquals("手机定位已关闭",preparationGpsTitle(gps(access=GpsAccess.DISABLED),false))
        assertEquals("正在寻找卫星",preparationGpsTitle(gps(age=6000),false))
        assertEquals("当前为模拟定位",preparationGpsTitle(gps(mock=true),false))
        assertEquals("正在寻找卫星",preparationGpsTitle(gps(age=5001,mock=true),false))
        assertEquals("定位已就绪",preparationGpsTitle(gps(),true))
    }

    @Test fun plannedRideKeepsSensorDataVisibleWhileWaitingForNavigation() {
        val powerOnly=rideReadiness(gps(age=5500),true,true,0,0)
        val waiting=rideStart(true,GpsAccess.READY,powerOnly,hasCourse=true)
        assertEquals("使用传感器开始",waiting.label)
        val waitingHint = requireNotNull(waiting.hint)
        assertTrue(waitingHint.contains("功率"))
        assertFalse(waitingHint.contains("心率"))
        assertTrue(waitingHint.contains("导航"))
        assertFalse(waitingHint.contains("赛段"))
        val both=rideStart(true,GpsAccess.DISABLED,powerOnly.copy(heartReady=true),true,true)
        val bothHint = requireNotNull(both.hint)
        assertTrue(bothHint.contains("功率和心率"))
        assertTrue(bothHint.contains("当前无法使用导航和赛段计时"))
        val segment=rideStart(true,GpsAccess.READY,powerOnly.copy(powerReady=null),hasTarget=true)
        val segmentHint = requireNotNull(segment.hint)
        assertTrue(segmentHint.contains("赛段计时"))
        assertFalse(segmentHint.contains("导航"))
    }

    @Test fun permissionReturnCanChangeTheMainActionAndDoesNotTrustALeftoverFix() {
        val fresh=RideReadiness(true,null,true)
        assertEquals(StartAction.PERMISSION,rideStart(false,GpsAccess.NO_PERMISSION,fresh,true).action)
        val disabled=rideStart(true,GpsAccess.DISABLED,fresh,true)
        val disabledHint = requireNotNull(disabled.hint)
        assertTrue(disabledHint.contains("心率"))
        assertTrue(disabledHint.contains("当前无法"))
        assertFalse(disabledHint.contains("定位后"))
        val ready=rideStart(true,GpsAccess.READY,fresh,true)
        assertEquals("开始骑行",ready.label)
        assertNull(ready.hint)
        assertNull(rideStart(true,GpsAccess.READY,RideReadiness(true,null,null)).hint)
        val pending = rideStart(true,GpsAccess.READY,fresh.copy(powerReady=false))
        val pendingHint = requireNotNull(pending.hint)
        assertTrue(pendingHint.contains("心率"))
        assertFalse(pendingHint.contains("功率"))
    }

    @Test fun unpairedLeftoverReadingsNeverPromiseSensorRecording() {
        val unpaired=rideReadiness(gps(access=GpsAccess.NO_PERMISSION),false,false,180,83)
        assertNull(unpaired.reportingSensors)
        assertEquals("仅计时",rideStart(true,GpsAccess.NO_PERMISSION,unpaired,true).label)
        assertEquals(StartAction.PERMISSION,rideStart(true,GpsAccess.NO_PERMISSION,unpaired,
            firstLocationRequest=true).action)
        assertEquals("使用传感器开始",rideStart(true,GpsAccess.NO_PERMISSION,unpaired.copy(heartReady=true),
            firstLocationRequest=true).label)
    }

    @Test fun startActionDescribesTheAvailableRecordingPath() {
        val searching = RideReadiness(false, null, null)
        assertEquals(StartAction.PERMISSION,rideStart(false,GpsAccess.NO_PERMISSION,searching).action)
        assertEquals("先开始计时", rideStart(true,GpsAccess.READY,searching).label)
        assertEquals("使用传感器开始",rideStart(true,GpsAccess.READY,searching.copy(powerReady=true)).label)
        assertEquals("开始骑行",rideStart(true,GpsAccess.READY,searching.copy(gpsReady=true)).label)
    }

    @Test fun disabledGpsOffersSettingsUnlessAnIndependentRecordingPathExists() {
        val empty=RideReadiness(false,null,null)
        assertEquals(StartAction.LOCATION_SETTINGS,rideStart(false,GpsAccess.DISABLED,empty).action)
        assertEquals(StartAction.DEVICES,rideStart(false,GpsAccess.NO_PROVIDER,empty).action)
        assertEquals("仅计时",rideStart(true,GpsAccess.DISABLED,empty).label)
        assertEquals("使用传感器开始",rideStart(true,GpsAccess.NO_PERMISSION,empty.copy(heartReady=true)).label)
        for(access in GpsAccess.entries) {
            assertNotEquals(StartAction.RECORD,rideStart(false,access,empty.copy(gpsReady=true)).action)
            assertEquals(StartAction.RECORD,rideStart(true,access,empty).action)
        }
    }

    @Test fun dashboardAndNotificationCanKeepAutomaticPauseUntilManuallyResumed() {
        assertEquals(RidePauseAction.KeepPaused, RidePauseAction.forState("autoPaused"))
        assertEquals(RidePauseAction.Resume, RidePauseAction.forState("paused"))
        assertEquals(RidePauseAction.Resume, RidePauseAction.forState("recovery"))
        assertEquals(RidePauseAction.Pause, RidePauseAction.forState("recording"))
    }
}
