package cn.roadmeter

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class OfflineCitiesTest {
    @Test fun shippedSearchCentersIncludeCoastsAndMunicipalities() {
        val relative="src/main/assets/map/city-centers.tsv"
        val file=listOf(File(relative),File("app/$relative")).first { it.isFile }
        val cities=file.useLines { parseOfflineCities(it) }
        val expected=mapOf("杭州" to "zhejiang","深圳" to "guangdong","厦门" to "fujian",
            "重庆" to "chongqing","澳门" to "macau","花莲" to "taiwan")
        for((city,slug) in expected) assertEquals(slug,cities.single { it.name==city }.region.slug)
        assertEquals(mapRegions.toSet(),cities.map { it.region }.toSet())
        val hz=cities.single { it.name=="杭州" }
        assertTrue(hz.center.lat in 30.2..30.4 && hz.center.lon in 120.1..120.25)
    }

    @Test fun invalidRowsDoNotEraseValidCoordinatesOrCreateDuplicateCities() {
        val good="zhejiang\t杭州\t30.29365\t120.16142\t1808926"
        val result=parseOfflineCities(sequenceOf(good,good,good.replace("zhejiang","unknown"),
            good.replace("30.29365","NaN"),good.replace("120.16142","181"),""))
        assertEquals(listOf("杭州"),result.map { it.name })
    }

    @Test fun quickAreaIsAbout24kmAcrossAndWrapsAtTheDateLine() {
        for (center in listOf(RoutePoint(30.29365,120.16142),RoutePoint(51.0,179.98))) {
            val bounds=cityTerrainBounds(center)
            assertEquals(24.0,weatherDistanceKm(center.lat,bounds.west,center.lat,bounds.east),.05)
            assertEquals(24.0,weatherDistanceKm(bounds.south,center.lon,bounds.north,center.lon),.05)
            if(center.lon>179)assertTrue(bounds.east<bounds.west)
            assertTrue(TerrainArea("test","测试",bounds).tiles.size in 1..64)
        }
    }
}
