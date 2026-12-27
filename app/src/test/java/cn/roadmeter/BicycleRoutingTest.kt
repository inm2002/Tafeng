package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class BicycleRoutingTest {
    private fun p(x:Int,y:Int=0)=RoutePoint(Math.toDegrees(y/6371000.0),Math.toDegrees(x/6371000.0))

    @Test fun geographicInputUsesBicycleGraphLonLatAndFullRoadGeometry() {
        val url=bicycleLegUrl(RoutePoint(30.1,120.25),RoutePoint(30.2,121.5))
        assertTrue(url.contains("/routed-bike/route/v1/driving/120.250000,30.100000;121.500000,30.200000?"))
        assertTrue(url.contains("radiuses=35;35") && url.contains("steps=true") && url.contains("overview=full"))
        assertThrows(IOException::class.java) {bicycleLegUrl(RoutePoint(Double.NaN,0.0),p(0))}
    }
    @Test fun mapPointsOnLongjingRoadCanBeApproachedFromEitherSide() {
        val url = bicycleLegUrl(RoutePoint(30.2291045, 120.1112421), RoutePoint(30.2283244, 120.1102597))
        val approach = url.substringAfter('?').split('&').find { it.startsWith("approaches=") }
        // On this 192 m stretch a forced curb approach produced a 1.85 km detour.
        assertTrue(approach == null || approach == "approaches=unrestricted;unrestricted")
    }
    @Test fun snappedGeometryMayDetourButMustActuallyReachBothSnappedPoints() {
        val from=p(0)
        val to=p(100)
        val geometry=listOf(p(0,5),p(0,55),p(100,55),p(100,5))
        validateBicyclePath(from,to,geometry.first(),geometry.last(),geometry,200.0)
        assertThrows(IOException::class.java) {
            validateBicyclePath(from,to,p(0,42),geometry.last(),geometry,200.0)
        }
        assertThrows(IOException::class.java) {
            validateBicyclePath(from,to,from,to,geometry,200.0)
        }
        assertThrows(IOException::class.java) {
            validateBicyclePath(from,to,from,to,listOf(from,to),200.0)
        }
    }
    @Test fun invalidOrCollapsedRoutesCannotBeSavedAsRoadLegs() {
        val a=p(0)
        assertThrows(IOException::class.java){validateBicyclePath(a,p(3),a,a,listOf(a,a),0.0)}
        assertThrows(IOException::class.java){validateBicyclePath(a,p(3),a,p(3),listOf(a,p(3)),Double.NaN)}
    }
    @Test fun longRoadNamesSurvivePlanningAndDirectionsWithoutSplittingWords() {
        val street = "Heathcote Expressway/Te Aratai College Cycleway"
        val cue = bicycleManeuver("turn", "right", street)
        assertEquals("右转进入$street", cue)
        assertEquals(street, CourseManeuver.parse(cue)?.detail)
        val prefix = "向左急转进入"
        val fits = "道".repeat(256 - prefix.length - 2) + "𠮷"
        assertEquals(prefix + fits, bicycleManeuver("turn", "sharp left", fits))
        assertEquals("向左急转", bicycleManeuver("turn", "sharp left", "大" + fits))
    }
    @Test fun spokenManeuversKeepRoadsForksRoundaboutExitsAndSkipEndpoints() {
        assertEquals("右转进入滨河路",bicycleManeuver("turn","right","滨河路"))
        assertEquals("岔路口靠左",bicycleManeuver("fork","slight left",""))
        assertEquals("向左急转",bicycleManeuver("turn","sharp left",""))
        assertEquals("向右急转进入滨河路",bicycleManeuver("end of road","sharp right","滨河路"))
        assertEquals("直行",bicycleManeuver("turn","straight",""))
        assertNull(bicycleManeuver("continue","straight","同一条路"))
        assertEquals("进入环岛，从第3个出口驶出",bicycleManeuver("roundabout","","",3))
        assertEquals("掉头",bicycleManeuver("continue","uturn",""))
        assertNull(bicycleManeuver("depart","right",""))
        assertNull(bicycleManeuver("arrive","right",""))
    }
}
