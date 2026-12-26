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
        point("工业公园码头", "amenity=ferry_terminal")
        point("门诊楼", "building=yes", "amenity=hospital")
        area("西门博物馆", "tourism=museum", "building=yes")
        val found = mapLandmarks(data, tile.parent.parent).associate { it.name to it.kind }
        assertEquals(mapOf("阳光小学" to "school", "吾悦广场" to "shop", "瑞安市人民政府" to "building",
            "东山" to "station", "工业公园码头" to "ferry", "门诊楼" to "health", "西门博物馆" to "sight"), found)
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
        assertEquals(2, mapLandmarks(data, z16).count { it.kind == "bike" })
        assertEquals(1, mapLandmarks(data, z16).count { it.kind == "water" })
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
        point("道路", "highway=residential", "building=yes")
        point("停车位置", "public_transport=stop_position", "building=yes")
        point("溪流", "natural=water", "leisure=garden")
        point("社区", "place=neighbourhood", "landuse=residential")
        point("\t ", "shop=bicycle")
        point("23", "building=yes")
        point("无".repeat(1000), "building=yes")
        assertEquals(listOf("仁愛 醫院" to "health", "福祥大廈" to "building"),
            mapLandmarks(data, tile).map { it.name to it.kind })
    }

    @Test fun nearbyDuplicateYieldsToTheMapAnchorButAnotherBranchSurvives() {
        val near = LatLong(middle.latitude, middle.longitude + .00001)
        val far = LatLong(middle.latitude, middle.longitude + .0006)
        point("罗森", "shop=convenience")
        point("罗森", "shop=convenience", at = far)
        val extra = PointOfInterest(0, listOf(Tag("name", "罗森"), Tag("shop", "convenience")), near)
        assertEquals(listOf(middle.longitude, far.longitude), mapLandmarks(data, tile, listOf(extra)).map { it.lon })
    }

    @Test fun everydayPlacesHaveSpecificIconsAndAppearProgressively() {
        point("东门口", "highway=bus_stop", "public_transport=platform")
        point("宁波汽车南站", "amenity=bus_station", "public_transport=station")
        point("王朝大酒店", "tourism=hotel", "building=yes")
        point("周恩来雕像", "tourism=artwork")
        point("瑞幸咖啡", "building=yes", "amenity=cafe")
        point("胡桃里", "amenity=restaurant", "building=yes")
        point("中国银行", "amenity=bank")
        point("新华书店", "shop=books")
        point("小区北门", "barrier=gate")
        val medium = mapOf("东门口" to "bus", "宁波汽车南站" to "bus", "王朝大酒店" to "hotel", "周恩来雕像" to "sight")
        val shops = mapOf("瑞幸咖啡" to "coffee", "胡桃里" to "food", "中国银行" to "bank", "新华书店" to "shop")
        assertTrue(mapLandmarks(data, tile.parent.parent).isEmpty())
        assertEquals(medium, mapLandmarks(data, tile.parent).associate { it.name to it.kind })
        assertEquals(medium + shops, mapLandmarks(data, tile).associate { it.name to it.kind })
    }

    @Test fun realHouseNumbersStayDistinctFromEntranceRefsAndNumericNames() {
        val close = Tile(tile.tileX * 4, tile.tileY * 4, 19, 256)
        val at = close.boundingBox.centerPoint
        fun raw(vararg tags: String) {
            data.pois.add(PointOfInterest(0, tags.map(::Tag), at))
        }
        raw("addr:housenumber=19号")
        raw("addr:housenumber=A12")
        raw("addr:housenumber=5-1")
        raw("addr:housenumber=来电咨询")
        raw("addr:housenumber=12345678")
        raw("addr:housenumber=1;2;3")
        raw("name=23", "building=yes")
        raw("railway=subway_entrance", "ref=A")
        raw("railway=subway_entrance", "name=1")
        raw("barrier=gate", "name=北门")
        assertTrue(mapLandmarks(data, tile).isEmpty())
        val gates = mapOf("A口" to "gate", "1号口" to "gate", "北门" to "gate")
        assertEquals(gates, mapLandmarks(data, close.parent).associate { it.name to it.kind })
        assertEquals(gates + mapOf("19号" to "number", "A12" to "number", "5-1" to "number"),
            mapLandmarks(data, close).associate { it.name to it.kind })
    }

    @Test fun crowdedTileKeepsCandidatesForLayoutAndProtectsLateArrivals() {
        repeat(90) { point("住宅楼$it", "building=apartments") }
        assertEquals(90, mapLandmarks(data, tile).size)
        repeat(100) { point("店铺$it", "shop=books") }
        point("市医院", "amenity=hospital")
        val labels = mapLandmarks(data, tile)
        assertEquals(128, labels.size)
        assertEquals("市医院", labels.first().name)
        assertTrue(labels.all { it.priority in 1..100 })
        assertTrue(labels.zipWithNext().all { it.first.priority >= it.second.priority })
    }

    @Test fun onlineOverlayUsesTheSameFeaturesAndCurrentPointIndexAsOfflineTiles() {
        area("市民公园", "leisure=park")
        point("阳光小学", "amenity=school")
        val key = "a".repeat(64) + "/17/109500/55000"
        val extra = PointOfInterest(0, listOf(Tag("name", "街角便利店"), Tag("shop", "convenience")), middle)
        fun read(points: List<PointOfInterest>) = overlayTileLandmarks(listOf(key), 14,
            { assertEquals(tile, it); data }, { assertEquals(tile, it); points })[key]?.points
        assertEquals(mapLandmarks(data, tile, listOf(extra)), read(listOf(extra)))
        assertEquals(mapLandmarks(data, tile), read(emptyList()))
    }

    @Test fun overlayDoesNotReadTheIndexForUnsupportedOrEmptyTiles() {
        val id = "a".repeat(64)
        val reads = mutableListOf<Int>()
        val result = overlayTileLandmarks(listOf("$id/14/0/0", "$id/15/1/0", "$id/15/2/0"), 15,
            { reads.add(it.tileX); if (it.tileX == 1) null else MapReadResult() },
            { error("No index lookup expected") })
        assertEquals(listOf(1, 2), reads)
        assertTrue(result.isEmpty())
    }
}
