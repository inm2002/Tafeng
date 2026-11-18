package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class ComparisonTraceWindowTest {
    private fun row(sec:Int,watts:Int?,segment:Int=1)=
        Sample(sec*1000L,sec.toLong(),sec.toDouble(),null,null,null,watts,null,null,null,null,segment)

    @Test fun sliceKeepsDuplicateBoundarySecondsAndExactTraceStatistics() {
        val rows=listOf(row(0,90),row(1,700),row(1,200),row(2,0),row(3,null),row(4,1200),row(5,300))
        val sliced=comparisonSampleWindow(rows,1,4)
        assertEquals(listOf(1L,1L,2L,3L,4L),sliced.map {it.elapsedSec})
        assertEquals(trainingTrace(rows,TrainingMetric.POWER,1,4),trainingTrace(sliced,TrainingMetric.POWER,1,4))
        assertEquals(1200.0,trainingTrace(sliced,TrainingMetric.POWER,1,4).high,0.0)
    }

    @Test fun gapsAndRecordingSegmentsStaySeparateAfterClipping() {
        val rows=listOf(row(10,200),row(11,0),row(12,null),row(13,900),row(15,250),row(16,300,2))
        val trace=trainingTrace(comparisonSampleWindow(rows,10,16),TrainingMetric.POWER,10,16)
        assertEquals(listOf(1,1,2,3,4),trace.points.map {it.run})
        assertTrue(trace.points.any {it.value==0.0})
        assertEquals(900.0,trace.high,0.0)
    }

    @Test fun coverageClampsAtRideEdgesAndKeepsVisibleWindow() {
        assertEquals(ComparisonViewport(0.0,27.0),comparisonTraceCoverage(ComparisonViewport(0.0,20.0),0,100))
        assertEquals(ComparisonViewport(73.0,100.0),comparisonTraceCoverage(ComparisonViewport(80.0,100.0),0,100))
        assertEquals(ComparisonViewport(23.0,57.0),comparisonTraceCoverage(ComparisonViewport(30.0,50.0),0,100))
    }

    @Test fun binarySliceDoesNotScanThePrefixOfLongRides() {
        var reads=0
        val rows=object:AbstractList<Sample>() {
            override val size=100_000
            override fun get(index:Int):Sample {reads++;return row(index,if(index==99_985)999 else 200)}
        }
        val selected=comparisonSampleWindow(rows,99_980,99_990)
        assertEquals(11,selected.size)
        assertTrue("Binary bounds must not linearly scan the ride",reads<40)
        val trace=trainingTrace(selected,TrainingMetric.POWER,99_980,99_990)
        assertEquals(999.0,trace.high,0.0)
        assertTrue(reads<100)
        assertTrue(comparisonSampleWindow(rows,100_001,100_010).isEmpty())
        assertTrue(comparisonSampleWindow(rows,8,7).isEmpty())
    }
}
