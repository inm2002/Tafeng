package cn.roadmeter

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedRouteTest {
    private fun degrees(metres: Int) = Math.toDegrees(metres / 6_371_000.0)
    private fun line(vararg metres: Int) = metres.map { RoutePoint(0.0, degrees(it)) }

    @Test fun defaultPrivacyProtectsBothTheRecordingAndItsSavedGpxCopy() {
        val points = line(0, 450, 550, 1450, 1550, 2000)
        val route = BikeCourse("家到公司", listOf(points), listOf(CourseCue(points.first(), "家")))
        val saved = ByteArrayOutputStream().also { CourseGpx.write(route, it) }
        val copy = CourseGpx.read(saved.toByteArray().inputStream(), "file")
        for (source in listOf(route, copy)) {
            val share = checkNotNull(ShareRange.Default.preview(source))
            assertEquals(2, share.segments.single().size)
            assertEquals(900.0, share.distanceM, 0.1)
            assertTrue(share.cues.isEmpty())
            assertEquals("骑行路线", share.name)
            assertEquals("骑行路线.gpx", gpxFileName(share.name))
        }
    }

    @Test fun shortHandDrawnRoutesRequireExplicitFullSharing() {
        val short = BikeCourse("公园", listOf(line(0, 80)))
        assertNull(ShareRange.Default.preview(short))
        assertSame(short, ShareRange.Full.preview(short))
        assertNull(ShareRange.Full.preview(BikeCourse("无效", listOf(line(0, 0)))))
    }

    @Test fun zeroKeepsOriginalAndPrivateExportStripsMetadataWithoutChangingSource() {
        val segments = listOf(line(0, 300, 500), line(500, 900, 1500))
        val cue = CourseCue(segments.first().first(), "我家")
        val original = BikeCourse("通勤", segments, listOf(cue), mapOf(1 to 5000L))
        assertSame(original, privateSharedRoute(original, 0))
        val shared = checkNotNull(privateSharedRoute(original, 200))
        assertEquals(BikeCourse("骑行路线", listOf(line(300, 500), line(500, 900))), shared)
        val output = ByteArrayOutputStream()
        CourseGpx.write(shared, output)
        val xml = output.toString("UTF-8")
        assertTrue(xml.contains("骑行路线"))
        assertFalse(xml.contains("通勤") || xml.contains("我家") || xml.contains("<wpt"))
        assertFalse(xml.contains("autoPause"))
        assertEquals(2, xml.split("<trkseg>").size - 1)
        assertEquals(
            BikeCourse("通勤", listOf(line(0, 300, 500), line(500, 900, 1500)), listOf(cue), mapOf(1 to 5000L)),
            original
        )
    }

    @Test fun allPresetsExcludeBothExactBoundariesAndKeepPointsOneMetreBeyond() {
        for (radius in listOf(200, 500, 1000)) {
            val route = line(0, radius, radius + 1, 3999 - radius, 4000 - radius, 4000)
            val shared = privateSharedRoute(BikeCourse("路线", listOf(route)), radius)
            assertEquals(listOf(line(radius + 1, 3999 - radius)), shared?.segments)
        }
    }

    @Test fun everyVisitOnALoopSplitsTheTrackAndIsolatedSamplesAreDropped() {
        val track = line(0, 250, 500, 100, 300, 90, 600, 800, 0)
        val course = BikeCourse("绕圈", listOf(emptyList(), track, emptyList()))
        assertEquals(listOf(line(250, 500), line(600, 800)), privateSharedRoute(course, 200)?.segments)
    }

    @Test fun sparseEdgesCrossingStartOrFinishAreNeverDrawn() {
        val track = line(0, -800, -500, 500, 800, 4500, 4800, 4000)
        val shared = privateSharedRoute(BikeCourse("折返", listOf(track)), 200)
        assertEquals(listOf(line(-800, -500), line(500, 800), line(4500, 4800)), shared?.segments)
    }

    @Test fun tangentIsHiddenButAnArcOneMetreFurtherAwayIsKept() {
        val track = line(-800, -500, 500, 800)
        fun loop(north: Int): BikeCourse {
            val home = listOf(RoutePoint(degrees(north), 0.0))
            return BikeCourse("绕行", listOf(home, track, home))
        }
        assertEquals(listOf(line(-800, -500), line(500, 800)), privateSharedRoute(loop(200), 200)?.segments)
        assertEquals(listOf(track), privateSharedRoute(loop(201), 200)?.segments)
    }

    @Test fun datelineUsesTheShortArcAndWrappedDuplicatesDoNotCreateALine() {
        val track = listOf(180.0, 179.99, 179.995, -179.995, 180.01, -179.9999, -180.0)
            .map { RoutePoint(0.0, it) }
        val shared = privateSharedRoute(BikeCourse("跨日界线", listOf(track)), 200)
        assertEquals(listOf(track.subList(1, 3), track.subList(3, 5)), shared?.segments)
        val duplicates = listOf(179.0, 180.0, -180.0, 181.0).map { RoutePoint(0.0, it) }
        assertNull(privateSharedRoute(BikeCourse("重复", listOf(duplicates)), 200))
    }

    @Test fun sparseArcOverThePoleIsCutAndAmbiguousAntipodesAreDropped() {
        val home = listOf(RoutePoint(90.0, 30.0))
        val track = listOf(
            RoutePoint(89.98, 0.0), RoutePoint(89.99, 0.0),
            RoutePoint(89.99, 180.0), RoutePoint(89.98, 180.0)
        )
        val shared = privateSharedRoute(BikeCourse("极区", listOf(home, track, home)), 200)
        assertEquals(listOf(track.take(2), track.takeLast(2)), shared?.segments)
        val antipodes = listOf(RoutePoint(0.0, 0.0), RoutePoint(0.0, 180.0))
        assertNull(privateSharedRoute(BikeCourse("对跖点", listOf(home, antipodes, home)), 200))
    }

    @Test fun noUsableGeometryOrInvalidInputNeverFallsBackToOriginal() {
        assertNull(privateSharedRoute(BikeCourse("空", emptyList()), 200))
        assertNull(privateSharedRoute(BikeCourse("短", listOf(line(0, 100, 400))), 200))
        assertNull(privateSharedRoute(BikeCourse("断点", listOf(line(0, 400), line(600, 1000))), 200))
        assertNull(privateSharedRoute(BikeCourse("重复", listOf(line(0, 400, 400, 1000))), 200))
        assertNull(privateSharedRoute(BikeCourse("未知半径", listOf(line(0, 400, 600, 1000))), -1))
        val invalid = line(0, 400, 600) + RoutePoint(Double.NaN, 0.0) + line(1000)
        assertNull(privateSharedRoute(BikeCourse("无效", listOf(invalid)), 200))
    }
}
