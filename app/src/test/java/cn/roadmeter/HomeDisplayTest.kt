package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class HomeDisplayTest {
    @Test fun recordingGetsHalfSecondFixesAndPreviewKeepsItsOwnCadence() {
        assertEquals(LocationCapturePolicy(500,true,5000),locationCapturePolicy(full=false,rideState="recording"))
        assertEquals(LocationCapturePolicy(500,true,5000),locationCapturePolicy(full=true,rideState="recording"))
        assertEquals(LocationCapturePolicy(1000,true,5000),locationCapturePolicy(full=true))
        assertEquals(LocationCapturePolicy(10000,false,20000),locationCapturePolicy(full=false))
    }

    @Test fun trafficLightsKeepTheReceiverRunningUntilTheRiderChoosesManualPause() {
        val ride = locationCapturePolicy(true, "recording")
        val manual = locationCapturePolicy(true, "paused")
        assertEquals(1000L, manual.intervalMs)
        assertEquals(ride, locationCapturePolicy(true, "autoPaused"))
        assertEquals(ride, locationCapturePolicy(false, "autoPaused"))
        assertEquals(listOf(500L, 500L, 500L, 500L, 1000L, 500L),
            listOf("recording", "autoPaused", "recording", "autoPaused", "paused", "recording")
                .map { locationCapturePolicy(true, it).intervalMs })
    }

    private val zone=ZoneId.of("Asia/Shanghai")
    private val now=Instant.parse("2026-11-15T18:00:00Z").toEpochMilli()
    private fun key(live:Live,at:Long=now,powerStatus:String="接收中")=
        homeDisplayKey(live,"4iiii",powerStatus,"COROS","接收中",at,zone)

    @Test fun nonHomeSensorChangesDoNotInvalidateHomeButReadingsAndConnectionDo() {
        val baseline=Live(power=0,hr=88,pressureHpa=1000.0)
        assertEquals(key(baseline),key(baseline.copy(pressureHpa=1000.01,elapsedSec=900,
            altitudeM=80.0,grade=1.2,recentPowerSeries=listOf(200,250,null))))
        assertNotEquals(key(baseline),key(baseline.copy(power=null)))
        assertNotEquals(key(baseline),key(baseline.copy(power=123)))
        assertNotEquals(key(baseline),key(baseline.copy(hr=90)))
        assertNotEquals(key(baseline),key(baseline,powerStatus="暂未连接 · 点按重试"))
        assertNotEquals(key(baseline),key(baseline.copy(gps=GpsSignal.Searching)))
        assertEquals(key(baseline.copy(gps=gnssFixSignal(3.1f))),key(baseline.copy(gps=gnssFixSignal(3.2f))))
    }

    @Test fun batteryChangesRefreshHomeEvenWhenSensorReadingsStayStill() {
        val initial = Live(power=0,hr=88)
        val paired = initial.copy(powerBatteryPercent=100,heartBatteryPercent=20)
        assertNotEquals(key(initial), key(paired))
        assertNotEquals(key(paired), key(paired.copy(heartBatteryPercent=19)))
        assertNotEquals(key(paired), key(paired.copy(powerBatteryPercent=0)))
        assertNotEquals(key(paired.copy(powerBatteryPercent=0)), key(paired.copy(powerBatteryPercent=null)))
        assertEquals(key(initial).weatherDisplay(), key(paired).weatherDisplay())
    }

    @Test fun weatherDisplayIgnoresSensorsAndHourlyDataButNotPlaceOrVisibleForecast() {
        val hour=WeatherHour(now,19.0,1010.0,2.0,45.0,2)
        val weather=WeatherSnapshot(30.2,120.1,now,hour,listOf(hour),placeLabel="杭州")
        val live=Live(weather=weather,weatherStatus="附近天气预报",power=100)
        assertEquals(key(live).weatherDisplay(),key(live.copy(power=200,hr=100)).weatherDisplay())
        assertEquals(key(live),key(live.copy(weather=weather.copy(hourly=listOf(hour.copy(timeMs=now+3600000))))))
        assertNotEquals(key(live),key(live.copy(weather=weather.copy(placeLabel="北山街道"))))
        assertNotEquals(key(live),key(live.copy(weather=weather.copy(current=hour.copy(windSpeedMps=3.0)))))
        assertNotEquals(key(live),key(live.copy(weatherStatus="缓存天气")))
        assertNotEquals(key(live).weatherDisplay(),key(live.copy(weather=weather.copy(source="和风天气"))).weatherDisplay())
        assertEquals("今日额度将用完",key(live.copy(weatherQuotaNotice="今日额度将用完")).weatherDisplay().weatherQuotaNotice)
    }

    @Test fun millisecondTicksDoNotInvalidateCalendarButLocalMidnightDoes() {
        val before=Instant.parse("2026-11-15T15:59:59Z").toEpochMilli()
        assertEquals(key(Live(),before),key(Live(),before+500))
        assertNotEquals(key(Live(),before),key(Live(),before+1000))
    }

    @Test fun weatherAgeFormatBoundaryStillRefreshesWithoutNewForecast() {
        val hour=WeatherHour(now-86_400_000,19.0,1010.0,2.0,45.0,2)
        val live=Live(weather=WeatherSnapshot(30.2,120.1,now-86_400_000,hour,listOf(hour)))
        assertFalse(key(live).weatherOlderThanDay)
        assertTrue(key(live,now+1).weatherOlderThanDay)
    }

    @Test fun lastWeatherLabelUsesForecastTimeAndDisappearsWhenCurrentAgain() {
        val observed=now-20*60_000
        val hour=WeatherHour(observed,18.0,null,null,null,1)
        val snapshot=WeatherSnapshot(30.2,120.1,now,hour,emptyList())
        assertEquals(observed,key(Live(weather=snapshot)).weatherDisplay().lastWeatherTime)
        assertNull(key(Live(weather=snapshot,weatherApplicable=true)).weatherDisplay().lastWeatherTime)
    }

    @Test fun weatherDiagnosticsDistinguishTransportAndBadForecastData() {
        assertEquals("dns",weatherFailureCode(java.net.UnknownHostException()))
        assertEquals("tls",weatherFailureCode(javax.net.ssl.SSLException("handshake")))
        assertEquals("response_timeout",weatherFailureCode(java.net.SocketTimeoutException()))
        assertEquals("invalid_response",weatherFailureCode(IllegalArgumentException("units")))
    }
}
