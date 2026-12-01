package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class OfflineMapsTest {
    @Test fun regionCatalogUsesPublishedPathsAndRecognizesDownloadedFileNames() {
        assertEquals(mapRegions.size, mapRegions.distinctBy { it.path }.size)
        assertEquals("浙江", provinceName("ZHEJIANG"))
        assertEquals("陕西", provinceName("shaanxi"))
        assertEquals("山西", provinceName("shanxi"))
        assertEquals("asia/china/hong-kong.map", mapRegions.single { it.name == "香港" }.path)
        assertEquals("asia/taiwan.map", mapRegions.single { it.name == "台湾" }.path)
        assertNull(provinceName("西湖环线"))
    }

    @Test fun switchingBetweenOfflineAndOnlineRestoresBothChoicesAcrossRestarts() {
        val region="pack-"+"a".repeat(64)
        val online=mapSources(false,"cycle",null,null)
        val offline=online.select(region)
        assertEquals(region,offline.current)
        val restored=mapSources(true,offline.current,offline.online,offline.offline)
        assertEquals("cycle",restored.copy(offlineOnly=false).current)
        val street=restored.select("street")
        assertEquals(region,street.copy(offlineOnly=true).current)
        assertEquals("street",street.current)
        assertEquals(street,street.select("pack-../bad"))
    }

    @Test fun removingCurrentOrRememberedRegionFallsBackOnlyWithinOfflineMaps() {
        val id="b".repeat(64)
        val saved=mapSources(true,"pack-$id","street",null)
        val removed=saved.removed(id)
        assertTrue(removed.offlineOnly)
        assertEquals("offline",removed.current)
        assertEquals("street",removed.copy(offlineOnly=false).current)
        assertEquals("cycle",saved.select("cycle").removed(id).current)
        assertEquals("offline",saved.select("cycle").removed(id).copy(offlineOnly=true).current)
        assertEquals(saved,saved.removed("c".repeat(64)))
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

    @Test fun resourceMimeFollowsTheActualTileBytes() {
        assertEquals("image/webp", rasterMime("RIFF1234WEBP".toByteArray()))
        assertEquals("image/jpeg", rasterMime(byteArrayOf(-1,-40,-1,0)))
        assertEquals("image/png", rasterMime(byteArrayOf(-119,80,78,71,13,10,26,10)))
        assertNull(rasterMime("<html>oops".toByteArray()))
        assertNull(rasterMime(byteArrayOf()))
    }
}
