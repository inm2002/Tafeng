package cn.roadmeter

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class CourseBookTest {
    @get:Rule val temporary = TemporaryFolder()
    private fun parse(xml: String, fallback: String = "骑行.gpx") = CourseGpx.read(xml.byteInputStream(), fallback)
    private fun encode(course: BikeCourse) = ByteArrayOutputStream().also { CourseGpx.write(course, it) }.toByteArray()
    private val track = "<trk><trkseg><trkpt lat=\"0\" lon=\"0\"/><trkpt lat=\"0\" lon=\"0.001\"/></trkseg></trk>"

    @Test fun importsOnePointZeroAndRoutesAndSkipsForeignExtensionGeometry() {
        val course = parse("""<gpx xmlns="http://www.topografix.com/GPX/1/0" version="1.0">
            <name>环湖</name><wpt lat="30" lon="120"><name>起点</name></wpt>
            <rte><rtept lat="30" lon="120"><name>起点</name></rtept>
                 <rtept lat="30.1" lon="120"><name>补水</name></rtept></rte>
            <extensions><trk xmlns="urn:other"><trkseg><trkpt lat="0" lon="0"/></trkseg></trk></extensions>
            </gpx>""")
        assertEquals("环湖", course.name)
        assertEquals(listOf(RoutePoint(30.0, 120.0), RoutePoint(30.1, 120.0)), course.segments.single())
        assertEquals(listOf("起点", "补水"), course.cues.map { it.name })
        assertEquals(course, CourseGpx.read(encode(course).inputStream(), "other"))
    }

    @Test fun tracksWinOverDuplicateRouteAndGapsNeverCountTowardDistance() {
        val course = parse("""<gpx xmlns="http://www.topografix.com/GPX/1/1" version="1.1">
            <rte><name>稀疏路线</name><rtept lat="0" lon="0"><name>出发</name></rtept><rtept lat="1" lon="1"/></rte>
            <trk><name>实地路线</name><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon="0.001"/></trkseg>
            <trkseg><trkpt lat="45" lon="120"/><trkpt lat="45.001" lon="120"/></trkseg></trk></gpx>""")
        assertEquals("实地路线", course.name)
        assertEquals(listOf(2, 2), course.segments.map { it.size })
        assertEquals("出发", course.cues.single().name)
        assertEquals(222.39, course.distanceM, .1)
        assertEquals(course, CourseGpx.read(encode(course).inputStream(), "other"))
    }

    @Test fun plainDecimalExportAndTextRoundTripIncludingNonBmpAndRepeatedWaypoints() {
        val point = RoutePoint(0.00000001, -179.99)
        val sign = CourseCue(point, "左转 < & > 🚲")
        val course = BikeCourse(" 环线 <桥> & 水库 🚲", listOf(listOf(RoutePoint(0.0, 179.99), point)), listOf(sign, sign))
        val bytes = encode(course)
        assertTrue(bytes.toString(Charsets.UTF_8).contains("lat=\"0.00000001\""))
        assertEquals(course, CourseGpx.read(bytes.inputStream(), "another"))
        assertEquals(2223.9, course.distanceM, .2)
        val historical = course.copy(segments = listOf(listOf(RoutePoint(0.0, 179.99), RoutePoint(0.0, 180.01))))
        assertEquals(-179.99, CourseGpx.read(encode(historical).inputStream(), "").segments.single().last().lon, 1e-10)
        assertEquals("骑行", parse("<gpx>$track</gpx>").name)
    }

    @Test fun rejectsWrongCoordinatesNoNavigableLineAndUnsupportedDocuments() {
        for (xml in listOf("<gpx><wpt lat=\"1\" lon=\"2\"/></gpx>", "<document>$track</document>",
            "<gpx>${track.replace("\"0.001\"", "\"181\"")}</gpx>",
            "<gpx>${track.replace("\"0.001\"", "\"NaN\"")}</gpx>",
            "<gpx>${track.replace("\"0.001\"", "\"0\"")}</gpx>",
            "<gpx version=\"2.0\">$track</gpx>", "<gpx>$track", "<!DOCTYPE gpx><gpx>$track</gpx>")) {
            assertThrows(IOException::class.java) { parse(xml) }
        }
    }

    @Test fun capsBytesNestingAndPointsWhileStreaming() {
        val point = "<trkpt lat=\"1\" lon=\"1\"/>"
        assertThrows(IOException::class.java) { parse("<gpx><trk><trkseg>${point.repeat(100001)}</trkseg></trk></gpx>") }
        assertThrows(IOException::class.java) { parse("<gpx><extensions>${"<e>".repeat(65)}") }
        val oversized = "<gpx>$track<extensions><!--${"x".repeat(16 * 1024 * 1024)}--></extensions></gpx>"
        assertThrows(IOException::class.java) { parse(oversized) }
    }

    @Test fun privateLibrarySupportsConcurrentImportsAndRecoversFromRejectedWrite() {
        val files = temporary.newFolder("app")
        val library = CourseLibrary(files)
        val ride = parse("<gpx>$track</gpx>")
        val pool = Executors.newFixedThreadPool(2)
        val entries = try {
            pool.invokeAll(listOf(Callable { library.save(ride) }, Callable { CourseLibrary(files).save(ride) })).map { it.get() }
        } finally { pool.shutdown() }
        assertEquals(entries.first().id, entries.last().id)
        assertEquals(entries.toSet(), CourseLibrary(files).list().toSet())
        assertEquals(ride, library.load(entries.first().id))
        assertThrows(IllegalArgumentException::class.java) { library.save(ride.copy(cues = listOf(CourseCue(RoutePoint(0.0, 0.0), " ")))) }
        assertEquals(entries.toSet(), library.list().toSet())
        assertNull(library.load("../different-file"))
        assertFalse(library.remove("../different-file"))
        val altered = library.save(ride.copy(cues = listOf(CourseCue(ride.segments.first().last(), "公园入口"))))
        assertNotEquals(entries.first().id, altered.id)
        assertTrue(library.remove(entries.first().id))
        assertNull(library.load(entries.first().id))
        assertEquals(altered, library.list().single())
    }

    @Test fun normalizedGeometryDeduplicatesAndLegacySelectionsKeepTheirIds() {
        val files = temporary.newFolder("legacy")
        val library = CourseLibrary(files)
        val course = parse("<gpx>$track</gpx>")
        val same = parse("<gpx>\n${track.replace("0.001", "0.00100")}\n</gpx>")
        val stable = library.save(course)
        assertEquals(stable, library.save(same))
        val oldId = java.util.UUID.randomUUID().toString()
        val directory = files.resolve("course-library-v1")
        java.nio.file.Files.move(directory.resolve("${stable.id}.course").toPath(), directory.resolve("$oldId.course").toPath())
        assertEquals(oldId, library.save(same).id)
        assertEquals(oldId, library.list().single().id)
        assertEquals(course, library.load(oldId))
        assertNotEquals(oldId, library.save(course.copy(name = "另一份路书")).id)
    }

    @Test fun renameAndCategoryPersistAcrossReimportAndExportWithoutChangingIdentity() {
        val files = temporary.newFolder("organized")
        val library = CourseLibrary(files)
        val segments = CourseLibrary(files.resolve("personal-segments"))
        val course = parse("<gpx>$track</gpx>").copy(cues = listOf(CourseCue(RoutePoint(0.0, 0.001), "到达")))
        val original = library.save(course)
        val otherLibrary = segments.save(course)
        assertEquals("", original.category)
        val updated = library.updateDetails(original.id, "  龙井路  ", "  周末  ")
        assertEquals(original.copy(name="龙井路",category="周末"), updated)
        val reopened = CourseLibrary(files)
        assertEquals(listOf(updated), reopened.list())
        assertEquals(updated, reopened.save(course))
        val renamed = reopened.load(updated.id)!!
        assertEquals(course.copy(name="龙井路"), renamed)
        assertEquals(updated, reopened.save(CourseGpx.read(encode(renamed).inputStream(),"untitled")))
        assertEquals(otherLibrary, segments.get(updated.id))
        assertThrows(IllegalArgumentException::class.java) {reopened.updateDetails(updated.id, " ", "分类")}
        assertThrows(IllegalArgumentException::class.java) {reopened.updateDetails(updated.id, "有效名称", "长".repeat(41))}
        assertEquals(updated, reopened.get(updated.id))
        assertEquals("", reopened.updateDetails(updated.id, updated.name, " ").category)
        assertTrue(reopened.remove(updated.id))
        assertThrows(IOException::class.java) {reopened.updateDetails(updated.id, "旧条目", "分类")}
    }

    @Test fun historicalResultsFollowTheirSegmentIdAndKeepRecordedNamesAfterRemoval() {
        val library = CourseLibrary(temporary.newFolder("result-titles"))
        val entry = library.save(parse("<gpx>$track</gpx>"))
        val previous = SegmentResult(entry.id, entry.name, 1_000, 4_000)
        val other = previous.copy(id = java.util.UUID.randomUUID().toString())
        val attempts = listOf(previous, other, previous.copy(start = 8_000, end = 11_000))
        library.updateDetails(entry.id, "北坡", "爬坡")
        val current = library.withCurrentNames(attempts)
        assertEquals(listOf("北坡", other.name, "北坡"), current.map { it.name })
        assertEquals(attempts.map { Triple(it.id, it.start, it.end) }, current.map { Triple(it.id, it.start, it.end) })
        library.remove(entry.id)
        assertEquals(attempts, library.withCurrentNames(attempts))
    }

    @Test fun concurrentReimportDoesNotRecreateOrRevertAnEditedLegacyRecord() {
        val files=temporary.newFolder("edited-legacy")
        val library=CourseLibrary(files)
        val course=parse("<gpx>$track</gpx>")
        val original=library.save(course)
        val directory=files.resolve("course-library-v1")
        val legacyId=java.util.UUID.randomUUID().toString()
        java.nio.file.Files.move(directory.resolve("${original.id}.course").toPath(),directory.resolve("$legacyId.course").toPath())
        val pool=Executors.newFixedThreadPool(2)
        val edits=try {
            pool.invokeAll(listOf(Callable {library.updateDetails(legacyId,"赛前热身","训练")},
                Callable {CourseLibrary(files).save(course)})).map {it.get()}
        } finally {pool.shutdown()}
        assertTrue(edits.all {it.id==legacyId})
        val stored=edits.first()
        assertEquals(listOf(stored),library.list())
        assertEquals(stored,library.save(course))
        assertEquals(stored,library.save(course.copy(name=stored.name)))
    }
}
