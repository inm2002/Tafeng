package cn.roadmeter

import org.junit.Assert.assertEquals
import org.junit.Test

class RideGridTypographyTest {
    @Test fun integersReserveThreeDigitsAndKeepSignAndOverflow() {
        assertEquals("888", gridNumeralSample("7"))
        assertEquals("888", gridNumeralSample("152"))
        assertEquals("-888", gridNumeralSample("-5"))
        assertEquals("8888", gridNumeralSample("1024"))
    }

    @Test fun decimalSamplesKeepSignAndPrecisionAndAllowLongRides() {
        assertEquals("88.88", gridNumeralSample("0.03"))
        assertEquals(gridNumeralSample("28.65"), gridNumeralSample("99.99"))
        assertEquals("888.88", gridNumeralSample("199.99"))
        assertEquals("+88.8", gridNumeralSample("+3.6"))
        assertEquals("-88.8", gridNumeralSample("-12.5"))
        assertEquals("8888.8", gridNumeralSample("1013.2"))
    }

    @Test fun timersAndPlaceholdersKeepTheirActualFormat() {
        assertEquals("88:88", gridNumeralSample("09:42"))
        assertEquals("8:88:88", gridNumeralSample("1:05:00"))
        assertEquals("88:88:88", gridNumeralSample("12:59:01"))
        assertEquals("—", gridNumeralSample("—"))
    }

    @Test fun timerRolloverAndCenturyRideOnlyResizeTheirOwnCells() {
        fun sizes(vararg values:String) = gridNumeralSizes(values.map(::gridNumeralSample)) { sample,size ->
            sample.length*size<=400
        }
        val before=sizes("59:59","99.99","152","31.4")
        val after=sizes("1:00:00","100.00","151","31.2")
        assertEquals(listOf(80,80,80,80),before)
        assertEquals(listOf(57,66,80,80),after)
        assertEquals(listOf(50,80,80,80),sizes("10:00:00","—","—","-5.7"))
    }

    @Test fun largestAcceptedSizeIsUsedWithAnIndependentHeightConstraint() {
        val measurements=mutableSetOf<String>()
        val sizes=gridNumeralSizes(listOf("888","888","88.88","88:88:88")) { sample,size ->
            measurements.add(sample)
            size<=40 && sample.length*size<=280
        }
        assertEquals(listOf(40,40,40,35),sizes)
        assertEquals(setOf("888","88.88","88:88:88"),measurements)
    }
}
