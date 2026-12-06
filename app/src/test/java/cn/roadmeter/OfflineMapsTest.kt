package cn.roadmeter

import android.content.SharedPreferences
import org.junit.Assert.*
import org.junit.Test
import org.mapsforge.core.model.LatLong
import org.mapsforge.map.datastore.MapReadResult
import org.mapsforge.map.datastore.PointOfInterest
import org.mapsforge.map.datastore.Way
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.nio.file.Files
import kotlinx.coroutines.CancellationException

class OfflineMapsTest {
    @Test fun upgradedMapsAreOrdinaryFilesAndRemovedRegionsDoNotReappear() {
        val root=Files.createTempDirectory("region-upgrade").toFile()
        try {
            fun catalog()=installedMapDirectories(root.listFiles()!!,emptySet()).map {it.name}.toSet()
            assertTrue(catalog().isEmpty())
            val old="53d8455e258a8674d47f7e73c9d1e231323a3c4de89ca3e194b039f4db65f7d5"
            val later="f8583ab82fe9b888bb92fb991a3d9d3f02b96dc175e5386418f1d4eb8d0a8c43"
            val imported="a".repeat(64)
            for(name in listOf(old,later,imported,".west-lake-install")) File(root,name).mkdir()
            assertEquals(setOf(old,later,imported),catalog())
            assertTrue(File(root,later).delete())
            assertEquals(setOf(old,imported),catalog())
            assertTrue(File(root,old).delete())
            assertEquals(setOf(imported),catalog())
        } finally {root.deleteRecursively()}
    }
    @Test fun downloadNeedsRoomForBothCopiesOnTheSameVolume() {
        val file=mapRegions.single { it.slug=="zhejiang" }.estimatedBytes
        assertEquals(96L*1024*1024,file)
        val available=file*2+mapSpaceReserve
        assertEquals(208L*1024*1024,neededMapSpace(file,true))
        assertEquals(112L*1024*1024,neededMapSpace(file,false))
        assertTrue(enoughSpaceForMap(file,available,available,true))
        assertFalse(enoughSpaceForMap(file,available,available-1,true))
        assertTrue(enoughSpaceForMap(file,file+mapSpaceReserve,file+mapSpaceReserve,false))
        assertFalse(enoughSpaceForMap(file,file+mapSpaceReserve-1,available,false))
        assertFalse(enoughSpaceForMap(file,available,file+mapSpaceReserve-1,false))
        assertFalse(enoughSpaceForMap(Long.MAX_VALUE,Long.MAX_VALUE,Long.MAX_VALUE,true))
    }

    @Test fun recoverableInstallFailuresRetainTheTransferButBadFilesAreRedownloaded() {
        assertTrue(keepMapTransferAfter(IOException("insufficient space while copying")))
        assertTrue(keepMapTransferAfter(java.io.FileNotFoundException("cannot create the local install file")))
        assertFalse(keepMapTransferAfter(UnavailableMapDownload("system removed the downloaded file")))
        assertFalse(keepMapTransferAfter(InvalidMapArchive("invalid length")))
        assertFalse(keepMapTransferAfter(CancellationException("cancel")))
        assertFalse(keepMapTransferAfter(null))
    }

    @Test fun replaceOnlyTheKnownPreviousCopyAndPreserveManualAndSharedFiles() {
        val old="a".repeat(64); val fresh="b".repeat(64)
        assertEquals(old,replacedRegionCopy(old,fresh,emptyList(),false))
        assertNull(replacedRegionCopy(null,fresh,emptyList(),false))
        assertNull(replacedRegionCopy(old,old,emptyList(),false))
        assertNull(replacedRegionCopy(old,fresh,listOf(old),false))
        assertNull(replacedRegionCopy(old,fresh,emptyList(),true))
        val online=mapSources(false,"cycle",null,null).preferRegion(old)
        for(preferOffline in listOf(true,false)) {
            val before=online.copy(preferOffline=preferOffline)
            assertEquals(before.copy(preferredRegionId=fresh),before.updatedRegion(old,fresh))
        }
        assertEquals(online,online.updatedRegion("other",fresh))
    }

    @Test fun failedOrCancelledCatalogueChangeLeavesOldDataIntactAndTheNewCopyRetryable() {
        val root=Files.createTempDirectory("regional-map-install").toFile()
        try {
            val old=File(root,"old").also { it.mkdir() }; File(old,"tiles.db").writeText("original")
            val stage=File(root,".import-test").also { it.mkdir() }; File(stage,"tiles.db").writeText("updated")
            val new=File(root,"new")
            for(failure in listOf(IOException("disk full"), CancellationException("cancel"))) {
                val thrown=runCatching { publishMapDirectory(stage,new) { existed ->
                    assertFalse(existed); assertEquals("updated",File(new,"tiles.db").readText())
                    throw failure
                } }.exceptionOrNull()
                assertSame(failure,thrown)
                assertEquals("original",File(old,"tiles.db").readText())
                assertFalse(new.exists()); assertEquals("updated",File(stage,"tiles.db").readText())
            }
            publishMapDirectory(stage,new) { assertFalse(it) }
            assertEquals("updated",File(new,"tiles.db").readText())
            assertFalse(stage.exists())
            stage.mkdir()
            assertTrue(publishMapDirectory(stage,new) { it })
            assertEquals("original",File(old,"tiles.db").readText())
        } finally { root.deleteRecursively() }
    }

    @Test fun offlineClarityDefaultsToDensityAwareAndBoundsTheRenderBudget() {
        assertEquals(MapClarity.AUTO,MapClarity.from(null))
        assertEquals(MapClarity.AUTO,MapClarity.from("unknown"))
        assertEquals(256,MapClarity.STANDARD.pixels(3f))
        assertEquals(384,MapClarity.AUTO.pixels(1.5f))
        assertEquals(512,MapClarity.AUTO.pixels(3f))
        assertEquals(768,MapClarity.HIGH.pixels(3f))
        assertFalse(MapClarity.supported(4096))
    }

    @Test fun regionCatalogUsesPublishedPathsAndRecognizesDownloadedFileNames() {
        assertEquals(mapRegions.size, mapRegions.distinctBy { it.path }.size)
        assertEquals("浙江", provinceName("ZHEJIANG"))
        assertEquals("陕西", provinceName("shaanxi"))
        assertEquals("山西", provinceName("shanxi"))
        assertEquals("asia/china/hong-kong.map", mapRegions.single { it.name == "香港" }.path)
        assertEquals("asia/taiwan.map", mapRegions.single { it.name == "台湾" }.path)
        assertNull(provinceName("西湖环线"))
        val macau=mapRegions.single { it.slug=="macau" }
        assertEquals("https://download.mapsforge.org/maps/v5/asia/china/macau.map",regionMapUrl(macau,false))
        assertEquals("https://ftp-stud.hs-esslingen.de/pub/Mirrors/download.mapsforge.org/maps/v5/asia/china/macau.map",regionMapUrl(macau,true))
    }

    @Test fun onlyActualDataWithinBothBoundsEnablesAnOverlapChoice() {
        val hangzhou=OfflineMapPack("a","杭州","",12,16,120.1,30.2,120.2,30.3,119,true)
        val macau=hangzhou.copy(id="b",west=113.5,east=113.7,south=22.1,north=22.3)
        val province=hangzhou.copy(id="z",west=118.0,east=123.0,south=27.0,north=31.0)
        assertFalse(confirmedOverlap(hangzhou,macau){_,_,_-> error("disjoint files should stay closed")})
        assertFalse(confirmedOverlap(hangzhou,province){p,_,_->p==hangzhou})
        assertTrue(confirmedOverlap(hangzhou,province){_,_,_->true})
        assertFalse(confirmedOverlap(hangzhou,province.copy(south=hangzhou.north)){_,_,_->true})
        assertTrue(confirmedOverlap(hangzhou.copy(west=177.0,east=-179.0),
            province.copy(west=-179.9,east=-178.0)){_,_,_->true})
    }

    @Test fun complementaryPacksMayCoverATileTogetherButAGapRemainsAPartialRoute() {
        val west=OfflineMapPack("a","A","",12,16,0.0,0.0,.5,1.0,1,true)
        val east=west.copy(id="b",west=.5,east=1.0)
        assertTrue(unionTileBoundsCover(0.0,0.0,1.0,1.0,listOf(west,east)))
        assertFalse(unionTileBoundsCover(0.0,0.0,1.0,1.0,listOf(west,east.copy(west=.51))))
        assertFalse(unionTileBoundsCover(0.0,0.0,1.0,1.0,listOf(west,east.copy(north=.9))))
        assertFalse(unionTileBoundsCover(0.0,0.0,1.0,1.0,emptyList()))
    }

    @Test fun newInstallsStartOnlineAndEachChoiceCanBeChangedIndependently() {
        val id="a".repeat(64)
        val defaults=mapSources(null,null,null,null)
        assertEquals(MapSources(false,"vector",null),defaults)
        val localFirst=defaults.copy(preferOffline=true).preferRegion(id).select("cycle")
        assertEquals(MapSources(true,"cycle",id),localFirst)
        assertEquals(MapSources(false,"cycle",id),localFirst.copy(preferOffline=false))
        assertEquals(MapSources(true,"street",null),localFirst.select("street").preferRegion(null))
        assertEquals(localFirst,localFirst.select("offline"))
        assertEquals(localFirst,localFirst.select("pack-$id"))
        assertEquals(localFirst,localFirst.preferRegion("../invalid"))
    }

    @Test fun legacySourcesRestorePriorityStyleAndPackOnUpgrade() {
        val id="d".repeat(64)
        val local=MapSources(true,"cycle",id)
        assertEquals(local,mapSources(null,"pack-$id","cycle",null))
        assertEquals(local,mapSources(true,"offline","cycle","pack-$id"))
        assertEquals(local,mapSources(true,"cycle",null,"pack-$id"))
        assertEquals(MapSources(true,"vector",null),mapSources(null,"offline",null,null))
        assertEquals(local.copy(preferOffline=false),mapSources(false,"pack-$id","cycle",null))
        assertEquals(local.copy(preferOffline=false),mapSources(null,"cycle",null,"pack-$id"))
        assertEquals(MapSources(false,"vector",null),mapSources(null,"pack-../bad",null,null))
    }

    @Test fun explicitNewPriorityWinsEvenIfLegacyKeysAreRestored() {
        val id="e".repeat(64)
        for(priority in listOf(true,false)) {
            val expected=MapSources(priority,"street",id)
            assertEquals(expected,mapSources(!priority,"pack-$id","street",null,priority))
            assertEquals(expected,mapSources(null,"street","street","pack-$id",priority))
        }
    }

    @Test fun migrationWritesOnceAndLaterStyleSelectionSurvivesReopeningPreferences() {
        val id="a".repeat(64)
        val values=mutableMapOf<String,Any>("offlineOnly" to true,"mapSource" to "pack-$id","lastOnlineMap" to "cycle")
        var writes=0
        fun preferences()=Proxy.newProxyInstance(javaClass.classLoader,arrayOf(SharedPreferences::class.java)) { _,method,args ->
            when(method.name) {
                "getBoolean","getString" -> values[args!![0]] ?: args[1]
                "contains" -> values.containsKey(args!![0])
                "edit" -> {
                    val edits=mutableMapOf<String,Any?>()
                    Proxy.newProxyInstance(javaClass.classLoader,arrayOf(SharedPreferences.Editor::class.java)) { editor,call,params ->
                        when(call.name) {
                            "putBoolean","putString" -> { edits[params!![0] as String]=params[1]; editor }
                            "remove" -> { edits[params!![0] as String]=null; editor }
                            "apply" -> { edits.forEach { (key,v) -> if(v==null) values.remove(key) else values[key]=v }; writes++; null }
                            else -> error(call.name)
                        }
                    }
                }
                else -> error(method.name)
            }
        } as SharedPreferences
        updateMapSources(preferences()) { it }
        assertFalse(values.containsKey("offlineOnly"))
        assertEquals(true,values[PREFER_OFFLINE_MAP])
        repeat(2) { updateMapSources(preferences()) { it } }
        assertEquals(1,writes)
        updateMapSources(preferences()) { it.select("street") }
        assertEquals(MapSources(true,"street",id),mapSources(preferences()))
    }

    @Test fun deletingAPackPreservesPriorityAndStyleAndClearsOnlyThatRegion() {
        val id="b".repeat(64)
        for(priority in listOf(true,false)) {
            val saved=MapSources(priority,"street",id)
            assertEquals(saved.copy(preferredRegionId=null),saved.removed(id))
            assertEquals(saved,saved.removed("c".repeat(64)))
        }
    }

    @Test fun anEmptyVectorBlockCannotMaskAnotherSourceButWaterWaysAndPoisCanSupplyATile() {
        val empty=MapReadResult()
        assertFalse(null.hasTileData())
        assertFalse(empty.hasTileData())
        assertTrue(MapReadResult().apply { isWater=true }.hasTileData())
        val point=LatLong(10.0,20.0)
        assertTrue(MapReadResult().apply { pois.add(PointOfInterest(0,emptyList(),point)) }.hasTileData())
        assertTrue(MapReadResult().apply { ways.add(Way(0,emptyList(),arrayOf(arrayOf(point)),null)) }.hasTileData())
    }
    @Test fun mbtilesTmsRowsFlipExactlyOnceAndXyzRowsArePreserved() {
        // The worked example from the MBTiles 1.3 specification.
        assertEquals(1256, offlineTileRow(11, 327, 791, false))
        assertEquals(791, offlineTileRow(11, 327, 791, true))
        assertEquals(0, offlineTileRow(0, 0, 0, false))
        assertNull(offlineTileRow(2, 4, 1, true))
        assertNull(offlineTileRow(14, 0, -1, false))
        assertNull(offlineTileRow(31, 0, 0, true))
    }

    @Test fun drawingAcceptsDistinctCentresAndRejectsRepeatedOrInvalidPoints() {
        val start=RoutePoint(30.24,120.14)
        assertNull(drawingPointIssue(emptyList(),start))
        assertNotNull(drawingPointIssue(listOf(start),start.copy(lat=30.240001)))
        assertNull(drawingPointIssue(listOf(start),start.copy(lat=30.241)))
        assertNotNull(drawingPointIssue(emptyList(),RoutePoint(91.0,0.0)))
    }

    @Test fun regionalCoverageHandlesWrappedCoordinatesAndDatelineBounds() {
        val pack = OfflineMapPack("id","杭州","",11,16,120.116,30.216,120.170,30.272,0,false)
        assertTrue(pack.contains(30.24, 120.14))
        assertTrue(pack.contains(30.24, 480.14))
        assertFalse(pack.contains(30.28, 120.14))
        val crossing = pack.copy(west = 170.0, east = -170.0)
        assertTrue(crossing.contains(30.24, -179.0))
        assertFalse(crossing.contains(30.24, 1.0))
        assertFalse(crossing.contains(Double.NaN, 179.0))
    }

    @Test fun routeCoverageChecksIntermediateTilesEvenWhenBothEndsHaveMaps() {
        val pack = OfflineMapPack("id","测试","",10,16,-180.0,-80.0,180.0,80.0,0,false)
        val line = BikeCourse("测试",listOf(listOf(RoutePoint(0.01,0.01), RoutePoint(0.01,0.1))))
        val tiles = mutableSetOf<Int>()
        assertEquals(RouteTileCoverage.COMPLETE, routeTileCoverage(line, pack) { z, x, _ ->
            assertEquals(14, z); tiles.add(x); true
        })
        assertTrue(tiles.size >= 4)
        val ends = setOf(tiles.min(), tiles.max())
        assertEquals(RouteTileCoverage.PARTIAL, routeTileCoverage(line, pack) { _, x, _ -> x in ends })
        assertEquals(RouteTileCoverage.NONE, routeTileCoverage(line, pack) { _, _, _ -> false })
        val split = line.copy(segments=line.segments.single().map { listOf(it) })
        assertEquals(RouteTileCoverage.COMPLETE, routeTileCoverage(split, pack) { _, x, _ -> x in ends })
        assertEquals(RouteTileCoverage.OVERVIEW, routeTileCoverage(line, pack.copy(maxZoom=11)) { _, _, _ -> true })
    }

    @Test fun routeCoverageWrapsAcrossDateLineAndChecksGeographicBounds() {
        val pack=OfflineMapPack("id","两岸","",10,16,178.0,-2.0,-178.0,2.0,0,false)
        val line=BikeCourse("短渡",listOf(listOf(RoutePoint(0.1,179.99),RoutePoint(0.1,-179.99))))
        val xs = mutableSetOf<Int>()
        assertEquals(RouteTileCoverage.COMPLETE,routeTileCoverage(line,pack){_,x,_ -> xs+=x; true})
        assertEquals(setOf(0,16383),xs)
        assertEquals(RouteTileCoverage.PARTIAL,routeTileCoverage(line,pack.copy(east=180.0)){_,_,_ -> true})
    }

    @Test fun resourceMimeFollowsTheActualTileBytes() {
        assertEquals("image/webp", rasterMime("RIFF1234WEBP".toByteArray()))
        assertEquals("image/jpeg", rasterMime(byteArrayOf(-1,-40,-1,0)))
        assertEquals("image/png", rasterMime(byteArrayOf(-119,80,78,71,13,10,26,10)))
        assertNull(rasterMime("<html>oops".toByteArray()))
        assertNull(rasterMime(byteArrayOf()))
    }
}
