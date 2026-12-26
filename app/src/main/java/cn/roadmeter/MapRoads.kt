package cn.roadmeter

import org.mapsforge.core.model.LineSegment
import org.mapsforge.core.model.Point
import org.mapsforge.core.model.Rectangle
import org.mapsforge.core.model.Tile
import org.mapsforge.map.datastore.MapReadResult
import org.mapsforge.map.datastore.Way
import kotlin.math.abs

internal const val rideNamesZoom = 16
private const val maxRoadParts = 96
private const val maxRoadVertices = 640

/** One continuous part. Coordinates are interleaved latitude, longitude in travel order. */
internal data class MapRoad(val name: String, val kind: String, val layer: Int, val coords: List<Double>)

private data class RoadSource(val way: Way, val name: String, val kind: String, val layer: Int, val priority: Int)

// Keep through streets and cycleways ahead of driveways on exceptionally dense imports.
// A named motorway can still be drawn for orientation, never treated as a cycle route.
private fun Way.roadSource(): RoadSource? {
    val kind = tags.firstOrNull { it.key == "highway" }?.value ?: return null
    val priority = when (kind) {
        "cycleway", "primary", "secondary", "tertiary" -> 4
        "residential", "living_street", "unclassified", "road", "pedestrian" -> 3
        "motorway", "trunk", "primary_link", "secondary_link", "tertiary_link", "trunk_link", "motorway_link" -> 2
        "path", "track", "service", "footway" -> 1
        else -> return null
    }
    fun tag(key: String) = tags.firstOrNull { it.key == key }?.value
    val bicycle = tag("bicycle")
    if (tag("area") == "yes" || tag("motorroad") == "yes" ||
        bicycle == "no" || bicycle == "private" || bicycle == "use_sidepath" || bicycle == "dismount") return null
    if (bicycle != "yes" && bicycle != "designated" && bicycle != "permissive" && bicycle != "official") {
        if (kind == "footway" || tag("access") in closedAccess || tag("vehicle") in closedAccess) return null
    }
    fun label(key: String) = tag(key)?.takeIf { it.length <= 256 }?.let(::mapLabelText)
        ?.takeIf { it.length <= 64 && it != "未命名" && it.any(Char::isLetterOrDigit) }
    val name = label("name") ?: label("ref") ?: ""
    // Mapsforge Way.layer stores OSM layer + 5. Some bridges/tunnels have only a flag.
    val level = (layer.toInt() - 5).coerceIn(-5, 5)
    val signed = when {
        level != 0 -> level
        tag("bridge")?.let { it != "no" && it != "0" } == true -> 1
        tag("tunnel")?.let { it != "no" && it != "0" } == true -> -1
        else -> 0
    }
    return RoadSource(this, name, kind, signed, if (name.isEmpty()) priority else priority + 4)
}

private val closedAccess = setOf("no", "private", "customers", "delivery", "agricultural", "forestry")

/** MapFile can return whole ways for several adjacent overzoomed tiles. Clip each
 * segment, including those with both endpoints outside. Never join across a gap. */
internal fun mapRoads(data: MapReadResult, tile: Tile): List<MapRoad> {
    if (tile.zoomLevel < rideNamesZoom) return emptyList()
    val sources = data.ways.mapNotNull { it.roadSource() }.sortedByDescending { it.priority }
    if (sources.isEmpty()) return emptyList()
    val bounds = tile.boundingBox
    val clip = Rectangle(bounds.minLongitude, bounds.minLatitude, bounds.maxLongitude, bounds.maxLatitude)
    val result = ArrayList<MapRoad>()
    val coords = DoubleArray(maxRoadVertices * 2)
    var remaining = maxRoadVertices
    for (road in sources) {
        for (line in road.way.latLongs) {
            var size = 0
            fun finish() {
                if (size == 0) return
                result.add(MapRoad(road.name, road.kind, road.layer, coords.copyOf(size).asList()))
                remaining -= size / 2
                size = 0
            }
            for (i in 1 until line.size) {
                val a = line[i - 1]
                val b = line[i]
                if (a == b) continue
                if (!a.latitude.isFinite() || !b.latitude.isFinite() ||
                    !a.longitude.isFinite() || !b.longitude.isFinite() || abs(a.longitude - b.longitude) > 180) {
                    finish()
                    continue
                }
                val segment = LineSegment(Point(a.longitude, a.latitude), Point(b.longitude, b.latitude))
                    .clipToRectangle(clip)
                if (segment == null || segment.start == segment.end) {
                    finish()
                    continue
                }
                val start = segment.start
                if (size > 0 && (coords[size - 2] != start.y || coords[size - 1] != start.x)) finish()
                if (remaining < 2 || result.size >= maxRoadParts) return result
                if (size == 0) {
                    coords[size++] = start.y
                    coords[size++] = start.x
                }
                coords[size++] = segment.end.y
                coords[size++] = segment.end.x
                if (size == remaining * 2) {
                    finish()
                    return result
                }
            }
            finish()
        }
    }
    return result
}
