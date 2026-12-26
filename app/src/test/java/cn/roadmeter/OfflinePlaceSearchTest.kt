package cn.roadmeter

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class OfflinePlaceSearchTest {
    private val cities=OfflinePlaceIndex(parseOfflineCities(sequenceOf(
        "zhejiang\t杭州\t30.29\t120.16\t1",
        "zhejiang\t宁波\t29.86\t121.55\t2",
        "beijing\t北京\t39.90\t116.39\t3"
    )))

    private fun shippedIndex():OfflinePlaceIndex {
        val folder=listOf(File("src/main/assets/map"),File("app/src/main/assets/map")).first {it.isDirectory}
        val centers=folder.resolve("city-centers.tsv").useLines {parseOfflineCities(it)}
        return folder.resolve("place-names.tsv").useLines {OfflinePlaceIndex(centers,it)}
    }

    @Test fun provinceAndCityCanBeEnteredTogetherWithoutRepeatingTheRoadPackage() {
        for(text in listOf("杭州","杭州市","浙江省杭州市","浙江　杭州")) {
            val result=searchOfflinePlaces(text,cities)
            assertEquals("杭州",result.cities.single().name)
            assertTrue(result.regions.isEmpty())
        }
        assertTrue(searchOfflinePlaces("江苏省杭州市",cities).cities.isEmpty())
    }

    @Test fun municipalitiesAndFullProvinceNamesKeepOneResult() {
        for(text in listOf("北京市","浙江省","ZHEJIANG")) {
            val result=searchOfflinePlaces(text,cities)
            assertTrue(result.cities.isEmpty())
            assertEquals(if(text=="北京市")"北京" else "浙江",result.regions.single().name)
        }
    }

    @Test fun missingCityCentersStillAllowTheRegionalDownloadAndClearingRestoresAllPlaces() {
        assertEquals("浙江",searchOfflinePlaces("杭州",OfflinePlaceIndex(emptyList())).regions.single().name)
        assertEquals(OfflinePlaceMatches(emptyList(),emptyList()),searchOfflinePlaces("unknown",cities))
        assertEquals(OfflinePlaceMatches(emptyList(),mapRegions),searchOfflinePlaces("  ",cities))
    }

    @Test fun countyCityUsesOneProvincialBundleAndItsOwnVerifiedElevationCenter() {
        val index=shippedIndex()
        for(term in listOf("瑞安","瑞安市","浙江 瑞安","温州市瑞安市","浙江省温州市瑞安市","浙江温州瑞安")) {
            val result=searchOfflinePlaces(term,index)
            val place=result.cities.single()
            assertEquals("zhejiang",place.region.slug)
            assertEquals("温州市",place.parent)
            val center=requireNotNull(place.city).center
            assertTrue(center.lat in 27.7..27.9 && center.lon in 120.6..120.8)
            assertTrue(result.regions.isEmpty())
        }
        assertTrue(searchOfflinePlaces("福建省瑞安市",index).cities.isEmpty())
    }

    @Test fun repeatedDistrictNamesStayDistinctWithoutClaimingAFakeElevationCenter() {
        val index=shippedIndex()
        assertEquals(mapRegions.toSet(),index.locations.map {it.region}.toSet())
        assertTrue(index.locations.size>3500)
        val names=searchOfflinePlaces("西湖区",index).cities
        assertTrue(names.map {it.parent}.containsAll(listOf("杭州市","南昌市")))
        assertEquals("杭州",searchOfflinePlaces("杭州市西湖区",index).cities.single().parent.removeSuffix("市"))
        assertNull(searchOfflinePlaces("温州苍南",index).cities.single().city)
        assertEquals("北京",searchOfflinePlaces("北京市海淀区",index).cities.single().region.name)
        assertEquals("广西",searchOfflinePlaces("广西壮族自治区桂林市",index).cities.single().region.name)
        assertEquals("天津",searchOfflinePlaces("河北区",index).cities.single().region.name)
        assertEquals("承德市",searchOfflinePlaces("承德县",index).cities.single().parent)
        assertEquals("吉林市",searchOfflinePlaces("吉林市",index).cities.single().fullName)
        assertEquals("青海",searchOfflinePlaces("海南藏族自治州共和县",index).cities.single().region.name)
    }
}
