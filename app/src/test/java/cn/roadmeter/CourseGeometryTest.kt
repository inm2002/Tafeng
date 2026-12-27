package cn.roadmeter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CourseGeometryTest {
    private fun point(lon: Double) = RoutePoint(0.0, lon)
    private val index = CourseIndex(BikeCourse("断开的两段", listOf(
        listOf(point(0.0), point(.001)), listOf(point(.20), point(.201))
    )))
    private val seam = index.edges.first().end

    @Test fun bendSamplesClampToTheirOwnRunEvenAcrossSharedMileage() {
        assertEquals(222.39, index.length, .01)
        assertEquals(.001, index.pointAt(seam + 10, first = 0, after = 1).coordinates().lon, 1e-8)
        assertEquals(.200, index.pointAt(seam - 10, first = 1, after = 2).coordinates().lon, 1e-8)
        assertEquals(.001, index.pointAt(seam).coordinates().lon, 1e-8)
    }

    @Test fun headingRequiresARealPointOnTheRequestedSegment() {
        assertEquals(.001, index.pointOnSegment(seam, 0)!!.coordinates().lon, 1e-8)
        assertEquals(.200, index.pointOnSegment(seam, 1)!!.coordinates().lon, 1e-8)
        assertNull(index.pointOnSegment(seam - 1, 1))
        assertNull(index.pointOnSegment(seam + 1, 0))
        assertNull(index.pointOnSegment(-1.0, 0))
        assertNull(index.pointOnSegment(index.length + 1, 1))
        assertEquals(.201, index.pointOnSegment(index.length, 1)!!.coordinates().lon, 1e-8)
        val empty = CourseIndex(BikeCourse("重复点", listOf(listOf(point(1.0), point(1.0)))))
        assertNull(empty.pointOnSegment(0.0, 0))
    }

    @Test fun samplingAcrossTheDatelineStaysOnTheShortArc() {
        val path = CourseIndex(BikeCourse("跨日界线", listOf(listOf(point(179.999), point(-179.999)))))
        assertEquals(222.39, path.length, .01)
        assertEquals(180.0, kotlin.math.abs(path.pointAt(path.length / 2).coordinates().lon), 1e-8)
    }
}
