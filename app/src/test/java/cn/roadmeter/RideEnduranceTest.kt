package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class RideEnduranceTest {
    private fun samples(minutes:Int, start:Int=80, perPoint:Int=10, screen:Boolean=true) =
        (0..minutes).map { i -> BatterySample(i*60_000L,i*60_000L,i*60_000L,"main",
            start-i/perPoint,28.0,false,false,screen,false) }
    private fun forecast(data: List<BatterySample>,past:List<BatterySummary> = emptyList()) =
        phoneEndurance(data.lastOrNull(),summarizeBattery(data),past)
    private val history=listOf(summarizeBattery(samples(55)),summarizeBattery(samples(60)))

    @Test fun recentRunAlwaysWinsAndUsesQuarterHourPrecision() {
        val full=samples(60)
        assertEquals(PhoneEndurance(735,false),forecast(full))
        assertEquals(PhoneEndurance(255,false),forecast(samples(60, start=63,perPoint=5),history))
        val low=forecast(samples(60,start=13,perPoint=5))
        assertEquals("不足 15 分钟",low?.durationLabel)
        assertEquals(FinishMargin.SHORT,low?.margin(45))
        assertEquals(FinishMargin.TIGHT,low?.margin(4))
        assertEquals(FinishMargin.TIGHT,PhoneEndurance(60,false).margin(65))
    }

    @Test fun requireStableHistoryWithEnoughSimilarScreenTime() {
        assertNull(forecast(samples(4),history))
        assertNull(forecast(samples(10),history.take(1)))
        assertNull(forecast(samples(10,screen=false),history))
        assertNull(forecast(samples(10),history+summarizeBattery(samples(60,perPoint=3))))
        assertNull(forecast(samples(10),List(2){summarizeBattery(samples(30))}))
        assertTrue(forecast(samples(10),history)?.fromHistory==true)
    }

    @Test fun chargerOrDiscontinuityInvalidatesExtrapolation() {
        val data=samples(40)
        for(point in listOf(data.last().copy(plugged=true),data.last().copy(charging=true),
            data.last().copy(session="boot"),data.last().copy(levelPercent=44),data.last().copy(levelPercent=null))) {
            assertNull(forecast(data.dropLast(1)+point,history))
        }
        assertNull(forecast(samples(10,perPoint=2),history))
        assertNull(forecast(emptyList(),history))
    }

    @Test fun marginsAndHistoricalLabelsStayConservative() {
        val twoHours=PhoneEndurance(120,false)
        assertEquals("约 2 小时",twoHours.durationLabel)
        assertNull(twoHours.margin(null))
        assertEquals(FinishMargin.SHORT,twoHours.margin(135))
        assertEquals(FinishMargin.TIGHT,twoHours.margin(100))
        assertEquals(FinishMargin.ENOUGH,twoHours.margin(88))
    }
    @Test fun steadyGaugeMatrixAndSwitchFromHistoryToThisPhone() {
        // 45 independent one-hour traces. Each hour has an integral number of discharge steps.
        for (loss in listOf(3,4,5,6,8,10,12,15,20)) for (level in listOf(1,4,12,25,50)) {
            val data=samples(60).mapIndexed { i, sample -> sample.copy(levelPercent=level+loss-i*loss/60) }
            val expected=60*level/loss/15*15
            val estimate=forecast(data,history)
            assertEquals(PhoneEndurance(expected,false),estimate)
            assertEquals(FinishMargin.TIGHT,estimate?.margin(expected+1))
            assertEquals(FinishMargin.SHORT,estimate?.margin(expected+15))
            assertNull(forecast(data.dropLast(1)+data.last().copy(plugged=true),history))
        }
        val data=samples(60)
        assertTrue(forecast(data.take(30),history)?.fromHistory==true)
        assertTrue(forecast(data.take(31),history)?.fromHistory==false)
    }
}
