package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test
import org.mapsforge.core.model.BoundingBox
import org.mapsforge.core.model.LatLong
import org.mapsforge.core.model.Tag
import org.mapsforge.map.datastore.PointOfInterest
import java.io.File
import java.util.concurrent.CancellationException

class MapSupplyReaderTest {
    private val route = BikeCourse("沿河", listOf(listOf(RoutePoint(22.16, 113.54), RoutePoint(22.16, 113.55))))
    private fun search() = SupplyCorridor(route, 0.0) {}
    private fun poi(lon: Double, vararg tags: Tag, lat: Double = 22.16) =
        PointOfInterest(0, tags.toList(), LatLong(lat, lon))

    @Test fun embeddedAndIndexedPlacesUseTheSameDistanceCategoryAndDeduplication() {
        val corridor = search()
        val water = poi(113.542, Tag("amenity", "drinking_water"))
        corridor.accept(water)
        corridor.accept(water)
        corridor.accept(RoutePoint(22.16, 113.542), "amenity=drinking_water")
        corridor.accept(poi(113.546, Tag("shop", "convenience"), Tag("name", "路口小店"), lat = 22.161))
        corridor.accept(poi(113.547, Tag("shop", "supermarket"), lat = 22.163))
        val stops = corridor.stops()
        assertEquals(listOf("饮水点", "路口小店"), stops.map { it.name })
        assertEquals(0.0, stops[0].offsetM, .02)
        assertEquals(111.2, stops[1].offsetM, .1)
        assertTrue(stops[1].aheadM > stops[0].aheadM)
    }

    @Test fun embeddedTagsCannotBypassWaterAndAccessRules() {
        val corridor = search()
        for ((key, value) in listOf("access" to "private", "access" to "customers", "drinking_water" to "no")) {
            corridor.accept(poi(113.542, Tag("amenity", "drinking_water"), Tag(key, value)))
        }
        corridor.accept(poi(113.544, Tag("name", "公园\nshop=supermarket"), Tag("amenity", "park")))
        corridor.accept(poi(113.546, Tag("man_made", "water_tap")))
        assertTrue(corridor.stops().isEmpty())
        corridor.accept(poi(113.546, Tag("man_made", "water_tap"), Tag("drinking_water", "yes")))
        assertEquals(SupplyKind.WATER, corridor.stops().single().category)
    }

    @Test fun repeatedWindowsCostOneReadPerBlockAndNeverScanAcrossTheDateLine() {
        val east = BoundingBox(22.159, 179.999, 22.16, 180.0)
        val west = BoundingBox(22.159, -180.0, 22.16, -179.999)
        val blocks = supplyBlocks(listOf(east, west), 14, 10)
        assertEquals(setOf(0, 16383), blocks.map { it.tileX }.toSet())
        assertEquals(blocks, supplyBlocks(List(20) { east } + west, 14, blocks.size))
        assertThrows(IllegalArgumentException::class.java) { supplyBlocks(listOf(east, west), 14, 1) }
        val world = BoundingBox(-80.0, -180.0, 80.0, 180.0)
        assertThrows(IllegalArgumentException::class.java) { supplyBlocks(listOf(world), 17, 64) }
    }

    @Test fun cancellationBeforeOpeningTheMapIsPropagated() {
        val corridor = search()
        assertThrows(CancellationException::class.java) {
            MapSupplyReader { throw CancellationException() }.scan(File("missing.map"), corridor.windows, corridor)
        }
    }
}
