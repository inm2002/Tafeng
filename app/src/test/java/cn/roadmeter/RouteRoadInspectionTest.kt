package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class RouteRoadInspectionTest {
    private val route=BikeCourse("邻区",listOf(listOf(RoutePoint(30.24,120.10),RoutePoint(30.24,120.20))))
    private val street=OfflineMapPack("a","浙江","",10,17,120.0,30.0,121.0,31.0,1024,false)
    private val all:(OfflineMapPack,Set<Pair<Int,Int>>,Int)->Set<Pair<Int,Int>> = {_,cells,_-> cells}

    @Test fun touchingPackagesCoverBothHalvesEvenWhenTheSeamCutsOneTile() {
        val west=street.copy(east=120.134567)
        val east=street.copy(id="b",name="东部",west=west.east)
        val info=inspectRoadRoute(route,listOf(west,east),west.id,read=all)
        assertTrue(info.complete)
        assertEquals(setOf(RouteTileCoverage.PARTIAL),info.coverage.values.toSet())
        val removal=info.removal!!
        assertTrue(removal.lost)
        assertFalse(removal.uncertain)
        assertEquals("部分路段可用",removal.remaining)
        assertEquals(listOf("东部"),removal.alternatives)
    }

    @Test fun onlyUncoveredPiecesAreSentToTheRegionalDownloadCatalog() {
        val west=street.copy(east=120.134567)
        val missing=MapRegion("other","邻省","3")
        var requested:BikeCourse?=null
        val result=inspectRoadRoute(route,listOf(west),regions={requested=it;listOf(missing)},read=all)
        val line=requested!!.segments.single()
        assertEquals(west.east,line.first().lon,1e-8)
        assertEquals(120.20,line.last().lon,1e-8)
        assertEquals(listOf(missing),result.missingRegions)
    }

    @Test fun neverCrossesAGpxBreakToRecommendAPackage() {
        val split=route.copy(segments=listOf(listOf(RoutePoint(30.24,120.10),RoutePoint(30.24,120.11)),
            listOf(RoutePoint(30.24,120.19),RoutePoint(30.24,120.20))))
        val gapOnly=street.copy(west=120.13,east=120.17)
        var missing:BikeCourse?=null
        val result=inspectRoadRoute(split,listOf(gapOnly),regions={missing=it;emptyList()},read=all)
        assertEquals(RouteTileCoverage.NONE,result.coverage[gapOnly.id])
        assertEquals(2,missing!!.segments.size)
        assertFalse(inspectRoadRoute(split,listOf(gapOnly),gapOnly.id,read=all).removal!!.used)
    }

    @Test fun redundantPartialOrEmptyMapDoesNotClaimStoredTripsWillLoseRoads() {
        val second=street.copy(id="b",name="精细底图")
        val sparse:(OfflineMapPack,Set<Pair<Int,Int>>,Int)->Set<Pair<Int,Int>> = {_,tiles,_->tiles.filterTo(mutableSetOf()){it.first%2==0}}
        val duplicate=inspectRoadRoute(route,listOf(street,second),street.id,read=sparse)
        assertFalse(duplicate.complete)
        assertTrue(duplicate.removal!!.used)
        assertFalse(duplicate.removal.lost)
        assertFalse(duplicate.removal.uncertain)
        val empty=inspectRoadRoute(route,listOf(street,second),street.id){p,cells,_->if(p==street)emptySet() else cells}
        assertTrue(empty.complete)
        assertFalse(empty.removal!!.used)
    }

    @Test fun overviewDoesNotReplaceStreetDetailAndUnreadableAlternativesStayUnknown() {
        val overview=street.copy(id="b",maxZoom=10)
        val onlyOverview=inspectRoadRoute(route,listOf(street,overview),street.id,read=all)
        assertTrue(onlyOverview.removal!!.lost)
        assertEquals("仅区域概览",onlyOverview.removal.remaining)
        val uncertain=inspectRoadRoute(route,listOf(street,overview.copy(maxZoom=18)),street.id){p,cells,_->
            if(p.id=="b")throw java.io.IOException("unreadable")
            cells
        }.removal!!
        assertTrue(uncertain.used)
        assertTrue(uncertain.uncertain)
        assertFalse(uncertain.lost)
    }

    @Test fun queryReadsRealCellsOnceAndHandlesAnAntimeridianRoute() {
        val wrap=street.copy(west=179.8,east=-179.8,south=-1.0,north=1.0)
        val points=listOf(RoutePoint(.1,179.99),RoutePoint(.1,-179.99),RoutePoint(.1,179.99))
        var count=0
        val result=inspectRoadRoute(route.copy(segments=listOf(points)),listOf(wrap)){_,cells,_->
            count++
            assertEquals(setOf(0,16383),cells.map{it.first}.toSet())
            cells
        }
        assertTrue(result.complete)
        assertEquals(1,count)
    }

    @Test fun cancellationOfLocalReadsPropagatesToThePage() {
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            inspectRoadRoute(route,listOf(street)){_,_,_->throw kotlinx.coroutines.CancellationException("closed")}
        }
    }
}
