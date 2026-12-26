package cn.roadmeter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mapsforge.core.model.LatLong
import org.mapsforge.core.model.Tag
import org.mapsforge.core.model.Tile
import org.mapsforge.map.datastore.MapReadResult
import org.mapsforge.map.datastore.PointOfInterest
import org.mapsforge.map.datastore.Way

class MapLandmarksTest {
    private val tile = Tile(109_500, 55_000, 17, 256)
    private val middle = tile.boundingBox.centerPoint
    private val data = MapReadResult()
    private fun point(name: String, vararg tags: String, at: LatLong = middle) {
        data.pois.add(PointOfInterest(0, tags.map(::Tag) + Tag("name", name), at))
    }
    private fun area(name: String, vararg tags: String, anchor: LatLong? = null) {
        val p = middle
        val openRing = arrayOf(p, LatLong(p.latitude + .0001, p.longitude - .0001),
            LatLong(p.latitude - .0001, p.longitude + .0001))
        data.ways.add(Way(0, tags.map(::Tag) + Tag("name", name), arrayOf(openRing), anchor))
    }

    @Test fun downloadedMapUsesWaysForSchoolsAndShoppingAreas() {
        area("阳光小学", "amenity=school")
        area("吾悦广场", "landuse=retail")
        area("瑞安市人民政府", "building=yes")
        point("东山", "railway=station", "station=subway")
        point("门诊楼", "building=yes", "amenity=hospital")
        area("西门博物馆", "tourism=museum", "building=yes")
        val found = mapLandmarks(data, tile.parent.parent).associate { it.name to it.kind }
        assertEquals(mapOf("阳光小学" to "school", "吾悦广场" to "shop", "瑞安市人民政府" to "building",
            "东山" to "station", "门诊楼" to "health", "西门博物馆" to "sight"), found)
    }

    @Test fun preservesOldParkAndBikeZoomAndDefersResidentialNames() {
        area("市民公园", "leisure=park")
        point("饮水处", "amenity=drinking_water")
        point("修车点", "amenity=bicycle_repair_station")
        point("车店", "shop=bicycle")
        area("南汇锦园", "landuse=residential")
        val z16 = tile.parent
        assertTrue(mapLandmarks(data, z16.parent.parent.parent).isEmpty())
        assertEquals("park", mapLandmarks(data, z16.parent.parent).single().kind)
        assertEquals("park", mapLandmarks(data, z16.parent).single().kind)
        assertEquals(3, mapLandmarks(data, z16).count { it.kind == "bike" })
        assertEquals(4, mapLandmarks(data, z16).size)
        assertEquals(5, mapLandmarks(data, tile).size)
    }

    @Test fun prominentNamesWithGenericTagsRemainVisibleAtCityZoom() {
        area("上海博物馆", "building=yes")
        area("上海市人民政府", "building=office")
        area("锦江国际购物中心", "building=retail")
        area("普通住宅", "building=yes")
        assertEquals(mapOf("上海博物馆" to "sight", "上海市人民政府" to "building", "锦江国际购物中心" to "shop"),
            mapLandmarks(data, tile.parent.parent).associate { it.name to it.kind })
    }

    @Test fun labelPositionWinsAndAdjacentTilesOwnBoundaryOnlyOnce() {
        val edge = LatLong(middle.latitude, tile.boundingBox.maxLongitude)
        area("体育中心", "leisure=sports_centre", anchor = edge)
        assertTrue(mapLandmarks(data, tile).isEmpty())
        val label = mapLandmarks(data, tile.right).single()
        assertEquals(edge.longitude, label.lon, 0.0)
        assertEquals(edge.latitude, label.lat, 0.0)
    }

    @Test fun removesNoiseAndKeepsBestOfDuplicateNames() {
        point(" 福祥大廈  Edifício Fuk Cheong ", "building=yes")
        point(" 仁愛\u200B 醫院 ", "building=yes")
        area("仁愛 醫院", "amenity=hospital")
        point("公交", "highway=bus_stop", "building=yes")
        point("客运", "amenity=bus_station")
        point("溪流", "natural=water", "leisure=garden")
        point("社区", "place=neighbourhood", "landuse=residential")
        point("\t ", "shop=bicycle")
        point("23", "building=yes")
        point("无".repeat(1000), "building=yes")
        assertEquals(listOf("仁愛 醫院" to "health", "福祥大廈" to "building"),
            mapLandmarks(data, tile).map { it.name to it.kind })
    }

    @Test fun crowdedTileKeepsTheHospitalEvenWhenItArrivesLast() {
        repeat(90) { point("住宅楼$it", "building=apartments") }
        point("市医院", "amenity=hospital")
        val labels = mapLandmarks(data, tile)
        assertEquals(24, labels.size)
        assertEquals("市医院", labels.first().name)
        assertTrue(labels.all { it.priority in 1..100 })
        assertTrue(labels.zipWithNext().all { it.first.priority >= it.second.priority })
    }
}
