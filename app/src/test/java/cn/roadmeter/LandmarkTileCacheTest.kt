package cn.roadmeter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.mapsforge.core.model.Rectangle
import org.mapsforge.core.model.Tile

class LandmarkTileCacheTest {
    private val id = "abc0".repeat(16)

    @Test fun requestsAcceptOnlyBoundedCanonicalTileKeys() {
        val keys = List(32) { "$id/21/2097151/$it" }
        assertEquals(keys, landmarkTileKeys(keys.joinToString(",")))
        assertEquals(keys.take(1), landmarkTileKeys("${keys[0]},${keys[0]}"))
        assertNull(landmarkTileKeys((keys + keys.first()).joinToString(",")))
        for (query in listOf(null, "", "a/15/0/0", "$id/22/0/0", "$id/15/32768/0",
                "$id/10/3/1024", "$id/07/1/0", "$id/0/0/0,", "$id/14/1/2/../3")) {
            assertNull(query, landmarkTileKeys(query))
        }
    }

    @Test fun cacheHitsRefreshRecencyAndEmptyTilesDifferFromMisses() {
        val cache = LandmarkTileCache<String>(2)
        val school = LandmarkTile(listOf(MapLandmark(28.0, 120.5, "学校", "school", 10)))
        cache["a"] = school
        cache["b"] = LandmarkTile(emptyList())
        assertSame(school, cache["a"])
        cache["c"] = LandmarkTile(emptyList())
        assertNull(cache["b"])
        assertSame(school, cache["a"])
        assertEquals(LandmarkTile(emptyList()), cache["c"])
        assertNull(LandmarkTileCache<String>(2)["a"])
    }

    @Test fun printedRoadLabelsKeepTheirPositionAtEveryBitmapResolution() {
        for (pixels in listOf(256, 384, 512, 768)) {
            val tile = Tile(110012, 54083, 17, pixels)
            val x = tile.origin.x
            val y = tile.origin.y
            val scale = pixels / 256.0
            val printed = Rectangle(x - scale * 10, y + scale * 12, x + scale * 46, y + scale * 24)
            assertEquals(Rectangle(-10.0, 12.0, 46.0, 24.0), tile.labelBox(printed))
        }
    }

    @Test fun onlyOverlayRequestsRequireLandmarkZoomAndRemainBounded() {
        val low = "$id/13/0/0"
        val first = "$id/14/16383/16383"
        val keys = List(32) { "$id/21/2097151/$it" }
        assertEquals(listOf(low), landmarkTileKeys(low))
        assertNull(landmarkTileKeys("$first,$low", overlay = true))
        assertEquals(listOf(first), landmarkTileKeys("$first,$first", overlay = true))
        assertEquals(keys, landmarkTileKeys(keys.joinToString(","), overlay = true))
        assertNull(landmarkTileKeys((keys + first).joinToString(","), overlay = true))
        for (invalid in listOf("$id/14/16384/0", "$id/22/1/0", "../$first", "$id/14/0/-1")) {
            assertNull(landmarkTileKeys(invalid, overlay = true))
        }
    }
}
