package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class TrimEditorTest {
    @Test fun firstMapPickAdvancesAndDragIsOneUndo() {
        val editor = TrimEditorState(120_000.0)
        editor.pick(83_509.0)
        assertTrue(editor.end)
        assertFalse(editor.fit)
        editor.pick(84_300.0)
        editor.activate(false)
        val focus = editor.request
        repeat(70) { editor.drag(83_500.0 + it) }
        assertEquals(focus, editor.request)
        editor.settle()
        assertEquals(focus + 1, editor.request)
        assertEquals(83_569.0, editor.focusM!!, 0.0)
        editor.undo()
        assertEquals(RouteTrim(83_509.0, 84_300.0), editor.range)
        editor.undo()
        assertEquals(RouteTrim(83_509.0, 120_000.0), editor.range)
        editor.undo()
        assertEquals(RouteTrim.full(120_000.0), editor.range)
        assertFalse(editor.canUndo)
    }

    @Test fun resettingFullRouteRefitsAfterManualZoomAndCanUndoACrop() {
        val editor = TrimEditorState(200.0)
        editor.activate(true)
        editor.pick(93.0)
        editor.reset()
        val request = editor.request
        editor.reset()
        assertTrue(editor.fit)
        assertTrue(editor.request > request)
        editor.undo()
        assertTrue(editor.end)
        assertEquals(RouteTrim(0.0, 93.0), editor.range)
    }

    @Test fun webViewOnlyAcceptsDistinctOrderedHitsOnRealEdges() {
        val points = List(3) { RoutePoint(30.0, 120.0 + it / 1000.0) }
        val runs = listOf(points, points.reversed())
        assertEquals(listOf(.5, 2.0, 3.1, 5.0), trimPickIndices("0.5,2,3.1,5", runs))
        for (bad in listOf(null, "", "NaN", "1,Infinity", "-1", "2.3", "1,1", "1.1,1", "6", "0,1,2,3,4,5"))
            assertTrue(trimPickIndices(bad, runs).isEmpty())
    }
}
