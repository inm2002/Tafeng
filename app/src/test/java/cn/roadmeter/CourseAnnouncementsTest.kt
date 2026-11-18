package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class CourseAnnouncementsTest {
    private val speech=CourseAnnouncements()
    private fun cue(meters:Double,id:String="a")=CourseProgress(CourseState.ON_ROUTE,1200.0,0.0,"路口右转",meters,id)
    private fun next(p:CourseProgress,speed:Double=18.0,ride:Boolean=true,enabled:Boolean=true,id:String="trip")=
        speech.next(id,p,speed,ride,enabled)

    @Test fun fastApproachIsAnnouncedSoonerAndNeverQueuedTwice() {
        assertNull(next(cue(130.0)))
        assertNotNull(next(cue(130.0),36.0))
        assertNull(next(cue(110.0),36.0))
        assertNotNull(next(cue(28.0),36.0))
        assertNull(next(cue(8.0),36.0))
        assertNotNull(next(cue(10.0,"anotherRight"),36.0))
        assertNull(next(cue(12.0,"anotherRight"),36.0))
    }
    @Test fun pausedAndMutedRidersGetNoDirectionsAndEventsTakePriority() {
        assertNull(next(cue(11.0),ride=false))
        assertNull(next(cue(11.0),enabled=false))
        assertNotNull(next(cue(11.0)))
        assertNotNull(next(CourseProgress(CourseState.OFF_ROUTE)))
        assertNull(next(CourseProgress(CourseState.WAITING)))
        assertNull(next(CourseProgress(CourseState.OFF_ROUTE)))
        assertEquals("已回到路线上。",next(cue(11.0)))
        assertEquals("已到达路书终点。",next(CourseProgress(CourseState.ARRIVED)))
        assertNull(next(CourseProgress(CourseState.ARRIVED)))
        assertNull(speech.next(null,CourseProgress(),null,true,true))
        assertNotNull(next(cue(8.0),id="nextTrip"))
    }
}
