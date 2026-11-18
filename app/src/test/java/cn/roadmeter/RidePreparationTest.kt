package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class RidePreparationTest {
    private fun gps(age:Long=0,accuracy:Float?=8f,mock:Boolean=false,rejection:String?=null,access:GpsAccess=GpsAccess.READY)=
        GnssDetail(access,10_000,GnssFixInfo(10_000-age,30.0,120.0,accuracy,null,mock,rejection),null,null,null,true)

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
        assertEquals("定位已就绪",preparationGpsTitle(gps(),true))
    }

    @Test fun startActionDescribesTheAvailableRecordingPath() {
        val searching = RideReadiness(false, null, null)
        assertEquals("允许精确位置", preparationStartLabel(false, searching))
        assertEquals("先开始计时", preparationStartLabel(true, searching))
        assertEquals("使用传感器开始", preparationStartLabel(true, searching.copy(powerReady=true)))
        assertEquals("开始骑行", preparationStartLabel(true, searching.copy(gpsReady=true)))
    }

    @Test fun dashboardAndNotificationCanKeepAutomaticPauseUntilManuallyResumed() {
        assertEquals(RidePauseAction.KeepPaused, RidePauseAction.forState("autoPaused"))
        assertEquals(RidePauseAction.Resume, RidePauseAction.forState("paused"))
        assertEquals(RidePauseAction.Resume, RidePauseAction.forState("recovery"))
        assertEquals(RidePauseAction.Pause, RidePauseAction.forState("recording"))
    }
}
