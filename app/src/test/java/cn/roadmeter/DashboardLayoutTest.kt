package cn.roadmeter

import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test

class DashboardLayoutTest {
    @Test fun previewUsesTheSamePowerSourceAndZonesAsTheRide() {
        val sensors = DashboardEquipment(powerMeter = true, heartRate = true, canEstimate = true)
        val measured = dashboardExample(sensors)
        assertNotNull(measured.measuredFtpPercent(250))
        assertEquals(measured.power3s, measured.displayPower3s)
        val model = dashboardExample(sensors.copy(powerMeter = false))
        assertTrue(model.usingEstimatedPower)
        assertNull(model.measuredFtpPercent(250))
        assertNull(model.rideAvgPower)
        assertEquals(model.estimate3, model.recentEstimateSeries.last())
        assertTrue(model.recentPowerSeries.isEmpty())
        assertEquals(threeSecondPowerEstimateLabel, model.power3sLabel)
        val phone = dashboardExample(DashboardEquipment(false, false, false))
        assertNull(phone.displayPower3s)
        assertTrue(phone.recentEstimateSeries.isEmpty())
    }

    @Test fun trainingDependsOnPowerSourcesEvenWithAHeartRateStrap() {
        for(heart in listOf(false,true)) {
            val equipment=DashboardEquipment(false,heart,false)
            assertTrue(equipment.lapTraining)
            assertEquals(heart,equipment.hasMapSensors)
            assertFalse(equipment.copy(powerMeter=true).lapTraining)
            assertFalse(equipment.copy(canEstimate=true).lapTraining)
        }
    }

    @Test fun shortLapUsesMillisecondsAcrossClockBoundaries() {
        val lap=Live(lapMovingSec=9,lapMovingMs=9500,lapDistanceM=47.5)
        assertEquals(18.0,lap.lapAverageKmh!!,.001)
        assertNull(lap.copy(lapMovingMs=980,lapMovingSec=1).lapAverageKmh)
        assertNull(lap.copy(lapMovingMs=2000,lapDistanceM=21.6).lapAverageKmh)
        assertEquals(18.0,lap.copy(lapMovingMs=5000,lapDistanceM=25.0).lapAverageKmh!!,.001)
    }

    @Test fun lapAverageUsesOnlyActiveLapSecondsAndNeverInventsDistance() {
        val live=Live(lapDistanceM=300.0,lapMovingSec=60,movingSec=720,elapsedSec=900,speedMax=28.5)
        assertEquals(18.0,live.lapAverageKmh!!,.001)
        assertEquals(18.0,live.copy(state="paused",elapsedSec=1020).lapAverageKmh!!,.001)
        assertNull(live.copy(lapMovingSec=0).lapAverageKmh)
        assertNull(live.copy(lapDistanceM=0.0).lapAverageKmh)
    }

    @Test fun gridLayoutUsesSavedDevicesNotLatestReadings() {
        for(power in listOf(false,true)) for(heart in listOf(false,true)) {
            val fields=recommendedDashboardFields(power,heart)
            assertEquals(6,fields.distinct().size)
            assertEquals(heart,"hr" in fields)
            assertEquals(power,"cadence" in fields)
            assertEquals(fields,normalizedDashboardFields(fields.joinToString(",")))
        }
        assertEquals(defaultDashboardFields,recommendedDashboardFields(true,true))
    }

    @Test fun automaticSecondaryUsesReadingsEvenIfThePairedMeterIsUnavailable() {
        val meter = DashboardEquipment(powerMeter = true, heartRate = false, canEstimate = false)
        val live = Live(rideAvgSpeedKmh = 22.5)
        val auto = OverviewSecondary.Auto
        assertFalse(auto.showsAverage(meter)) // Preview illustrates a working meter.
        assertTrue(auto.showsAverage(meter, live))
        assertTrue(auto.showsAverage(meter.copy(canEstimate = true), live))
        assertFalse(auto.showsAverage(meter, live.copy(power3s = 0)))
        assertFalse(auto.showsAverage(meter, live.copy(estimate3 = 150.0)))
        assertFalse(auto.showsAverage(meter, live.copy(estimate3 = 0.0)))
        assertFalse(auto.showsAverage(meter, Live())) // Keep the waiting-for-power label.
        assertTrue(auto.showsAverage(meter.copy(powerMeter = false), Live()))
    }

    @Test fun manualSecondaryNeverChangesWithIncomingReadings() {
        val equipment = DashboardEquipment(powerMeter = true, heartRate = false, canEstimate = true)
        for (live in listOf(Live(), Live(power3s = 100), Live(rideAvgSpeedKmh = 17.0))) {
            assertTrue(OverviewSecondary.Average.showsAverage(equipment, live))
            assertFalse(OverviewSecondary.Power.showsAverage(equipment, live))
        }
    }

    @Test fun powerEstimatesDoNotCreateFtpZonesAndCoastingIsStillMeasured() {
        val absent=Live(estimate3=160.0,preferPowerEstimate=true)
        assertEquals(160,absent.displayPower3s)
        assertNull(absent.measuredFtpPercent(200))
        val measured=absent.copy(power3s=160)
        assertEquals(80.0,measured.measuredFtpPercent(200)!!,.001)
        assertNull(measured.measuredFtpPercent(0))
        assertEquals(0.0,measured.copy(power3s=0).measuredFtpPercent(200)!!,.001)
    }
    @Test fun previewAndLiveUseTheStoredPageOrderAndOnlyOverviewChangesSize() {
        assertEquals(listOf("总览", "训练", "爬坡", "地图"), dashboardPageNames)
        assertEquals(listOf(4, 6, 6, 6), DashboardPage.entries.map { it.readoutCount(4) })
        assertEquals(listOf(6, 6, 6, 6), DashboardPage.entries.map { it.readoutCount(6) })
        assertEquals(3, DashboardPage.Map.ordinal)
    }

    @Test fun tallSixCellGridUsesWiderCellsWhenAThirdRowFits() {
        assertEquals(2, rideReadoutColumns(6,false,370.dp,410.dp,1f))
        assertEquals(3, rideReadoutColumns(6,false,370.dp,230.dp,1f))
        assertEquals(2, rideReadoutColumns(4,false,370.dp,410.dp,1f))
        assertEquals(2, rideReadoutColumns(6,true,370.dp,230.dp,1f))
        assertEquals(2, rideReadoutColumns(6,false,370.dp,400.dp,1.3f))
    }

    @Test fun landscapeAt360DpFitsAllRowsWithPausedControls() {
        for(scale in listOf(1f,1.15f,1.3f)) {
            val available=360.dp-48.dp-(36f+20f*scale).dp-8.dp
            val normal=rideDataMinimumHeight(752.dp,scale,true,6)
            val instrument=(60f+138f*scale).dp
            assertEquals(available,normal-rideDataCollapse(normal,available,instrument,scale,true))
            assertEquals(0.dp,rideDataCollapse(normal,360.dp,instrument,scale,true))
            assertEquals(instrument,normal-rideDataCollapse(normal,140.dp,instrument,scale,true))
        }
    }

    @Test fun duplicateLapAndAverageNotesDisappearOnlyWhenAnotherCellAlreadyShowsTheReading() {
        val live=Live(speedKmh=31.4,rideAvgSpeedKmh=28.9,lapNumber=2,lapDistanceM=6320.0,distanceM=28650.0)
        val bare=DashboardEquipment(false,false,false)
        val climb=rideReadoutFields(live,DashboardPage.Climb.ordinal,emptyList(),bare)
        assertEquals("28.9",climb.single { it.name=="平均速度" }.value)
        assertNull(climb.single { it.name=="速度" }.note)
        assertEquals("6.32",climb.single { it.name=="本圈距离" }.value)
        assertNull(climb.single { it.name=="骑行距离" }.note)
        val sensors=rideReadoutFields(live,DashboardPage.Climb.ordinal,emptyList(),DashboardEquipment(true,true,false))
        assertEquals("均速 28.9",sensors.single { it.name=="速度" }.note)
        assertEquals("本圈 6.32",sensors.single { it.name=="骑行距离" }.note)
        assertEquals("—",sensors.single { it.name=="3 秒功率" }.value)
        assertEquals("等待功率计",sensors.single { it.name=="3 秒功率" }.note)
        val training=rideReadoutFields(live,DashboardPage.Training.ordinal,emptyList(),bare)
        assertNull(training.single { it.name=="骑行距离" }.note)
    }

    @Test fun customOverviewPreservesOrderAndAvoidsFirstLapRepetition() {
        val live=Live(distanceM=28500.0,lapDistanceM=28500.0)
        val bare=DashboardEquipment(false,false,false)
        fun fields(l:Live,ids:List<String>)=rideReadoutFields(l,DashboardPage.Overview.ordinal,ids,bare)
        val ids=listOf("distance","lapTime","speedAvg","grade")
        assertEquals("",fields(live,ids).first().note)
        val split=live.copy(lapNumber=2,lapDistanceM=3450.0)
        assertEquals("本圈 3.45",fields(split,ids).first().note)
        val overview=fields(split,ids+"lapDistance")
        assertNull(overview.first().note)
        assertEquals("本圈距离",overview.last().name)
    }

    @Test fun sensorRecoveryAndFirstLapKeepTheSameHeaderWidthsAndNoteSlots() {
        val equipment=DashboardEquipment(true,true,true)
        fun climb(l:Live,configured:DashboardEquipment=equipment)=
            rideReadoutFields(l,DashboardPage.Climb.ordinal,emptyList(),configured)
        val relative=Live(estimate3=165.0,hasBarometer=true,altitudeSource="气压·相对高度")
        val measured=Live(power3s=208,hr=151,rideAvgHr=145.0,lapNumber=2,distanceM=9450.0,lapDistanceM=450.0,
            hasBarometer=true,altitudeSource="卫星·MSL")
        val before=climb(relative)
        val after=climb(measured)
        assertEquals(threeSecondPowerEstimateLabel,before.first().name)
        assertEquals("3 秒功率",after.first().name)
        assertEquals("相对高度",before.last().name)
        assertEquals("海拔",after.last().name)
        assertEquals(before.map { it.headerSample to it.unit },after.map { it.headerSample to it.unit })
        assertEquals(before.map { it.note!=null },after.map { it.note!=null })
        val simple=climb(measured.copy(hasBarometer=false),equipment.copy(canEstimate=false))
        assertEquals("3 秒功率",simple.first().headerSample)
        assertEquals("海拔",simple.last().headerSample)
    }

    @Test fun newOverviewUsesLargeCellsAndLegacyPreferencesRetainAllSix() {
        assertEquals(4, dashboardOverviewCount(0, false))
        assertEquals(6, dashboardOverviewCount(0, true))
        assertEquals(4, dashboardOverviewCount(4, true))
        assertEquals(6, dashboardOverviewCount(6, false))
    }

    @Test fun existingPreferencesKeepOrderAndFillInvalidSlots() {
        assertEquals(defaultDashboardFields, normalizedDashboardFields(null))
        assertEquals(listOf("powerMax", "distance", "hr", "cadence", "grade", "ascent"),
            normalizedDashboardFields("powerMax, invalid, distance, distance, hr"))
    }

    @Test fun choosingExistingFieldSwapsExactlyThoseTwoCells() {
        val old = defaultDashboardFields
        val updated = replaceDashboardField(old, 0, "ascent")
        assertEquals(listOf("ascent", "cadence", "grade", "distance", "hr", "altitude"), updated)
        assertEquals(defaultDashboardFields, old)
        assertEquals(6, updated.distinct().size)
    }

    @Test fun replacingWithNewFieldPreservesOtherFiveCellsAndAllChoicesRoundTrip() {
        for (id in dashboardMetricNames.keys) {
            val next = replaceDashboardField(defaultDashboardFields, 3, id)
            assertEquals(id, next[3])
            assertEquals(next, normalizedDashboardFields(next.joinToString(",")))
            assertEquals(6, next.distinct().size)
        }
        assertEquals(defaultDashboardFields, replaceDashboardField(defaultDashboardFields, -1, "hr"))
        assertEquals(defaultDashboardFields, replaceDashboardField(defaultDashboardFields, 0, "removed-field"))
    }
}
