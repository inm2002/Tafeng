package cn.roadmeter

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DrawingDraftTest {
    @get:Rule val folder=TemporaryFolder()
    private val a=RoutePoint(30.0,120.0)
    private val b=RoutePoint(30.0001,120.001)
    private val turn=RoutePoint(30.00005,120.0002)
    private val c=RoutePoint(30.0001,120.005)
    private val cue=CourseCue(turn,"右转")
    private fun complete()=DrawingDraft(first=a,pending=b).finish(listOf(a,turn,b),true,listOf(cue))

    @Test fun unresolvedEndpointIsSeparateAndCannotBeSaved() {
        val accepted=complete()
        val pending=accepted.copy(pending=c)
        assertEquals(listOf(a,turn,b),pending.geometry)
        assertThrows(IllegalArgumentException::class.java) { pending.asCourse("不能保存") }
        assertEquals(accepted,pending.undo())
        assertEquals(DrawingDraft(first=a),accepted.undo())
        assertEquals(DrawingDraft(),accepted.undo().undo())
    }
    @Test fun explicitStraightJoinsSnappedRoadAndKeepsTurnCues() {
        val picked=RoutePoint(b.lat,b.lon+0.0001)
        val accepted=DrawingDraft(first=a,pending=picked).finish(listOf(a,turn,b),true,listOf(cue))
        assertEquals(b,accepted.end)
        val manual=accepted.copy(pending=c).finish(listOf(b,c),false)
        assertFalse(manual.manual)
        val course=manual.asCourse("回程")
        assertEquals(listOf(listOf(a,turn,b,c)),course.segments)
        assertEquals(listOf(cue),course.cues)
        assertThrows(IllegalArgumentException::class.java) {
            accepted.copy(pending=c).finish(listOf(picked,c),true)
        }
    }
    @Test fun largeGeometryAndPendingTargetRoundTripOutsideBundle() {
        val path=List(50_000){i->RoutePoint(a.lat+i*0.000001,a.lon)}
        val state=DrawingDraft(first=a,pending=path.last()).finish(path,true,listOf(cue)).copy(pending=c)
        val file=DrawingDraftFile(File(folder.root,"draft"))
        file.write("editor",state)
        assertEquals(state,file.read("editor"))
        assertEquals(DrawingDraft(),file.read("different"))
        file.clear("different")
        assertEquals(state,file.read("editor"))
        file.clear("editor")
        assertEquals(DrawingDraft(),file.read("editor"))
    }
    @Test fun manualJunctionSurvivesDraftAndGpxWithoutChangingOtherCuesOrOtherVisits() {
        val first=complete().withEndDirection(CourseTurn.SHARP_LEFT)
        val next=first.copy(pending=c).finish(listOf(b,c),false).copy(pending=b)
            .finish(listOf(c,b),false).withEndDirection(CourseTurn.STRAIGHT)
        val file=DrawingDraftFile(File(folder.root,"cues"))
        file.write("route",next)
        val course=file.read("route").asCourse("两次经过")
        val out=java.io.ByteArrayOutputStream()
        CourseGpx.write(course,out)
        val roundTrip=CourseGpx.read(out.toByteArray().inputStream(),"demo")
        assertEquals(listOf(cue,CourseCue(b,"向左急转"),CourseCue(b,"直行")),roundTrip.cues)
        assertEquals(CourseTurn.SHARP_LEFT,first.endDirection?.turn)
        assertEquals(listOf(cue,CourseCue(b,"向左急转")),next.withEndDirection(null).asCourse("取消最后提示").cues)
        assertEquals(listOf(cue,CourseCue(b,"向左急转")),next.undo().asCourse("撤销最后一段").cues)
    }
}
