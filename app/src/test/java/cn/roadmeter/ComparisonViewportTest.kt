package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class ComparisonViewportTest {
    private fun same(expected:ComparisonViewport,actual:ComparisonViewport) {
        assertEquals(expected.start,actual.start,.000001);assertEquals(expected.end,actual.end,.000001)
    }
    @Test fun fittingClampsBothEdgesWithoutChangingTheWindowWidth() {
        same(ComparisonViewport(100.0,200.0),fitComparisonViewport(ComparisonViewport(-500.0,-400.0),100,500))
        same(ComparisonViewport(400.0,500.0),fitComparisonViewport(ComparisonViewport(490.0,590.0),100,500))
    }
    @Test fun zoomKeepsTheTouchedTimeUnderItsAnchor() {
        val source=ComparisonViewport(100.0,500.0)
        val result=zoomComparisonViewport(source,100,500,2.0,.25)
        same(ComparisonViewport(150.0,350.0),result)
        assertEquals(source.start+source.span*.25,result.start+result.span*.25,.000001)
    }
    @Test fun minimumWindowIsFifteenSecondsAndZoomOutStopsAtTheSelection() {
        same(ComparisonViewport(242.5,257.5),zoomComparisonViewport(ComparisonViewport(0.0,500.0),0,500,1000.0))
        same(ComparisonViewport(0.0,500.0),zoomComparisonViewport(ComparisonViewport(100.0,200.0),0,500,.01))
    }
    @Test fun shortAndEmptySelectionsStayUsable() {
        same(ComparisonViewport(30.0,35.0),zoomComparisonViewport(ComparisonViewport(30.0,35.0),30,35,10.0))
        same(ComparisonViewport(30.0,30.0),fitComparisonViewport(ComparisonViewport(0.0,1.0),30,20))
    }
    @Test fun panningPreservesSpanAndStopsAtEdges() {
        val source=ComparisonViewport(200.0,300.0)
        same(ComparisonViewport(0.0,100.0),panComparisonViewport(source,0,500,-1000.0))
        same(ComparisonViewport(400.0,500.0),panComparisonViewport(source,0,500,1000.0))
        same(ComparisonViewport(200.125,300.125),panComparisonViewport(source,0,500,.125))
    }
    @Test fun invalidGestureValuesCannotLeakNaNOrInfinityIntoThePlot() {
        val source=ComparisonViewport(100.0,200.0)
        same(source,zoomComparisonViewport(source,0,500,Double.NaN))
        same(source,zoomComparisonViewport(source,0,500,0.0))
        same(source,panComparisonViewport(source,0,500,Double.POSITIVE_INFINITY))
        same(ComparisonViewport(0.0,500.0),fitComparisonViewport(ComparisonViewport(Double.NaN,200.0),0,500))
    }
    @Test fun traceBoundsIncludeFractionalVisibleEdges() {
        val view=ComparisonViewport(100.1,199.9)
        assertEquals(100L,view.traceStart);assertEquals(200L,view.traceEnd)
    }
}
