package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class OfflinePlacesTest {
    private val west=mapRegions.first { it.slug=="zhejiang" }
    private val east=mapRegions.first { it.slug=="jiangsu" }
    private fun pack(id:String,w:Double,e:Double)=OfflineMapPack(id,"自定义 $id","",4,16,w,20.0,e,40.0,1000,false)
    private fun tile(lon:Double):TerrainTile {
        val (x,y)=pointTile(30.0,lon,12)
        return TerrainTile(x,y)
    }
    private fun at(p:RoutePoint)=when(p.lon) {
        in 119.0..<120.5 -> west
        in 120.5..123.0 -> east
        else -> null
    }
    private fun inventory(vararg files:TerrainTile,areas:List<TerrainArea> = emptyList()) =
        TerrainInventory(files.associateWith { 100L },files.toSet(),emptyList(),areas)

    @Test fun importedFilesUseGeographyInsteadOfFilenamesAndLegacyTilesDoNotRequireABasemap() {
        val explicit=pack("downloaded",118.0,130.0)
        val single=pack("custom",119.2,120.2)
        val cross=pack("boundary",120.0,121.0)
        val sea=pack("abroad",22.0,26.0)
        val place=groupOfflinePlaces(listOf(single,sea,cross,explicit),
            inventory(tile(119.8),tile(121.2),tile(24.0),tile(-80.0)),{ if(it==explicit) west else null },::at)
            .associateBy { it.key }
        assertEquals(setOf(explicit,single),place.getValue(west.slug).packs.toSet())
        assertEquals(listOf(cross),place.getValue("pack-boundary").packs)
        assertTrue(place.getValue(east.slug).packs.isEmpty())
        assertEquals(setOf(tile(24.0)),place.getValue("pack-abroad").tiles)
        assertEquals(setOf(tile(-80.0)),place.getValue("other").tiles)
        assertEquals(4,place.values.sumOf { it.tiles.size })
    }

    @Test fun importedProvinceAndAssociatedRangeShareTheSamePlaceAfterUpgrade() {
        val provincial=pack("old",118.9,120.6).copy(name="浙江")
        val misleading=pack("outside",22.0,26.0).copy(name="浙江省")
        val existing=TerrainArea("saved","常骑",TerrainBounds(119.4,29.9,119.5,30.1),"pack-old")
        val groups=groupOfflinePlaces(listOf(provincial,misleading),inventory(tile(119.8),areas=listOf(existing)),{null},::at)
        val zhejiang=groups.single { it.key==west.slug }
        assertEquals(listOf(provincial),zhejiang.packs)
        assertEquals(listOf(existing),zhejiang.areas)
        assertTrue(groups.any { it.key=="pack-outside" })
        assertFalse(groups.any { it.key=="pack-old" })
    }

    @Test fun coastalProvinceCanHaveMoreSeaThanLandInsideItsBoundingBox() {
        val pack=pack("coast",117.9206,123.9379).copy(name="zhejiang.map",south=26.59164,north=31.29078)
        fun coast(p:RoutePoint):MapRegion? = when {
            p.lon>121 || p.lat<28 && p.lon>120.4 -> null
            p.lon<119.4 && p.lat>29.8 -> east
            else -> west
        }
        val place=groupOfflinePlaces(listOf(pack),inventory(tile(120.0)),{null},::coast).single()
        assertEquals(west.slug,place.key)
        assertEquals(listOf(pack),place.packs)
    }

    @Test fun overlappingAreaTagsKeepBothEntriesAndCountBytesOnceIncludingInterruptedAndOrphanedAreas() {
        val area=TerrainArea("holder1","西岸",TerrainBounds(120.6,30.0,120.69,30.1),west.slug)
        val same=area.copy(id="holder2",name="东岸",regionId=east.slug)
        val removed=area.copy(id="abroad",name="岛屿范围",regionId="pack-old",bounds=TerrainBounds(23.0,30.0,23.2,30.1))
        val first=area.tiles.first()
        val groups=groupOfflinePlaces(emptyList(),inventory(first,areas=listOf(area,same,removed)),{null},::at).associateBy { it.key }
        assertEquals(setOf(west.slug,east.slug,"pack-old"),groups.keys)
        assertEquals(setOf(first),groups.getValue(east.slug).tiles)
        assertEquals(emptySet<TerrainTile>(),groups.getValue(west.slug).tiles)
        assertEquals(listOf(removed),groups.getValue("pack-old").areas)
        val explicit=groupOfflinePlaces(emptyList(),inventory(first,areas=listOf(area)),{null},::at)
        assertEquals(west.slug,explicit.single().key)
    }

    @Test fun overseasDateLineCenterAndUnlabelledCachedDataRemainReachable() {
        val pacific=pack("pacific",175.0,-175.0)
        val group=groupOfflinePlaces(listOf(pacific),inventory(tile(-179.9),tile(179.9)),{null},{null}).single()
        assertEquals("pack-pacific",group.key)
        assertTrue(kotlin.math.abs(group.center!!.lon)>179)
        assertEquals(2,group.tiles.size)
        val smaller=pack("local",178.0,-178.0)
        val ambiguous=groupOfflinePlaces(listOf(pacific,smaller),inventory(tile(-179.9)),{null},{null})
        assertEquals(setOf(tile(-179.9)),ambiguous.single { it.key=="other" }.tiles)
    }
}
