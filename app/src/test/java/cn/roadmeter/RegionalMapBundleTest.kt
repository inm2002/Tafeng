package cn.roadmeter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RegionalMapBundleTest {
    @Test fun placeNamesUseTheSameRegionAndDownloadHostAsRoads() {
        assertEquals(34, mapRegions.size)
        assertEquals(mapRegions.size, mapRegions.distinctBy { it.poiPath }.size)
        for (region in mapRegions) {
            assertTrue(region.poiBytes > 0)
            for (mirror in listOf(false, true)) {
                val expected = regionMapUrl(region, mirror).replace("/maps/v5/", "/pois/v4/")
                    .removeSuffix(".map") + ".poi"
                assertEquals(expected, regionPoiUrl(region, mirror))
            }
        }
        val taiwan = mapRegions.single { it.slug == "taiwan" }
        assertEquals("https://download.mapsforge.org/pois/v4/asia/taiwan.poi", regionPoiUrl(taiwan, false))
        val macau = mapRegions.single { it.slug == "macau" }
        assertEquals("https://ftp-stud.hs-esslingen.de/pub/Mirrors/download.mapsforge.org/pois/v4/asia/china/macau.poi",
            regionPoiUrl(macau, true))
        assertEquals("5.6 MB", mapSize(macau.bundleBytes))
    }

    @Test fun transferEstimatesCountBothPartsExceptWhenResumingAnAlreadyDownloadedMap() {
        val region = mapRegions.single { it.slug == "zhejiang" }
        val mib = 1024L * 1024
        assertEquals(96 * mib, region.estimatedBytes)
        assertEquals(53 * mib, region.downloadBytes(roadCached = true))
        assertEquals(149 * mib, region.downloadBytes(roadCached = false))
        assertEquals(314 * mib, neededMapSpace(region.bundleBytes, sharedVolume = true))
        assertEquals(165 * mib, neededMapSpace(region.bundleBytes, sharedVolume = false))
        val roadOnly = MapRegion("other", "其他地区", "3")
        assertEquals(roadOnly.estimatedBytes, roadOnly.bundleBytes)
        assertEquals(0L, roadOnly.downloadBytes(roadCached = true))
    }
}
