package cn.roadmeter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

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
        val school = listOf(MapLandmark(28.0, 120.5, "学校", "school", 10))
        cache["a"] = school
        cache["b"] = emptyList()
        assertSame(school, cache["a"])
        cache["c"] = emptyList()
        assertNull(cache["b"])
        assertSame(school, cache["a"])
        assertEquals(emptyList<MapLandmark>(), cache["c"])
        assertNull(LandmarkTileCache<String>(2)["a"])
    }
}
