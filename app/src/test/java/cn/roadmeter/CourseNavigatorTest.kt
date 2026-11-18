package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class CourseNavigatorTest {
    // Local coordinates in meters on the equator. All examples have known course distances.
    private fun point(east:Int,north:Int=0)=RoutePoint(Math.toDegrees(north/6_371_000.0),Math.toDegrees(east/6_371_000.0))
    private fun course(vararg points:RoutePoint)=BikeCourse("周末路线",listOf(points.toList()))
    private fun CourseNavigator.fix(east:Int,north:Int=0,second:Int,accuracy:Double=4.0):CourseProgress {
        val p=point(east,north)
        return update(p.lat,p.lon,accuracy,second*1000L)
    }

    @Test fun joinsMidcourseAndPreservesDistinctCueIdsForRepeatedNames() {
        val geometry=course(point(0),point(2000)).copy(cues=listOf(CourseCue(point(800),"补水"),CourseCue(point(1000),"补水")))
        val nav=CourseNavigator(geometry)
        val first=nav.fix(750,second=0)
        assertEquals(CourseState.ON_ROUTE,first.state)
        assertEquals(1250.0,first.remainingM!!,.1)
        assertEquals(50.0,first.nextCueM!!,.1)
        val second=nav.fix(820,second=4)
        assertEquals("补水",second.nextCueName)
        assertEquals(180.0,second.nextCueM!!,.1)
        assertNotEquals(first.nextCueId,second.nextCueId)
    }

    @Test fun deviationReturnSignalLossAndResumeNeedReliableFixes() {
        val nav=CourseNavigator(course(point(0),point(600)))
        nav.fix(60,second=0)
        val firstDeviation=nav.fix(64,65,1)
        assertEquals(CourseState.ON_ROUTE,firstDeviation.state)
        assertNull(firstDeviation.rejoinPoint)
        assertEquals(CourseState.ON_ROUTE,nav.fix(65,75,2,90.0).state)
        nav.fix(66,70,3)
        assertEquals(CourseState.ON_ROUTE,nav.fix(66,70,5).state)
        val off=nav.fix(66,70,6)
        assertEquals(CourseState.OFF_ROUTE,off.state)
        assertEquals(70.0,off.offRouteM!!,.1)
        val target=checkNotNull(off.rejoinPoint)
        assertEquals(point(66).lat,target.lat,.000001)
        assertEquals(point(66).lon,target.lon,.000001)
        assertEquals(CourseState.OFF_ROUTE,nav.fix(70,second=7).state)
        val backOn=nav.fix(75,second=9)
        assertEquals(CourseState.ON_ROUTE,backOn.state)
        assertNull(backOn.rejoinPoint)
        val previous=nav.progress
        assertEquals(previous,nav.fix(580,second=8))
        assertEquals(CourseState.WAITING,nav.fix(80,second=25,accuracy=200.0).state)
        nav.resume()
        assertEquals(CourseState.ON_ROUTE,nav.fix(280,second=26).state)
        nav.reset()
        assertEquals(CourseProgress(),nav.progress)
    }

    @Test fun anOutAndBackStartsAtTheStartAndRequiresConfirmedArrival() {
        val nav=CourseNavigator(course(point(0),point(200),point(0)))
        for(t in 0..5) assertEquals(400.0,nav.fix(0,second=t).remainingM!!,.1)
        assertEquals(220.0,nav.fix(180,second=18).remainingM!!,.1)
        assertEquals(200.0,nav.fix(200,second=20).remainingM!!,.1)
        assertEquals(180.0,nav.fix(180,second=22).remainingM!!,.1)
        assertEquals(CourseState.ON_ROUTE,nav.fix(5,second=40).state)
        assertEquals(CourseState.ARRIVED,nav.fix(0,second=42).state)
        assertEquals(CourseState.ARRIVED,nav.fix(100,second=46).state)
    }

    @Test fun isolatedOnCourseSpikeCannotSkipToAnUnrelatedTurnOrFinish() {
        val nav=CourseNavigator(course(point(0),point(1200)))
        nav.fix(50,second=0)
        assertEquals(1150.0,nav.fix(1199,second=1).remainingM!!,.1)
        assertEquals(1130.0,nav.fix(70,second=2).remainingM!!,.1)
    }

    @Test fun sharpTurnsAreDirectionalAndNamedCuesReplaceNearbyGeneratedCues() {
        val shape=course(point(0),point(100),point(100,100),point(200,100))
        val nav=CourseNavigator(shape)
        assertEquals("路线向左弯",nav.fix(20,second=0).nextCueName)
        assertEquals("路线向右弯",nav.fix(100,20,10).nextCueName)
        val named=CourseNavigator(shape.copy(cues=listOf(CourseCue(point(99,2),"过桥"))))
        assertEquals("过桥",named.fix(0,second=0).nextCueName)
        assertEquals("路线向右弯",named.fix(100,20,10).nextCueName)
    }

    @Test fun smoothCurvesNoiseAndGapsDoNotGenerateTurnInstructions() {
        val arc=(0..90 step 3).map { deg ->
            val rad=Math.toRadians(deg.toDouble())
            point((100*sin(rad)).roundToInt(),(100*(1-cos(rad))).roundToInt())
        }
        assertNull(CourseNavigator(BikeCourse("弧线",listOf(arc))).fix(0,second=0).nextCueName)
        val noisy=(0..150 step 3).map { x->point(x,if(x%2==0)0 else 1) }
        assertNull(CourseNavigator(BikeCourse("直线",listOf(noisy))).fix(0,second=0).nextCueName)
        val separated=CourseNavigator(BikeCourse("分段",listOf(listOf(point(0),point(100)),
            listOf(point(500,500),point(500,600))),listOf(CourseCue(point(500,580),"停留"))))
        val first=separated.fix(40,second=0)
        assertEquals(160.0,first.remainingM!!,.1)
        assertNull(first.nextCueName)
        separated.fix(300,250,1)
        assertEquals(CourseState.OFF_ROUTE,separated.fix(300,250,4).state)
        separated.fix(500,520,20)
        assertEquals("停留",separated.fix(500,525,22).nextCueName)
    }

    @Test fun datelineAndSinglePointTracksDoNotCreatePhantomSegments() {
        val nav=CourseNavigator(BikeCourse("换日线",listOf(listOf(point(0)),listOf(RoutePoint(0.0,179.99),RoutePoint(0.0,-179.99)))))
        val middle=nav.update(0.0,180.0,5.0,1000)
        assertEquals(CourseState.ON_ROUTE,middle.state)
        assertEquals(1111.95,middle.remainingM!!,.3)
        assertEquals(CourseProgress(),CourseNavigator(course(point(1),point(1))).fix(1,second=0))
    }

    @Test fun namedJunctionCanBeVisitedTwiceAndUsesTheCorrectPromptOnReturn() {
        val junction=point(100)
        val nav=CourseNavigator(course(point(0),junction,point(200),junction,point(0)).copy(cues=
            listOf(CourseCue(junction,"去程检查点"),CourseCue(junction,"返程检查点"))))
        assertEquals("去程检查点",nav.fix(30,second=0).nextCueName)
        nav.fix(190,second=10)
        nav.fix(200,second=12)
        val returning=nav.fix(180,second=15)
        assertEquals("返程检查点",returning.nextCueName)
        assertEquals(80.0,returning.nextCueM!!,.1)
    }

    @Test fun importedPointLimitSupportsMidcourseEntryAndRepeatedLocalUpdates() {
        val points=List(100_000) { point(it) }
        val nav=CourseNavigator(BikeCourse("长路书",listOf(points)))
        var current=nav.fix(58_000,second=0)
        assertEquals(41_999.0,current.remainingM!!,.2)
        for(t in 1..180) current=nav.fix(58_000+t*5,second=t)
        assertEquals(CourseState.ON_ROUTE,current.state)
        assertEquals(41_099.0,current.remainingM!!,.2)
        assertNull(current.nextCueName)
    }
}
