package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.cos

class LocalPauseRoadsTest {
    private fun point(x:Double,y:Double=0.0)=RoutePoint(30+y/111195,120+x/(111195*cos(Math.toRadians(30.0))))
    private val entry=listOf(point(-10.0,2.0),point(0.0,2.0))
    private val exit=listOf(point(50.0,2.0),point(60.0,2.0))
    private val curve=listOf(point(-25.0),point(7.0),point(23.0,6.0),point(43.0),point(75.0))
    private fun road(shape:List<RoutePoint> = curve,type:String="residential",vararg tags:Pair<String,String>)=
        PauseRoadWay(shape,mapOf("highway" to type,*tags),5,false)
    private fun match(vararg ways:PauseRoadWay,back:Boolean=false,radius:Double=10.0):PauseRoadMatch =
        if(back)matchLocalPauseRoad(exit.asReversed(),entry.asReversed(),radius,ways.toList())
        else matchLocalPauseRoad(entry,exit,radius,ways.toList())

    @Test fun ordinaryMapWithoutBicycleTagsSuppliesOnlyItsRealRoadGeometry() {
        val path=(match(road()) as PauseRoadMatch.Found).path
        assertEquals(listOf(point(0.0),curve[1],curve[2],curve[3],point(50.0)),path)
        assertEquals(path.asReversed(),(match(road(),back=true) as PauseRoadMatch.Found).path)
        assertEquals(path,(match(road(),road()) as PauseRoadMatch.Found).path)
    }

    @Test fun noInventedTurnsOrEndpointConnectorsWhenApproachesAreMissing() {
        assertSame(PauseRoadMatch.NeedsRecordedPass,match(road(shape=listOf(point(-25.0),point(18.0))),
            road(shape=listOf(point(18.2),point(75.0)))))
        assertSame(PauseRoadMatch.Unavailable,matchLocalPauseRoad(entry.takeLast(1),exit,10.0,listOf(road())))
        assertSame(PauseRoadMatch.Unavailable,match(road(listOf(point(0.0),point(50.0))),radius=4.0))
    }

    @Test fun aSingleExactSameLevelJunctionCanJoinTwoWitnessedRoads() {
        val joint=point(30.0)
        val west=road(listOf(point(-25.0),joint))
        val north=road(listOf(joint,point(30.0,60.0)))
        val after=listOf(point(32.0,22.0),point(32.0,33.0))
        val path=(matchLocalPauseRoad(entry,after,8.0,listOf(west,north)) as PauseRoadMatch.Found).path
        assertEquals(joint,path[1])
        assertEquals(3,path.size)
        assertSame(PauseRoadMatch.Conflict,matchLocalPauseRoad(entry,after,8.0,listOf(west,north.copy(layer=6))))
        // Crossing strokes at the same level without a common node are insufficient.
        val crossing=road(listOf(point(30.0,-25.0),point(30.0,60.0)))
        assertSame(PauseRoadMatch.NeedsRecordedPass,matchLocalPauseRoad(entry,after,8.0,listOf(west,crossing)))
        assertSame(PauseRoadMatch.Conflict,matchLocalPauseRoad(entry,after,8.0,
            listOf(west,road(north.shape,"cycleway","tunnel" to "yes"))))
    }

    @Test fun isolatedUnclassifiedFlyoverStrokesCannotContradictARideOnAnotherRoad() {
        val a=road(listOf(point(-50.0),point(16.0)),"primary_link","oneway" to "yes").copy(layer=6)
        val b=road(listOf(point(-50.0,2.0),point(16.0,2.0)),"primary_link","oneway" to "yes").copy(layer=6)
        val after=listOf(point(4.0,8.0),point(4.0,18.0))
        assertSame(PauseRoadMatch.Unavailable,matchLocalPauseRoad(entry,after,16.0,listOf(a,b)))
    }
    @Test fun accessAndOnewayAreInterpretedInTheRecordedDirection() {
        val one=road(curve,"cycleway","oneway" to "yes")
        assertTrue(match(one) is PauseRoadMatch.Found)
        assertSame(PauseRoadMatch.Conflict,match(one,back=true))
        val reverse=road(curve,"cycleway","oneway" to "-1")
        assertSame(PauseRoadMatch.Conflict,match(reverse))
        assertTrue(match(reverse,back=true) is PauseRoadMatch.Found)
        val contra=road(curve,"cycleway","oneway" to "yes","oneway:bicycle" to "no")
        assertTrue(match(contra,back=true) is PauseRoadMatch.Found)
        val directional=road(curve,"residential","bicycle:forward" to "no")
        assertSame(PauseRoadMatch.Conflict,match(directional))
        assertTrue(match(directional,back=true) is PauseRoadMatch.Found)
        val limited=road(curve,"residential","bicycle" to "no","bicycle:backward" to "yes")
        assertSame(PauseRoadMatch.Conflict,match(limited))
        assertTrue(match(limited,back=true) is PauseRoadMatch.Found)
    }

    @Test fun privateMotorOnlyAndForbiddenWaysVetoFallbackButPlainFootpathsAreUnknown() {
        for (way in listOf(road(type="motorway"),road(type="steps"),road(curve,"residential","bicycle" to "no"),
            road(curve,"cycleway","access" to "private"),road(curve,"secondary","motorroad" to "yes")))
            assertSame(PauseRoadMatch.Conflict,match(way))
        assertSame(PauseRoadMatch.Unavailable,match(road(type="footway")))
        assertTrue(match(road(curve,"path","bicycle" to "designated")) is PauseRoadMatch.Found)
    }

    @Test fun narrowParallelRoadsAndOverlappingBridgeAreAmbiguous() {
        val parallel=curve.map {it.copy(lat=it.lat+5.0/111195)}
        assertSame(PauseRoadMatch.Conflict,match(road(),road(parallel)))
        assertSame(PauseRoadMatch.Conflict,match(road(),road().copy(layer=6)))
        assertSame(PauseRoadMatch.Conflict,match(road(),road(parallel,"footway","bicycle" to "no")))
    }

    @Test fun missingResourcesLargeOffsetsAndMissingLocalEvidenceDoNotGenerateAPath() {
        assertSame(PauseRoadMatch.Unavailable,match())
        val far=curve.map {it.copy(lat=it.lat+34.0/111195)}
        assertSame(PauseRoadMatch.Unavailable,match(road(far,type="cycleway"),radius=100.0))
        val shifted=curve.map {it.copy(lat=it.lat+17.0/111195)}
        assertSame(PauseRoadMatch.Unavailable,match(road(shifted),radius=30.0))
        assertSame(PauseRoadMatch.Unavailable,match(road(),radius=Double.NaN))
    }

    @Test fun markedBarriersUseDistanceToTheRoadRatherThanTheGapChord() {
        assertTrue(nearPauseRoad(curve,curve[2],3.0))
        assertFalse(nearPauseRoad(curve,point(23.0),3.0))
    }

    private fun withObstacles(vararg obstacles:PauseRoadObstacle,way:PauseRoadWay=road())=
        matchLocalPauseRoad(entry,exit,10.0,listOf(way),obstacles.toList())
    private fun obstacle(kind:PauseObstacleKind,vararg points:RoutePoint,layer:Int=5)=PauseRoadObstacle(kind,points.toList(),layer)

    @Test fun blockedGateOnActualCurveRejectsButNearbyAndGradeSeparatedGatesDoNot() {
        assertSame(PauseRoadMatch.Conflict,withObstacles(obstacle(PauseObstacleKind.BLOCKED,curve[2])))
        assertTrue(withObstacles(obstacle(PauseObstacleKind.BLOCKED,point(23.0))) is PauseRoadMatch.Found)
        assertTrue(withObstacles(obstacle(PauseObstacleKind.BLOCKED,curve[2],layer=6)) is PauseRoadMatch.Found)
        assertSame(PauseRoadMatch.NeedsRecordedPass,withObstacles(obstacle(PauseObstacleKind.PASSAGE_UNKNOWN,curve[2])))
    }

    @Test fun crossingFenceCanOnlyOpenAtTheMappedEntranceOnThatLevel() {
        val fence=obstacle(PauseObstacleKind.BLOCKED,point(23.0,-20.0),point(23.0,22.0))
        assertSame(PauseRoadMatch.Conflict,withObstacles(fence))
        val entrance=obstacle(PauseObstacleKind.OPENING,curve[2])
        assertTrue(withObstacles(fence,entrance) is PauseRoadMatch.Found)
        assertSame(PauseRoadMatch.Conflict,withObstacles(fence,entrance.copy(layer=6)))
        assertSame(PauseRoadMatch.Conflict,withObstacles(fence,obstacle(PauseObstacleKind.OPENING,point(23.0,1.0))))
        assertSame(PauseRoadMatch.Conflict,withObstacles(fence,entrance,obstacle(PauseObstacleKind.BLOCKED,curve[2])))
    }

    @Test fun opposedBanksRequireRecordedPassAndDoNotInventAWaterCrossing() {
        val ends=listOf(road(listOf(point(-28.0),point(8.0))),road(listOf(point(38.0),point(75.0))))
        val water=obstacle(PauseObstacleKind.WATER,point(23.0,-15.0),point(23.0,15.0))
        assertSame(PauseRoadMatch.NeedsRecordedPass,matchLocalPauseRoad(entry,exit,8.0,ends,listOf(water)))
        assertSame(PauseRoadMatch.NeedsRecordedPass,matchLocalPauseRoad(entry,exit,8.0,emptyList(),listOf(water)))
        assertSame(PauseRoadMatch.NeedsRecordedPass,withObstacles(water))
        assertTrue(withObstacles(water,way=road(curve,"residential","bridge" to "yes")) is PauseRoadMatch.Found)
    }

    @Test fun explicitRestrictionsHavePriorityOverGateTypeAndGenericPoiAccessIsIgnored() {
        assertEquals(PauseObstacleKind.BLOCKED,pauseObstacleKind(mapOf("barrier" to "gate","locked" to "yes","bicycle" to "yes"),true))
        assertEquals(PauseObstacleKind.BLOCKED,pauseObstacleKind(mapOf("bicycle" to "no"),true))
        assertEquals(PauseObstacleKind.OPENING,pauseObstacleKind(mapOf("barrier" to "lift_gate","bicycle" to "yes"),true))
        assertEquals(PauseObstacleKind.PASSAGE_UNKNOWN,pauseObstacleKind(mapOf("barrier" to "gate"),true))
        assertEquals(PauseObstacleKind.BLOCKED,pauseObstacleKind(mapOf("barrier" to "fence"),false))
        assertNull(pauseObstacleKind(mapOf("amenity" to "parking","access" to "private"),true))
    }

    @Test fun subFourMeterGapWithoutBearingsStillRespectsAWallAndGenuineDetour() {
        val a=point(0.0);val b=point(3.0)
        val wall=listOf(obstacle(PauseObstacleKind.BLOCKED,point(1.5,-2.0),point(1.5,2.0)))
        assertSame(PauseRoadMatch.NeedsRecordedPass,matchLocalPauseRoad(listOf(a),listOf(b),8.0,emptyList(),wall))
        for(recorded in listOf(false,true))assertFalse(permitsPauseBridge(listOf(a,b),recorded,null,false,wall))
        assertTrue(permitsPauseBridge(listOf(a,point(0.5,3.0),point(2.5,3.0),b),true,null,false,wall))
    }

    @Test fun finalTurnAndRecordedPassMustBeCheckedOnTheirOwnGeometry() {
        val a=point(0.0);val b=point(12.0,8.0);val corner=point(12.0,0.0)
        val blocked=listOf(obstacle(PauseObstacleKind.BLOCKED,corner))
        assertTrue(permitsPauseBridge(listOf(a,b),false,null,false,blocked))
        assertFalse(permitsPauseBridge(listOf(a,corner,b),false,null,false,blocked))
        assertFalse(permitsPauseBridge(listOf(a,corner,b),true,null,false,blocked))
        val unknown=listOf(obstacle(PauseObstacleKind.PASSAGE_UNKNOWN,corner))
        assertFalse(permitsPauseBridge(listOf(a,corner,b),false,null,false,unknown))
        assertTrue(permitsPauseBridge(listOf(a,corner,b),true,null,false,unknown))
    }

    @Test fun withinAWaterPolygonOnlyRealPassageOrDocumentedBridgeIsEnough() {
        fun box(low:Double,high:Double)=listOf(point(low,low),point(high,low),point(high,high),point(low,high),point(low,low))
        val lake=PauseRoadObstacle(PauseObstacleKind.WATER,box(-50.0,50.0),5,emptyList())
        val route=listOf(point(0.0),point(4.0))
        assertFalse(permitsPauseBridge(route,false,5,false,listOf(lake)))
        assertTrue(permitsPauseBridge(route,true,5,false,listOf(lake)))
        assertTrue(permitsPauseBridge(route,false,5,true,listOf(lake)))
        val island=lake.copy(waterHoles=listOf(box(-8.0,8.0)))
        assertTrue(permitsPauseBridge(route,false,5,false,listOf(island)))
        assertFalse(permitsPauseBridge(listOf(point(0.0),point(25.0)),false,5,false,listOf(island)))
    }
}
