package cn.roadmeter

import java.io.DataOutputStream
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LegacyCourseSourceTest {
    @get:Rule val temp=TemporaryFolder()
    private val east=listOf(RoutePoint(1.0,179.5),RoutePoint(1.0,180.0))
    private val west=listOf(RoutePoint(1.0,180.5),RoutePoint(1.0,181.0))

    @Test fun exactMatchIncludesInteriorGeometryAndBreaksAcrossDateline() {
        val recorded=listOf(east,west)
        val saved=listOf(listOf(east.first(),RoutePoint(1.0,-180.0)),
            listOf(RoutePoint(1.0,-179.5),RoutePoint(1.0,-179.0)))
        assertTrue(sameRecordedGeometry(saved,recorded))
        assertFalse(sameRecordedGeometry(listOf(saved.flatten()),recorded))
        assertFalse(sameRecordedGeometry(listOf(saved.first(),listOf(RoutePoint(1.000001,-179.5),saved.last().last())),recorded))
        assertFalse(sameRecordedGeometry(saved.reversed(),recorded))
    }

    @Test fun oldFileRetainsIdentityAndLegacyStatusAfterChangingItsNameOrCategory() {
        val library=CourseLibrary(temp.root)
        val route=BikeCourse("旧路书",listOf(east,west))
        for(format in listOf(0x54464331,0x54464332)) {
            val id=UUID.randomUUID().toString()
            val file=File(temp.root,"course-library-v1/$id.course")
            file.parentFile!!.mkdirs()
            DataOutputStream(file.outputStream()).use {out->
                out.writeInt(format);out.writeUTF(route.name);out.writeDouble(route.distanceM)
                if(format==0x54464332)out.writeUTF("旧分类")
                CourseGpx.write(route,out)
            }
            assertEquals(id,library.get(id)?.id)
            assertTrue(sameRecordedGeometry(checkNotNull(library.load(id)).segments,route.segments))
            library.updateDetails(id,"新名","骑游")
            assertEquals(0x54464332,file.inputStream().use {java.io.DataInputStream(it).readInt()})
            assertEquals("骑游",library.get(id)?.category)
        }
        val current=library.save(route.copy(name="已整理"))
        library.updateDetails(current.id,"新名称","")
        val file=File(temp.root,"course-library-v1/${current.id}.course")
        assertEquals(0x54464333,file.inputStream().use {java.io.DataInputStream(it).readInt()})
    }

    @Test fun oldSegmentOnlyAdoptsACompleteRepair() {
        fun p(m:Int)=RoutePoint(0.0,m/111195.0)
        val parts=listOf(listOf(p(0),p(40)),listOf(p(42),p(80)),listOf(p(84),p(140)))
        val old=BikeCourse("原赛段",parts,pauseJoins=mapOf(1 to 5000L,2 to 8000L))
        val complete=BikeCourse(old.name,listOf(parts.flatten()))
        assertSame(complete,legacySegmentGeometry(old){complete})
        assertSame(old,legacySegmentGeometry(old){BikeCourse(old.name,listOf(parts.take(2).flatten(),parts.last()))})
        assertSame(old,legacySegmentGeometry(old){throw java.io.IOException("missing map")})
        val unknown=old.copy(pauseJoins=mapOf(1 to 5000L))
        assertSame(unknown,legacySegmentGeometry(unknown){error("missing boundary must skip derivation")})
    }
}
