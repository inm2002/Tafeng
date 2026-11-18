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
}
