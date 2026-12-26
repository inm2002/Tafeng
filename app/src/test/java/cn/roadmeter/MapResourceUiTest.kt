package cn.roadmeter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import java.io.IOException

class MapResourceUiTest {
    private val pack=OfflineMapPack("local","西湖","",1,16,118.0,29.0,121.0,32.0,1024L,false)

    @Test fun reportsDisplayedSourceIndependentlyOfInstalledCoverageAndPreference() {
        assertNull(mapLayerStatus(null,null,false,emptyList()))
        assertEquals("地图中心暂无本机地区覆盖",mapLayerStatus(null,null,true,emptyList()))
        assertEquals("地图中心有本机地区覆盖",mapLayerStatus(null,"local",true,listOf(pack)))
        assertEquals("当前底图 · 标准地图（本机有覆盖）",mapLayerStatus("vector","local",true,listOf(pack)))
        assertEquals("当前底图 · 西湖",mapLayerStatus("pack-local","local",true,listOf(pack)))
        assertEquals("地图中心 · 西湖（视野内使用多份底图）",mapLayerStatus("pack-local","local",true,listOf(pack),true))
        assertEquals("当前视野使用多份底图",mapLayerStatus(null,null,true,emptyList(),true))
    }

    @Test fun routeSummaryDistinguishesRealTilesOverviewAndUnverifiedCoverage() {
        assertEquals("正在检查",routeMapCoverageLabel(null,false))
        assertEquals("未覆盖",routeMapCoverageLabel(emptyList(),false))
        assertEquals("仅区域概览",routeMapCoverageLabel(listOf(RouteTileCoverage.OVERVIEW),false))
        val partial=listOf(RouteTileCoverage.PARTIAL,RouteTileCoverage.PARTIAL)
        assertEquals("部分路段可用",routeMapCoverageLabel(partial,false))
        assertEquals("全线可用",routeMapCoverageLabel(partial,true))
        assertEquals("部分可用，其余待核实",routeMapCoverageLabel(partial+RouteTileCoverage.UNVERIFIED,false))
        assertEquals("覆盖待核实",routeMapCoverageLabel(listOf(RouteTileCoverage.UNVERIFIED),false))
    }

    @Test fun departureOffersOnlyConfirmedDownloadableGapsAndNeverRedownloadsInstalledRegions() {
        val (first,second)=mapRegions
        val roads=RouteRoadInspection(emptyMap(),false,listOf(first,first,second),installedRegions=setOf(first))
        assertEquals(RouteOfflineOptions(listOf(second),null),departureRoads(roads))
        assertNull(departureRoads(null))
        assertNull(departureRoads(roads.copy(complete=true)))
        assertNull(departureRoads(roads.copy(catalogUnavailable=true)))
        assertNull(departureRoads(roads.copy(error="检查失败")))
        assertNull(departureRoads(roads.copy(coverage=mapOf("local" to RouteTileCoverage.UNVERIFIED))))
        assertNull(departureRoads(roads.copy(missingRegions=emptyList(),outsideCatalog=true)))
        assertNull(departureRoads(roads.copy(installedRegions=setOf(first,second))))
    }

    @Test fun elevationSummaryUsesItsOwnDownloadCoverage() {
        val manifest=TerrainManifest(emptyList(),setOf(TerrainTile(0,0),TerrainTile(1,0)),null)
        fun summary(missing:Int)=TerrainInspection(TerrainPlan(manifest,missing,0L,1024L)).label
        assertEquals("未下载 · 约 2 KB",summary(2))
        assertEquals("部分可用 · 待补约 1 KB",summary(1))
        assertEquals("已就绪",summary(0))
        assertEquals("无法读取",TerrainInspection(error="无法读取").label)
    }

    @Test fun sharedCoverageIsReadyWithoutSavingAgain() {
        val manifest=TerrainManifest(emptyList(),setOf(TerrainTile(0,0),TerrainTile(1,0)),null)
        val partial=TerrainPlan(manifest,1,1024L,1024L,routeId="a")
        assertEquals("保存沿线高程",terrainSaveAction(partial))
        assertEquals("补齐缺失高程",terrainSaveAction(partial.copy(managed=true)))
        assertEquals("下载沿线高程",terrainSaveAction(partial.copy(routeId=null)))
        val covered=partial.copy(missingTiles=0)
        assertNull(terrainSaveAction(covered))
        assertEquals(0L,covered.estimatedDownloadBytes)
        assertNull(terrainSaveAction(covered.copy(managed=true)))
        assertNull(terrainSaveAction(covered.copy(routeId=null)))
        assertNull(terrainSaveAction(partial.copy(manifest=manifest.copy(issue="路线超出范围"))))
    }

    @Test fun itineraryOffersOnlyMissingProvincesAndMissingHeight() {
        val regions=mapRegions.take(3)
        val roads=RouteRoadInspection(emptyMap(),false,regions+regions[1])
        val manifest=TerrainManifest(emptyList(),setOf(TerrainTile(0,0)),null)
        val missing=TerrainPlan(manifest,1,0,9900)
        val plan=routeOfflineOptions(roads,missing,setOf(regions[0]))
        assertEquals(regions.drop(1),plan.regions)
        assertEquals(missing,plan.elevation)
        val notice=remainingRoadNotice(roads,setOf(regions[0]))
        assertTrue(notice.orEmpty().contains(regions[0].name) && notice.orEmpty().contains("导入"))
        assertNull(remainingRoadNotice(roads.copy(complete=true),setOf(regions[0])))
        assertTrue(routeOfflineOptions(roads.copy(complete=true),missing.copy(missingTiles=0),emptySet()).isEmpty)
        assertNull(routeOfflineOptions(roads,missing.copy(manifest=manifest.copy(issue="范围太大")),emptySet()).elevation)
    }

    @Test fun routeQueueRespectsOrderAndCanPrepareHeightWhenRoadServerFails() = runBlocking {
        val regions=mapRegions.take(3)
        val calls=mutableListOf<String>()
        assertEquals("",prepareRouteParts(regions,true,{calls+=it.slug},{calls+="height"}))
        assertEquals(regions.map {it.slug}+"height",calls)
        calls.clear()
        val message=prepareRouteParts(regions,true,{region->
            calls+=region.slug
            if(region==regions[1])throw IOException("网络中断")
        },{calls+="height"})
        assertEquals(regions.take(2).map {it.slug}+"height",calls)
        assertTrue(message.contains(regions[1].name) && message.contains("网络中断"))
    }

    @Test fun cancellingFirstDownloadNeverStartsTheNextProvinceOrHeight() = runBlocking {
        val calls=mutableListOf<String>()
        try {
            prepareRouteParts(mapRegions.take(2),true,{ calls+=it.slug; throw CancellationException() },{calls+="height"})
            fail("cancellation should propagate")
        } catch(_:CancellationException){ }
        assertEquals(listOf(mapRegions.first().slug),calls)
    }

    @Test fun progressBelongsToTheChosenSavedRouteEvenWhenTwoRoutesLookTheSame() {
        val course=BikeCourse("环湖",listOf(listOf(RoutePoint(30.2,120.1),RoutePoint(30.3,120.2))))
        val active=TerrainTransfer(course,true,routeId="a")
        assertEquals(true,active.belongsTo(course.copy(name="晨骑"),"a"))
        assertEquals(false,active.belongsTo(course,"b"))
        assertEquals(false,active.belongsTo(course,null))
        assertEquals(true,active.copy(routeId=null).belongsTo(course,null))
        assertEquals("正在保存已有高程",active.progressLabel)
        assertEquals("正在下载 25%",active.copy(done=1,total=4).progressLabel)
    }

    @Test fun otherRoutesUseCoverageWithoutCountingBorrowedOrUnknownRoutesAsSaved() {
        val a=TerrainTile(0,0)
        val b=TerrainTile(1,0)
        fun route(id:String,tiles:Set<TerrainTile>,saved:Boolean=false)=
            TerrainRouteFiles(CourseEntry(id,id,200.0),tiles,tiles.takeIf {saved})
        val routes=listOf(route("saved",setOf(a),true),route("borrows",setOf(a)),
            route("partial",setOf(a,b)),route("unknown",emptySet()))
        val inventory=TerrainInventory(mapOf(a to 1024L),setOf(a),routes)
        val groups=TerrainLibraryGroups(inventory)
        assertEquals(listOf("saved"),groups.saved.map {it.files.entry.id})
        assertEquals(listOf("borrows","partial","unknown"),groups.others.map {it.files.entry.id})
        assertEquals(listOf(0,1,null),groups.others.map {it.missing})
        assertEquals("3 条 · 1 条待补 · 1 条待核实",groups.otherSummary)
        val complete=inventory.copy(sizes=mapOf(a to 1024L,b to 1024L),usable=setOf(a,b),routes=routes.take(3))
        assertEquals("2 条 · 高程已就绪",TerrainLibraryGroups(complete).otherSummary)
        assertEquals("1 条 · 1 条待核实",TerrainLibraryGroups(inventory.copy(routes=routes.takeLast(1))).otherSummary)
    }
}
