package cn.roadmeter

import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CourseDestinationTest {
    @Test fun onlySuccessfulNativeLaunchHandsOffRideVoice() {
        val events = mutableListOf<String>()
        val handOff: () -> Unit = { events.add("handoff") }
        assertTrue(CyclingApp.Web.open({ events.add("browser") }, handOff))
        assertFalse(CyclingApp.Native.open({ throw SecurityException() }, handOff))
        assertEquals(listOf("browser"), events)
        assertTrue(CyclingApp.Native.open({ events.add("native") }, handOff))
        assertEquals(listOf("browser", "native", "handoff"), events)
    }

    @Test fun mobileWebUsesOneGpsWaypointAndNoRiderLocation() {
        for (target in CourseDestination.entries) {
            val url = URI(cyclingWebUrl(RoutePoint(30.24,120.118),target))
            assertEquals("https",url.scheme)
            assertEquals("uri.amap.com",url.host)
            assertEquals("/navigation",url.path)
            assertEquals("to=120.118,30.24,${target.label}&mode=ride&coordinate=wgs84&callnative=0&src=tafeng",url.query)
        }
    }

    @Test fun normalizeLongitudeWhenRouteWrapsAroundDateLine() {
        val url = URI(cyclingWebUrl(RoutePoint(-1.5,181.5), CourseDestination.Rejoin))
        assertEquals("to=-178.5,-1.5,路书接回点",url.query.substringBefore('&'))
    }
}
