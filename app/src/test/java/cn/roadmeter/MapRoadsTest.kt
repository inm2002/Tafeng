package cn.roadmeter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mapsforge.core.model.LatLong
import org.mapsforge.core.model.Tag
import org.mapsforge.core.model.Tile
import org.mapsforge.map.datastore.MapReadResult
import org.mapsforge.map.datastore.Way

class MapRoadsTest {
    private val tile = Tile(54_750, 27_500, 16, 256)
    private val box = tile.boundingBox
    private val center = box.centerPoint
    private val north = LatLong(center.latitude + .0001, center.longitude)
    private val data = MapReadResult()
    private fun road(vararg tags: String, layer: Int = 5,
                     lines: Array<Array<LatLong>> = arrayOf(arrayOf(center, north))) {
        data.ways.add(Way(layer.toByte(), tags.map(::Tag), lines, null))
    }

    @Test fun rideOverlayReusesTheDecodedTileAndKeepsOrdinaryPagesUnchanged() {
        road("highway=cycleway", "name=环湖绿道")
        val key = "1".repeat(64) + "/16/54750/27500"
        var reads = 0
        val overlay = overlayTileLandmarks(listOf(key), 14, {
            reads++
            data
        }, { emptyList() }, rideNames = true)
        val rendered = landmarkTile(data, Tile(tile.tileX, tile.tileY, 16, 768), emptyList(), rideNames = true)
        assertEquals(1, reads)
        assertEquals(rendered, overlay.getValue(key))
        assertEquals("环湖绿道", rendered.roads.single().name)
        assertTrue(landmarkTile(data, tile, emptyList()).roads.isEmpty())
        assertTrue(landmarkTile(data, tile.parent, emptyList(), rideNames = true).roads.isEmpty())
    }

    @Test fun signedLayersAndCleanNamesRetainDistinctWays() {
        road("highway=primary", "name=中山路", "ref=G123")
        road("highway=primary", "name=中山路", "bridge=yes", layer = 7)
        road("highway=secondary", "name=地下通道", "tunnel=yes", layer = 3)
        road("highway=cycleway", "name=en\bRiver\tPath", "bridge=yes")
        road("highway=tertiary", "tunnel=yes", "ref=S222")
        road("highway=residential")
        val roads = mapRoads(data, tile)
        assertEquals(listOf(0, 2), roads.filter { it.name == "中山路" }.map { it.layer }.sorted())
        assertEquals(-2, roads.single { it.name == "地下通道" }.layer)
        assertEquals(1, roads.single { it.name == "River Path" }.layer)
        assertEquals(-1, roads.single { it.name == "S222" }.layer)
        assertEquals("residential", roads.single { it.name.isEmpty() }.kind)
    }

    @Test fun filtersAreasRestrictedRoadsAndNonRoads() {
        road("highway=pedestrian", "area=yes")
        road("highway=construction")
        road("highway=steps")
        road("highway=footway")
        road("highway=service", "access=private")
        road("highway=path", "bicycle=no")
        road("railway=rail")
        road("highway=footway", "bicycle=designated", "name=共用道")
        road("highway=service", "vehicle=no", "bicycle=yes", "name=北街")
        assertEquals(setOf("共用道", "北街"), mapRoads(data, tile).map { it.name }.toSet())
    }

    @Test fun clipsLongCrossingsEvenWithoutAnyVertexInTheTile() {
        val west = LatLong(center.latitude, box.minLongitude - .001)
        val east = LatLong(center.latitude, box.maxLongitude + .001)
        road("highway=primary", "name=解放路", lines = arrayOf(arrayOf(west, east)))
        val path = mapRoads(data, tile).single().coords
        assertEquals(listOf(center.latitude, box.minLongitude, center.latitude, box.maxLongitude), path)
        val next = mapRoads(data, tile.right).single().coords
        assertEquals(path.takeLast(2), next.take(2))
        assertTrue(mapRoads(data, tile.left.left).isEmpty())
    }

    @Test fun neverBridgesGapsAtTileEdgesOrBetweenParts() {
        val east = LatLong(center.latitude, box.maxLongitude + .001)
        val northEast = LatLong(north.latitude, east.longitude)
        val west = LatLong(center.latitude, center.longitude - .0001)
        road("highway=path", lines = arrayOf(
            arrayOf(center, center, east, northEast, north),
            arrayOf(west, north),
            arrayOf(north, north)
        ))
        val parts = mapRoads(data, tile)
        assertEquals(3, parts.size)
        assertTrue(parts.all { it.coords.size == 4 })
        assertEquals(listOf(center.latitude, box.maxLongitude), parts[0].coords.takeLast(2))
        assertEquals(listOf(north.latitude, box.maxLongitude), parts[1].coords.take(2))
        assertEquals(listOf(west.latitude, west.longitude), parts[2].coords.take(2))
    }

    @Test fun boundedTransferProtectsLateNamedStreetsAndNeverSendsHalfACoordinate() {
        repeat(200) { road("highway=service") }
        road("highway=primary", "name=城东路")
        val crowded = mapRoads(data, tile)
        assertTrue(crowded.size <= 96)
        assertEquals("城东路", crowded.first().name)
        data.ways.clear()
        val detailed = Array(2_000) { LatLong(center.latitude + it * .0000005, center.longitude) }
        road("highway=cycleway", lines = arrayOf(detailed))
        val path = mapRoads(data, tile).single().coords
        assertTrue(path.size in 4..1280 && path.size % 2 == 0)
        assertEquals(detailed[path.size / 2 - 1].latitude, path[path.size - 2], 0.0)
    }
}
