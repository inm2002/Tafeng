package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

/** Real production CSV helpers only; these JVM tests never instantiate Android's JSONObject. */
class DiagnosticCsvTest {
    @Test fun cellsPreserveNullZeroUnicodeAndEscapeCommaQuotesAndMultiline() {
        assertEquals(",0,0.0,\"a,b\",\"say \"\"go\"\"\",\"line1\r\nline2\",西湖🚴,true",
            csvRow(listOf(null,0,0.0,"a,b","say \"go\"","line1\r\nline2","西湖🚴",true)))
        assertEquals("",csvRow(emptyList()))
        assertEquals(",",csvRow(listOf(null,null)))
        assertEquals("\"\"\"\"",csvRow(listOf("\"")))
    }

    @Test fun fullSampleFollowsTheDocumentedHeaderAndKeepsNegativeHeadwindAndZeroPower() {
        val sample=Sample(1001,2,3.25,4.5,5.25,6.0,0,8,9,30.5,120.5,2,
            1003.0,20.5,1005.0,3.5,359.0,3,1000,90.0,-2.5,0.0,"和风天气","阴",31.5,12.0,950,990,990,5.0)
        assertEquals("1001,2,3.25,4.5,5.25,6.0,0,8,9,30.5,120.5,2,1003.0,20.5,1005.0,3.5,359.0,1000,3,90.0,-2.5,0.0,和风天气,阴,31.5,12.0,950,990,990,5.0",
            sampleCsv(sample,true))
        assertEquals("1001,2,3.25,4.5,5.25,6.0,0,8,9,,,2,1003.0,20.5,1005.0,3.5,359.0,1000,3,90.0,-2.5,0.0,和风天气,阴,31.5,12.0,950,990,990,5.0",
            sampleCsv(sample,false))
        val header=sampleHeader.split(',')
        assertEquals(30,header.size)
        assertEquals(listOf("latitude","longitude"),header.subList(9,11))
        assertEquals("weather_time_ms",header[17])
        assertEquals("weather_code",header[18])
        assertEquals("estimated_power_w",header[21])
        assertEquals("weather_source",header[22])
        assertEquals("cycling_estimate_w",header[24])
        assertEquals("cumulative_ascent_m",header[25])
        assertEquals("horizontal_accuracy_m",header.last())
        val unmapped=sampleCsv(sample.copy(weatherCode=null,weatherText="沙尘暴"),true).split(',')
        assertEquals("",unmapped[18]);assertEquals("沙尘暴",unmapped[23])
    }

    @Test fun missingFieldsRemainEmptyRatherThanZeroWithTrailingColumnsIntact() {
        val missing=Sample(1000,1,0.0,null,null,null,null,null,null,null,null,1)
        val cells=sampleCsv(missing,true).split(',')
        assertEquals(30,cells.size)
        assertEquals("0.0",cells[2])
        for(index in listOf(3,4,5,6,7,8,9,10,12,13,14,15,16,17,18,19,20,21,22,23,24,25,26,27,28,29)) assertEquals("",cells[index])
        val measuredZero=sampleCsv(missing.copy(power=0,cadence=0,pressureHpa=0.0,estimatedPowerW=0.0),true).split(',')
        assertEquals("0",measuredZero[6]);assertEquals("0",measuredZero[7])
        assertEquals("0.0",measuredZero[12]);assertEquals("0.0",measuredZero[21])
    }
}
