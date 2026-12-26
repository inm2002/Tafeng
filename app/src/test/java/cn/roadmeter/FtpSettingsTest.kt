package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class FtpSettingsTest {
    @Test fun blankOrInvalidNumbersAreNeverAClearOperation() {
        for(text in listOf("", "0", "2501", "-8", "1.2", "n/a")) {
            assertNull(ftpInputResult(text,false))
            assertNull(ftpInputResult(text,true))
        }
        assertEquals(2500,ftpInputResult("2500",false))
        assertEquals(190,ftpInputResult("200",true))
    }

    @Test fun wattsAlwaysLandInTheSameZoneAsTheRideAndHistory() {
        for(ftp in listOf(1,3,56,180,201,245,250,321,2500)) {
            val zones=zoneNames.indices.map {ftpZoneWatts(ftp,it)}
            for(watts in 0..(ftp*2)) {
                val zone=powerZone(100.0*watts/ftp)
                assertTrue(watts in zones[zone-1])
                assertEquals(1,zones.count { watts in it })
            }
        }
    }

    @Test fun exactAndFractionalThresholdsRoundDownOnlyAtTheUpperEnd() {
        assertEquals(0..110,ftpZoneWatts(200,0))
        assertEquals(111..150,ftpZoneWatts(200,1))
        assertEquals(151..180,ftpZoneWatts(201,2))
        assertEquals(302..Int.MAX_VALUE,ftpZoneWatts(201,6))
    }
}
