package cn.roadmeter

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.sinh

internal data class OfflinePlace(
    val key: String,
    val title: String,
    val region: MapRegion?,
    val packs: List<OfflineMapPack> = emptyList(),
    val tiles: Set<TerrainTile> = emptySet(),
    val center: RoutePoint? = null,
    val areas: List<TerrainArea> = emptyList()
) {
    /** A shared tile occupies space once but can provide coverage in multiple saved areas. */
    fun coverageTiles(inventory:TerrainInventory):Set<TerrainTile> = buildSet {
        addAll(tiles.intersect(inventory.usable))
        for(area in areas)area.tiles.filterTo(this,inventory.usable::contains)
    }
}

internal fun offlinePlaces(packs: List<OfflineMapPack>, inventory: TerrainInventory,
    origin: (OfflineMapPack) -> MapRegion?, index: MapRegionIndex): List<OfflinePlace> =
    groupOfflinePlaces(packs,inventory,origin,index::at)

internal fun TerrainTile.geographicCenter() = RoutePoint(
    Math.toDegrees(atan(sinh(PI * (1.0 - 2.0 * (y + .5) / 4096)))),
    (x + .5) * 360.0 / 4096 - 180
)

private fun locationInBounds(west:Double,south:Double,east:Double,north:Double,x:Double,y:Double):RoutePoint {
    val width = if(east >= west) east-west else 360+east-west
    val lon = west + width*x
    return RoutePoint(south+(north-south)*y, if(lon>180) lon-360 else lon)
}

internal fun OfflineMapPack.namesRegion(region:MapRegion):Boolean {
    val nameWithoutFileType=name.trim().removeSuffix(".map")
    return region.name==nameWithoutFileType.removeSuffix("省").removeSuffix("市") ||
        region.slug.equals(nameWithoutFileType,true)
}

internal fun groupOfflinePlaces(packs: List<OfflineMapPack>, inventory: TerrainInventory,
    origin: (OfflineMapPack) -> MapRegion?, at: (RoutePoint) -> MapRegion?): List<OfflinePlace> {
    data class Group(val key:String,val title:String,val region:MapRegion?, val center:RoutePoint,
        val packs:MutableList<OfflineMapPack> = mutableListOf(),val tiles:MutableSet<TerrainTile> = linkedSetOf(),
        val areas:MutableList<TerrainArea> = mutableListOf())
    val groups=mutableMapOf<String,Group>()
    fun province(region:MapRegion,center:RoutePoint) = groups.getOrPut(region.slug) {
        Group(region.slug,region.name,region,center)
    }
    fun other(center:RoutePoint) = groups.getOrPut("other") { Group("other","其他地区",null,center) }
    val imports=mutableListOf<Pair<OfflineMapPack,Group>>()
    val packGroups=mutableMapOf<String,Group>()
    for(pack in packs.sortedBy { it.id }) {
        fun sample(x:Double,y:Double) = locationInBounds(pack.west,pack.south,pack.east,pack.north,x,y)
        val center=sample(.5,.5)
        val region=origin(pack) ?: run {
            val middle=at(center)
            val named=mapRegions.firstOrNull(pack::namesRegion)
            // The Zhejiang release includes offshore islands, so much of its bounding box is sea.
            // Count land samples, require a majority, and keep ambiguous imports independent.
            val matchesName=if(named==null || middle!=named)false else {
                val grid=listOf(.2,.35,.5,.65,.8)
                val land=grid.flatMap { x -> grid.mapNotNull { y->at(sample(x,y)) } }
                val inside=land.count { it==named }
                inside>=3 && inside*2>land.size
            }
            if(matchesName) named else middle?.takeIf { candidate ->
                listOf(0.0,.5,1.0).all { x->listOf(0.0,.5,1.0).all { y->at(sample(x,y))==candidate } }
            }
        }
        val group=region?.let { province(it,center) } ?: groups.getOrPut("pack-${pack.id}") {
            Group("pack-${pack.id}",pack.name,null,center)
        }
        packGroups["pack-${pack.id}"]=group
        group.packs.add(pack)
        if(region==null) imports+=pack to group
    }
    fun byLocation(point:RoutePoint):Group {
        at(point)?.let { return province(it,point) }
        // A broad imported file may overlap several smaller files. Do not assign
        // unlabelled terrain to an arbitrary one when coverage is ambiguous.
        return imports.singleOrNull { (pack,_) -> pack.contains(point.lat,point.lon) }?.second ?: other(point)
    }
    val claims=mutableMapOf<TerrainTile,MutableSet<String>>()
    for(area in inventory.areas.sortedBy { it.id }) {
        val b=area.bounds
        val center=locationInBounds(b.west,b.south,b.east,b.north,.5,.5)
        val key=area.regionId
        val catalog=mapRegions.firstOrNull { it.slug==key }
        val group=when {
            catalog!=null -> province(catalog,center)
            key=="other" -> other(center)
            key!=null && key.startsWith("pack-") -> packGroups[key] ?: groups.getOrPut(key) { Group(key,area.name,null,center) }
            else -> byLocation(center)
        }
        group.areas+=area
        for(tile in area.tiles) if(tile in inventory.sizes) claims.getOrPut(tile) { sortedSetOf() }.add(group.key)
    }
    for(tile in inventory.sizes.keys.sortedWith(compareBy({ it.y }, { it.x }))) {
        val point=tile.geographicCenter()
        val claim=claims[tile]
        val group=when {
            claim.isNullOrEmpty() -> byLocation(point)
            claim.size==1 -> groups.getValue(claim.first())
            else -> groups.getValue(at(point)?.slug?.takeIf { it in claim } ?: claim.first())
        }
        group.tiles.add(tile)
    }
    return groups.values.sortedWith(compareBy({it.key=="other"}, {it.title}, {it.key})).map {
        OfflinePlace(it.key,it.title,it.region,it.packs.sortedWith(compareBy({ p->p.name }, { p->p.id })),it.tiles,it.center,
            it.areas.sortedWith(compareBy({ a->a.name },{ a->a.id })))
    }
}
