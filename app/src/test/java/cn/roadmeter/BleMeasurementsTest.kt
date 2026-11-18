package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class BleMeasurementsTest {
    private fun bytes(vararg x: Int) = x.map(Int::toByte).toByteArray()

    @Test fun powerFlagsLocateCrankAndCheckTruncation() {
        // Balance, torque, wheel, crank and accumulated energy.
        val frame = bytes(0x35, 0x08, 0xe1, 0, 88, 10, 0, 1, 2, 3, 4, 5, 6, 255, 255, 0, 252, 10, 0)
        assertEquals(BleMeasurements.Power(225, 65535, 64512), BleMeasurements.power(frame))
        assertNull(BleMeasurements.power(frame.copyOf(frame.size - 1)))
        assertEquals(BleMeasurements.Power(0, null, null), BleMeasurements.power(bytes(0, 0, 0, 0)))
        assertEquals(-15, BleMeasurements.power(bytes(0, 0, 241, 255))?.watts)
    }

    @Test fun heartFormatsAndContact() {
        assertEquals(150, BleMeasurements.heart(bytes(0, 150)))
        assertEquals(270, BleMeasurements.heart(bytes(1, 14, 1)))
        assertEquals(165, BleMeasurements.heart(bytes(0x1e, 165, 2, 0, 0, 3)))
        assertNull(BleMeasurements.heart(bytes(4, 165)))
        assertNull(BleMeasurements.heart(bytes(1, 12)))
        assertNull(BleMeasurements.heart(bytes(16, 150, 1)))
    }

    @Test fun wrapsRepeatsCoastingAndReconnect() {
        val cadence = CrankCadence()
        assertNull(cadence.onPacket(65535, 65024, 10))
        assertEquals(60, cadence.onPacket(0, 512, 1010))
        assertEquals(60, cadence.onPacket(0, 512, 1910))
        assertEquals(0, cadence.onPacket(0, 512, 5110))
        assertNull(cadence.onPacket(12, 1000, 41010))
        cadence.reset()
        assertNull(cadence.onPacket(0, 120, 42010))
    }
}
