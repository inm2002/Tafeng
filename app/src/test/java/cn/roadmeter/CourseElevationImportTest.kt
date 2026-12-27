package cn.roadmeter

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.file.Files
import java.util.UUID

class CourseElevationImportTest {
    @get:Rule val temporary = TemporaryFolder()
    private fun parse(body:String)=CourseGpx.read("<gpx>$body</gpx>".byteInputStream(),"山路")
    private fun line(vararg values:String?, offset: Int = 0)=values.mapIndexed {i,v->
        val element=v?.let { "<ele>$it</ele>" }.orEmpty()
        """<trkpt lat="1" lon="2.00${offset + i}">$element</trkpt>"""
    }.joinToString("",prefix="<trkseg>",postfix="</trkseg>")
    private fun share(course:BikeCourse)=ByteArrayOutputStream().also {CourseGpx.write(course,it)}.toByteArray()
    private fun export(course: BikeCourse) = ByteArrayOutputStream().also {
        CourseGpx.writeWithElevations(course, it)
    }.toByteArray()
    private val uphill=parse("<trk>"+line("10.1","11","13")+"</trk>")

    @Test fun profileIsBoundToTheActualLineAndNeverChangesGeometryOrShares() {
        val plain=parse("<trk>"+line(null,null,null)+"</trk>")
        assertEquals(plain,uphill)
        assertEquals(plain.hashCode(),uphill.hashCode())
        assertNotSame(plain.profileKey,uphill.profileKey)
        assertSame(uphill.embeddedElevations,uphill.embeddedElevations)
        assertEquals(listOf(10.1,11.0,13.0),uphill.embeddedElevations!!.single())
        assertEquals(uphill.embeddedElevations,uphill.copy(name="上坡").embeddedElevations)
        assertArrayEquals(share(plain),share(uphill))
        assertFalse(share(uphill).decodeToString().contains("<ele>"))
        val changed=uphill.segments.single().toMutableList()
        changed[1]=RoutePoint(2.0,2.0)
        assertNull(uphill.copy(segments=listOf(changed)).embeddedElevations)
        assertNull(uphill.copy(segments=listOf(uphill.segments.single().take(2))).embeddedElevations)
    }

    @Test fun localExportKeepsOriginalHeightsAndRestoresAnExistingGeometryOnlyImport() {
        val route = parse("<trk>" + line("4", "9", null) + line("17", "21", "26") + "</trk>")
        val roundTrip = CourseGpx.read(export(route).inputStream(), "")
        assertEquals(route, roundTrip)
        assertEquals(route.embeddedElevations, roundTrip.embeddedElevations)
        val geometryOnly = CourseGpx.read(share(route).inputStream(), "")
        assertArrayEquals(share(route), export(geometryOnly))
        val library = CourseLibrary(temporary.newFolder())
        val id = library.save(geometryOnly).id
        val edited = library.updateDetails(id, "山路 🌄", "训练")
        assertEquals(edited, library.save(roundTrip))
        assertEquals(listOf(edited), library.list())
        assertEquals(route.embeddedElevations, library.load(id)!!.embeddedElevations)
        assertArrayEquals(share(geometryOnly), share(roundTrip))
    }

    @Test fun clippingMapsTheGatesToTheSourceLineEvenAfterAPauseAndReversal() {
        val next = line("27", "31", "35", offset = 2)
        val route = parse("<trk>" + line("5", "9", "12") + next + "</trk>").copy(pauseJoins = mapOf(1 to 2000L))
        val cut = SegmentSelection(route).selectedCourse("两段", 0.5, 4.75)
        val expected = listOf(listOf(7.0, 9.0, 12.0), listOf(27.0, 31.0, 34.0))
        assertEquals(expected, cut.embeddedElevations)
        val reverse = cut.reversedRoute("反向")
        val restored = CourseGpx.read(export(reverse).inputStream(), "")
        assertEquals(mapOf(1 to 2000L), restored.pauseJoins)
        assertEquals(expected.reversed().map { it.reversed() }, restored.embeddedElevations)
        val gates = SegmentSelection(route).selected("计时门", 3.25, 3.75)
        assertEquals(listOf(28.0, 30.0), gates.embeddedElevations!!.single())
    }

    @Test fun clippingDoesNotInventHeightsAtUnreliableEdges() {
        val missing = parse("<trk>" + line(null, "10", "14", "2000") + "</trk>")
        val short = SegmentSelection(missing).selected("高程断点", .5, 2.5)
        assertEquals(listOf(null, 10.0, 14.0, null), short.embeddedElevations!!.single())
        val sparse = parse("<trk>" + line("1", "2", "3").replace("2.002", "2.020") + "</trk>")
        val clipped = SegmentSelection(sparse).selected("稀疏", 0.0, 1.1)
        assertEquals(listOf(1.0, 2.0, null), clipped.embeddedElevations!!.single())
        assertNull(SegmentSelection(sparse).selected("仅稀疏边", 1.25, 1.5).embeddedElevations)
    }

    @Test fun missingAndBrokenMeasurementsDoNotBecomeSyntheticSlopes() {
        val gaps=listOf(line("0","0","0.00"),line("12",null,"20"),line(null,null,null),
            line("1","NaN","7"),line("1","9".repeat(2000),"2"),line("12","Infinity","13"),
            line("-501","9001","-11000"),line("12","3<invalid/>4","15"),line("1","2</ele><ele>3","4"))
        for (bad in gaps) assertNull(parse("<trk>$bad</trk>").embeddedElevations)
        val isolated=line(null,"2")+line("12",null)
        assertNull(parse("<trk>$isolated</trk>").embeddedElevations)
        val mixed=parse("<trk>"+line("0","0")+line("21","22")+"</trk>")
        assertEquals(listOf(null,null),mixed.embeddedElevations!!.first())
        val valid=parse("<trk>"+line(null,"-4","-3.25","99999","0")+"</trk>")
        assertEquals(listOf(null,-4.0,-3.25,null,0.0),valid.embeddedElevations!!.single())
    }

    @Test fun tracksTakePrecedenceAndIgnoreOtherNamespacesAndWaypointHeights() {
        val route="""<rte><rtept lat="1" lon="2"><name>路口</name><ele>20</ele></rtept>
            <rtept lat="1" lon="2.001"><ele>21</ele></rtept></rte>"""
        assertEquals(listOf(20.0,21.0),parse(route).embeddedElevations!!.single())
        val body="""<wpt lat="1" lon="2"><ele>45</ele></wpt><trk><trkseg/>
            <trkseg><trkpt lat="1" lon="2"><ele xmlns="urn:custom">11</ele></trkpt>
            <trkpt lat="1" lon="2.001"><extensions><ele>12</ele></extensions></trkpt></trkseg></trk>"""
        assertNull(parse(route+body).embeddedElevations)
    }

    @Test fun privateLibraryPreservesBreaksNullsAndReversesTheProfileWithItsPoints() {
        val files=temporary.newFolder()
        val course=parse("<trk><trkseg/>"+line("4","9",null)+line(null,null)+line("27","32")+"</trk>")
        val original=listOf(listOf(4.0,9.0,null),listOf(null,null),listOf(27.0,32.0))
        val library=CourseLibrary(files)
        val entry=library.save(course)
        val back=library.saveReversed(entry,course,"回程","逆向")
        val reopened=CourseLibrary(files)
        assertEquals(original,reopened.load(entry.id)!!.embeddedElevations)
        assertEquals(original.reversed().map { it.reversed() },reopened.load(back.id)!!.embeddedElevations)
    }

    @Test fun reimportRestoresHeightsWithoutReplacingAnExistingProfileOrChangingIdentity() {
        val plain=CourseGpx.read(share(uphill).inputStream(),"无名")
        val files=temporary.newFolder()
        val plainLibrary=CourseLibrary(files)
        val reader=CourseLibrary(files)
        val id=plainLibrary.save(plain).id
        assertEquals(id,CourseLibrary(temporary.newFolder()).save(uphill).id)
        val edited=plainLibrary.updateDetails(id,"训练坡","夏季")
        fun navigation()=reader.resolveForNavigation(id,false,1L,{it},{c,_->c})!!
        assertNull(navigation().embeddedElevations)
        assertEquals(edited,plainLibrary.save(uphill))
        assertEquals(uphill.embeddedElevations,navigation().embeddedElevations)
        assertSame(navigation().embeddedElevations,navigation().embeddedElevations)
        assertNotSame(uphill.profileKey,plain.profileKey)
        assertEquals(edited,plainLibrary.save(plain))
        assertEquals(edited,plainLibrary.save(parse("<trk>"+line("200","300","400")+"</trk>")))
        assertEquals(uphill.embeddedElevations,plainLibrary.load(id)!!.embeddedElevations)
        assertEquals(listOf(edited),plainLibrary.list())
    }

    @Test fun immediateSelectionUsesTheSavedProfileAndLocalTitleAfterReimport() {
        val files = temporary.newFolder()
        val library = CourseLibrary(files)
        val (first, fresh) = library.saveForNavigation(uphill) { error("New routes need no second parse") }
        assertSame(uphill, fresh)
        val edited = library.updateDetails(first.id, "训练坡", "夏季")
        val plain = CourseGpx.read(share(uphill).inputStream(), "")
        val (entry, selected) = library.saveForNavigation(plain) { id ->
            library.resolveForNavigation(id, false, 1L, { it }, { c, _ -> c })
        }
        assertEquals(edited, entry)
        assertEquals(edited.name, selected.name)
        assertEquals(uphill.embeddedElevations, selected.embeddedElevations)

        val other = parse("<trk>" + line("200", "300", "400") + "</trk>")
        val (same, kept) = library.saveForNavigation(other) { error("The stored course is already loaded") }
        val reopened = CourseLibrary(files).load(first.id)!!
        assertEquals(edited, same)
        assertEquals(edited.name, kept.name)
        assertEquals(uphill.embeddedElevations, kept.embeddedElevations)
        assertEquals(reopened.embeddedElevations, kept.embeddedElevations)
        assertEquals(listOf(edited), library.list())
    }

    @Test fun failedReopenDoesNotSelectTheIncomingGeometryAsAFallback() {
        val library = CourseLibrary(temporary.newFolder())
        val original = library.save(uphill)
        val plain = CourseGpx.read(share(uphill).inputStream(), "")
        assertThrows(IOException::class.java) { library.saveForNavigation(plain) { null } }
        assertEquals(listOf(original), library.list())
        assertEquals(uphill.embeddedElevations, library.load(original.id)!!.embeddedElevations)
    }

    @Test fun randomLegacyIdAndEditedTitleStillMatchTheOriginalAfterReimport() {
        val files=temporary.newFolder()
        val library=CourseLibrary(files)
        val original=library.save(CourseGpx.read(share(uphill).inputStream(),""))
        val legacy=UUID.randomUUID().toString()
        val dir=files.resolve("course-library-v1")
        Files.move(dir.resolve(original.id+".course").toPath(),dir.resolve("$legacy.course").toPath())
        val edited=library.updateDetails(legacy,"旧赛段","练习")
        val (entry, selected) = library.saveForNavigation(uphill) { error("Reused the matched route") }
        assertEquals(edited, entry)
        assertEquals(edited.name, selected.name)
        assertEquals(uphill.embeddedElevations, selected.embeddedElevations)
        assertEquals(edited,library.save(uphill.copy(name=edited.name)))
        assertEquals(edited,library.save(uphill))
        assertEquals(uphill.embeddedElevations,library.load(legacy)!!.embeddedElevations)
        assertEquals(listOf(edited),library.list())
    }
}
