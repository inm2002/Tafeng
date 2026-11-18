package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class RouteGeometryTest {
    private fun point(t: Long, lng: Double?, seg: Int = 1, lat: Double? = 31.0) =
        Sample(t, t / 1000, 0.0, null, null, null, null, null, null, lat, lng, seg)

    @Test fun breaksAtMissingInvalidPausedAndDelayedFixes() {
        val runs = routeSegments(listOf(point(0,121.0),point(1000,121.0),point(2000,null),
            point(3000,121.002),point(4000,121.004,2),point(20000,121.006,2),
            point(21000,Double.NaN,2),point(22000,121.007,2),point(23000,121.008,2,100.0)))
        assertEquals(listOf(1,1,1,1,1),runs.map { it.size })
        assertFalse(runs.coordinatesJson().contains("NaN"))
        assertTrue(routeSegments(listOf(point(0,null))).isEmpty())
    }

    @Test fun shortDatelineRoutesFitAndUseOriginalLongitudeForExternalMap() {
        val runs = routeSegments(listOf(point(1000,179.99),point(2000,-179.99)))
        val (first,last) = runs.single()
        assertEquals(0.02,last.lon-first.lon,0.00001)
        assertEquals(-179.99,last.gpsLongitude(),0.00001)
    }

    @Test fun intermittentRecorderSlotsStillDrawAContinuousTwoSecondFixStream() {
        val runs = routeSegments(listOf(point(0,121.0),point(1000,null,lat=null),point(2000,121.001),
            point(3000,null,lat=null),point(4000,121.002),point(5000,null,lat=null),point(10000,121.003)))
        assertEquals(listOf(3,1),runs.map { it.size })
    }
}
