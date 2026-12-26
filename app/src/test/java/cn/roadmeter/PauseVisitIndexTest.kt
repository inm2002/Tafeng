package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class PauseVisitIndexTest {
    private fun point(x:Int,y:Int=0)=RoutePoint(y/111195.0,x/111195.0)
    private val before=listOf(point(-35),point(-20),point(0))
    private val after=listOf(point(40),point(55),point(70))
    private val gap=PauseGap(before,after)
    private fun passage(offset:Int, middle:List<RoutePoint>) =
        listOf(point(-24,offset),point(-14,offset),point(0,offset))+
            middle+listOf(point(40,offset),point(54,offset),point(65,offset))
    private val straight=passage(0,listOf(point(15),point(25)))
    private fun result(vararg evidence:List<RoutePoint>) =
        PauseVisitIndex(listOf(before,after)+evidence).find(1,gap)

    @Test fun competingTurnsCannotBeChosenByEndpointErrorOrOrder() {
        for(offset in listOf(0,6)) {
            val outer=passage(offset,listOf(point(12,offset+16),point(27,offset+16)))
            assertSame(PauseRoadMatch.Conflict,result(straight,outer))
            assertSame(PauseRoadMatch.Conflict,result(outer,straight))
            assertSame(PauseRoadMatch.Conflict,result(straight,outer.asReversed()))
        }
    }

    @Test fun allPlausibleShapesMustAgreeEvenWhenBestLiesBetweenOtherTwo() {
        val upper=passage(0,listOf(point(15,7),point(25,7)))
        val lower=passage(0,listOf(point(15,-7),point(25,-7)))
        assertSame(PauseRoadMatch.Conflict,result(straight,upper,lower))
    }

    @Test fun longerProvenTurnCanVetoAnInnerCurveEvenIfTooLongToInsert() {
        val detour=passage(0,listOf(point(6,2),point(6,36),point(33,36),point(33,2)))
        assertSame(PauseRoadMatch.Conflict,result(straight,detour))
        assertSame(PauseRoadMatch.Conflict,result(detour,straight))
    }

    @Test fun anotherLapAfterAnAlreadyMatchedExitDoesNotInvalidateTheExit() {
        val lap=straight+listOf(point(60,12),point(-18,12))+straight
        assertTrue(result(lap) is PauseRoadMatch.Found)
    }

    @Test fun sameLoopVerticesInDifferentTravelOrderAreDifferentCorridors() {
        val apex=point(20)
        val a=point(30,12)
        val b=point(30,-12)
        val first=listOf(point(0),apex,a,b,apex,point(40))
        val second=listOf(point(0),apex,b,a,apex,point(40))
        assertFalse(samePauseCorridor(gap,first,second))
        assertFalse(samePauseCorridor(gap,second,first))
    }

    @Test fun resamplingAndConsistentGpsOffsetDoNotInventAnotherWay() {
        val shifted=passage(5,listOf(point(10,5),point(20,5),point(30,5)))
        assertTrue(result(straight,shifted.asReversed()) is PauseRoadMatch.Found)
        assertTrue(samePauseCorridor(gap, listOf(point(0),point(40)),listOf(point(0,5),point(10,5),point(40,5))))
        assertFalse(samePauseCorridor(gap,listOf(point(0),point(40)),listOf(point(0,100),point(40,100))))
    }

    @Test fun earlierOrLaterLapCanBelongToAdjacentUnbrokenRecording() {
        val detour=listOf(point(100,60),point(-80,60))
        val earlier=straight+detour+before
        assertTrue(PauseVisitIndex(listOf(earlier,after)).find(1,gap) is PauseRoadMatch.Found)
        val later=after+detour+straight
        assertTrue(PauseVisitIndex(listOf(before,later)).find(1,gap) is PauseRoadMatch.Found)
    }

    @Test fun directionWitnessInLastSixtyMetresCannotProveItsOwnBridge() {
        val left=listOf(point(-28),point(-15),point(0),point(8),point(20),point(-18),point(0))
        val right=listOf(point(8),point(22),point(38))
        // Although the candidate start is 76 m from the pause along this line, its
        // outgoing direction witness is only 56 m from it and belongs to the approach.
        assertSame(PauseRoadMatch.Unavailable,PauseVisitIndex(listOf(left,right)).find(1,PauseGap(left,right)))
    }

    @Test fun separateRecordingFragmentsCannotBeCombinedIntoAPastVisit() {
        val first=listOf(point(-26),point(-14),point(0),point(12))
        val second=listOf(point(24),point(40),point(54),point(65))
        assertSame(PauseRoadMatch.Unavailable,result(first,second))
    }

    @Test fun distantFixesOnSameLatitudeAreNeverReadAgainForEachPause() {
        var reads=0
        val distant=object:AbstractList<RoutePoint>() {
            override val size=40_000
            override fun get(index:Int):RoutePoint { reads++; return point(1000+index) }
        }
        val index=PauseVisitIndex(listOf(before,after,distant,straight))
        reads=0
        repeat(40) { assertTrue(index.find(1,gap) is PauseRoadMatch.Found) }
        assertEquals(0,reads)
    }

    @Test fun highLatitudeRepeatCanBeFoundAcrossLongitudeWrap() {
        fun wrapped(p:RoutePoint):RoutePoint {
            val longitude=179.99996+p.lon/kotlin.math.cos(Math.toRadians(70.0))
            return RoutePoint(70+p.lat,(longitude+540)%360-180)
        }
        val observedBefore=before.map(::wrapped)
        val observedAfter=after.map(::wrapped)
        val repeated=passage(0,listOf(point(15),point(25))).map {wrapped(it.copy(lon=it.lon+4/111195.0))}
        val match=PauseVisitIndex(listOf(observedBefore,observedAfter,repeated)).find(1,PauseGap(observedBefore,observedAfter))
        assertTrue(match is PauseRoadMatch.Found)
    }

    @Test fun excessiveLocalDensityDoesNotChooseAnArbitraryLap() {
        val dense=List(420){point(2,it%3)}
        assertSame(PauseRoadMatch.Conflict,result(dense,straight))
    }

    @Test fun repeatedPassesOverTheSameRoadStayUsableButOneRealDetourStillVetoes() {
        val laps = List(120) { i ->
            val offset = i % 5
            passage(offset, listOf(point(15, offset + 1), point(25, offset)))
        }
        assertTrue(result(*laps.toTypedArray()) is PauseRoadMatch.Found)
        val detour = passage(0, listOf(point(12,16), point(27,16)))
        assertSame(PauseRoadMatch.Conflict, result(*(laps + listOf(detour)).toTypedArray()))
    }
}
