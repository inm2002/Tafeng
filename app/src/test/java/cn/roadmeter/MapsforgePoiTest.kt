package cn.roadmeter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mapsforge.core.model.BoundingBox
import org.mapsforge.core.model.Tile
import org.mapsforge.map.datastore.MapReadResult
import java.nio.ByteBuffer

class MapsforgePoiTest {
    private val region = OfflineMapPack("id", "浙江", "", 0, 20, 117.9206, 26.59164, 123.9379,
        31.29078, 100L, true, mapsforge = true)

    @Test fun matchesProvinceBoundsInMapsforgeOrder() {
        assertTrue(poiRegionMatches("26.59164,117.9206,31.29078,123.9379", region))
        assertFalse(poiRegionMatches("21.97546,113.4272,22.31708,113.7325", region))
        assertFalse(poiRegionMatches("NaN,117.9206,31.29078,123.9379", region))
        assertFalse(poiRegionMatches("26.59164,117.9206,31.29078", region))
    }

    private fun node(depth: Int, vararg cells: Pair<Long, FloatArray>): ByteArray =
        ByteBuffer.allocate(4 + cells.size * 24).apply {
            putShort(depth.toShort())
            putShort(cells.size.toShort())
            for ((id, bounds) in cells) {
                putLong(id)
                bounds.forEach { putFloat(it) }
            }
        }.array()

    private val window = BoundingBox(27.0, 120.0, 28.0, 121.0)
    private val local = floatArrayOf(27f, 28f, 120f, 121f)

    @Test fun standardQueryForValidationAndTilesNeverTouchesShadowTablesOnSuccess() {
        val limits = mutableListOf<Int>()
        val index = PoiIndex({ bounds, limit ->
            assertEquals(window, bounds)
            limits.add(limit)
            if (limit == 1) mapOf(10L to bounds.centerPoint) else emptyMap()
        }, { error("Unexpected shadow table access") })
        assertEquals(10L, index.positions(window, 1).keys.single())
        assertTrue(index.positions(window).isEmpty())
        assertTrue(index.positions(window).isEmpty())
        assertEquals(listOf(1, 128, 128), limits)
    }

    @Test fun missingRTreeUsesTheSameRequestAndCachesFallbackOnlyForThatReader() {
        var attempts = 0
        val leaf = node(0, 7L to local, 8L to local)
        val index = PoiIndex({ _, _ -> attempts++; error("no such module: rtree") }, { leaf })
        assertEquals(setOf(7L), index.positions(window, 1).keys)
        assertEquals(setOf(7L, 8L), index.positions(window).keys)
        assertEquals(1, attempts)
        val other = PoiIndex({ _, _ -> mapOf(42L to window.centerPoint) }, { leaf })
        assertEquals(setOf(42L), other.positions(window).keys)
    }

    @Test fun laterQueryFailureSwitchesOnceAndMalformedFallbackPropagatesToReader() {
        var attempts = 0
        val index = PoiIndex({ _, _ ->
            if (++attempts == 1) emptyMap() else error("read failed")
        }, { node(0, 9L to local) })
        assertTrue(index.positions(window).isEmpty())
        repeat(2) { assertEquals(setOf(9L), index.positions(window).keys) }
        assertEquals(2, attempts)
        val broken = PoiIndex({ _, _ -> error("missing module") }, { node(24, 9L to local) })
        assertThrows(IllegalArgumentException::class.java) { broken.positions(window) }
    }

    @Test fun indexPrunesDistantBranchesAndOwnsEachRoundedPointOnce() {
        val root = node(1, 10L to local, 11L to floatArrayOf(29f, 30f, 121f, 122f))
        val leaf = node(0, 0L to floatArrayOf(27.5f, 27.5f, 120f, 120f),
            20L to floatArrayOf(28f, 28f, 120.25f, 120.25f),
            21L to floatArrayOf(27f, 27f, 120.25f, 120.25f),
            22L to floatArrayOf(27.25f, 27.25f, 120.99999f, 121.00001f))
        val seen = mutableListOf<Long>()
        val points = poiPositions(window, { seen.add(it); if (it == 1L) root else leaf })
        assertEquals(listOf(1L,10L), seen)
        assertEquals(setOf(0L,20L), points.keys)
        val east = BoundingBox(27.0, 121.0, 28.0, 122.0)
        assertEquals(setOf(22L), poiPositions(east, { leaf }).keys)
    }

    @Test fun boundedReadRejectsCorruptNodes() {
        val leaf = node(0, 7L to local, 8L to local)
        assertEquals(setOf(7L), poiPositions(window, { leaf }, 1).keys)
        assertThrows(IllegalArgumentException::class.java) { poiPositions(window, { leaf.copyOf(12) }) }
        assertThrows(IllegalArgumentException::class.java) { poiPositions(window, { node(100, 1L to local) }) }
        val cycle = node(8, 1L to local, 1L to local)
        var calls = 0
        poiPositions(window, { calls++; cycle })
        assertTrue(calls <= 64)
    }

    @Test fun combinedPlacesKeepTheBaseAnchorAndIgnoreTransportNoise() {
        val tile = Tile(109_500, 55_000, 17, 256)
        val center = tile.boundingBox.centerPoint
        fun poi(value: String) = requireNotNull(decodeMapPoi(value, center))
        val data = MapReadResult()
        val base = poi("name=明镜公园\rleisure=park")
        data.pois.add(base)
        val supplemental = listOf(
            poi("name=新江南人家\rleisure=park\rnormalized_name=新江南人家"),
            poi("name=Mirror Park\rname:zh=明镜公园\rleisure=park"),
            poi("name=水上巴士南塘码头\ramenity=ferry_terminal\rpublic_transport=station"),
            poi("name=海曙区行政中心\noffice=government"),
            poi("name=公交站\rpublic_transport=stop_position"),
            poi("name=罗森\rshop=convenience")
        )
        assertEquals(listOf("水上巴士南塘码头", "明镜公园", "新江南人家", "海曙区行政中心", "罗森"),
            mapLandmarks(data, tile, supplemental).map { it.name })
        assertNull(decodeMapPoi("amenity=drinking_water", center))
        assertNull(decodeMapPoi("name=乱码\rfoo", center))
    }

    @Test fun traditionalMapNameAndSimplifiedTranslationDoNotCompete() {
        val tile = Tile(109_500, 55_000, 17, 256)
        val at = tile.boundingBox.centerPoint
        val base = MapReadResult()
        base.pois.add(requireNotNull(decodeMapPoi("name=聖物寶庫\rtourism=museum", at)))
        val alias = requireNotNull(decodeMapPoi("name=聖物寶庫\rname:zh=圣物宝库\rtourism=museum", at))
        assertEquals(listOf("聖物寶庫"), mapLandmarks(base, tile, listOf(alias)).map { it.name })
    }
}
