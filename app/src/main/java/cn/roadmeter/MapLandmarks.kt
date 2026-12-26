package cn.roadmeter

import org.mapsforge.core.model.LatLong
import org.mapsforge.core.model.Tag
import org.mapsforge.core.model.Tile
import org.mapsforge.map.datastore.MapReadResult
import org.mapsforge.map.datastore.PointOfInterest
import org.mapsforge.map.datastore.Way

internal data class MapLandmark(
    val lat: Double, val lon: Double, val name: String, val kind: String, val priority: Int
)

private const val maxLandmarksPerTile = 24

private enum class LandmarkType(val kind: String, val priority: Int, val zoom: Int) {
    HOSPITAL("health", 96, 15),
    STATION("station", 94, 15),
    CAMPUS("school", 91, 15),
    PARK("park", 89, 14),
    BIKE("bike", 88, 16),
    SIGHT("sight", 85, 15),
    CIVIC("building", 84, 15),
    MALL("shop", 82, 15),
    SCHOOL("school", 79, 15),
    GROCERY("shop", 72, 16),
    OFFICE("building", 61, 16),
    LOCAL("health", 57, 17),
    HOME("building", 51, 17),
    BUILDING("building", 45, 17)
}

// The Shanghai download stores 上海博物馆 as building=yes and 上海市人民政府 as building=office.
private fun namedBuilding(value: String, name: String) = when {
    name.endsWith("人民政府") -> LandmarkType.CIVIC
    name.endsWith("博物馆") || name.endsWith("美术馆") || name.endsWith("体育馆") ||
        name.endsWith("体育中心") || name.endsWith("大剧院") -> LandmarkType.SIGHT
    name.endsWith("购物中心") || name.endsWith("百货商店") -> LandmarkType.MALL
    value == "office" || value == "commercial" -> LandmarkType.OFFICE
    value == "retail" -> LandmarkType.GROCERY
    else -> LandmarkType.BUILDING
}

// Mapsforge exports many campuses and shopping centres only as ways. Prefer a
// specific use to a generic building tag, irrespective of the order of the tags.
private fun landmarkType(tags: List<Tag>, name: String): LandmarkType? {
    var best: LandmarkType? = null
    for (tag in tags) {
        val type = when (tag.key) {
            "highway", "place", "waterway" -> return null
            "public_transport" -> if (tag.value == "station") continue else return null
            "natural" -> if (tag.value == "water") return null else continue
            "amenity" -> when (tag.value) {
                "bus_station" -> return null
                "hospital" -> LandmarkType.HOSPITAL
                "clinic", "pharmacy" -> LandmarkType.LOCAL
                "university", "college" -> LandmarkType.CAMPUS
                "school" -> LandmarkType.SCHOOL
                "townhall", "library", "theatre", "police" -> LandmarkType.CIVIC
                "drinking_water", "bicycle_repair_station" -> LandmarkType.BIKE
                "ferry_terminal" -> LandmarkType.STATION
                else -> null
            }
            "railway" -> when (tag.value) {
                "station", "halt" -> LandmarkType.STATION
                else -> return null
            }
            "leisure" -> when (tag.value) {
                "park", "garden" -> LandmarkType.PARK
                "stadium", "sports_centre" -> LandmarkType.SIGHT
                else -> null
            }
            "shop" -> when (tag.value) {
                "bicycle" -> LandmarkType.BIKE
                "mall", "department_store" -> LandmarkType.MALL
                "supermarket", "convenience", "greengrocer" -> LandmarkType.GROCERY
                else -> null
            }
            "office" -> if (tag.value == "government") LandmarkType.CIVIC else null
            "tourism" -> when (tag.value) {
                "museum", "attraction", "viewpoint", "zoo" -> LandmarkType.SIGHT
                else -> null
            }
            "historic" -> when (tag.value) {
                "castle", "monument", "memorial" -> LandmarkType.SIGHT
                else -> null
            }
            "landuse" -> when (tag.value) {
                "retail" -> LandmarkType.MALL
                "residential" -> LandmarkType.HOME
                "commercial" -> LandmarkType.OFFICE
                else -> null
            }
            "building" -> when (tag.value) {
                "no", "construction", "ruins" -> return null
                "hospital" -> LandmarkType.HOSPITAL
                "train_station" -> LandmarkType.STATION
                "school", "university", "college" -> LandmarkType.SCHOOL
                "government", "public", "civic", "library" -> LandmarkType.CIVIC
                "museum", "stadium" -> LandmarkType.SIGHT
                "supermarket" -> LandmarkType.GROCERY
                else -> namedBuilding(tag.value, name)
            }
            else -> null
        }
        if (type != null && (best == null || type.priority > best.priority)) best = type
    }
    return best
}

private val separator = Regex("""[\p{Z}\p{Cc}\p{Cf}]+""")
private val bilingualSuffix = Regex("""(?<=[一-鿿]) (?:[-/·] )?[A-Za-zÀ-ÿ]+ [A-Za-zÀ-ÿ .,'()-]+$""")

private fun cleanLandmarkName(raw: String): String? {
    if (raw.length > 256) return null
    val text = raw.replace(separator, " ").trim()
    // In the Macau download a single name can include both Chinese and Portuguese.
    val name = if (' ' in text) text.replace(bilingualSuffix, "") else text
    return name.takeIf { it.length <= 48 && it != "未命名" && it.any(Char::isLetter) }
}

private fun Way.areaCenter(): LatLong? {
    // Some named school and retail grounds arrive as open fragments at map block edges.
    val ring = latLongs.firstOrNull() ?: return null
    if (ring.size < 3) return null
    var south = ring[0].latitude
    var north = south
    var west = ring[0].longitude
    var east = west
    for (point in ring) {
        south = minOf(south, point.latitude)
        north = maxOf(north, point.latitude)
        west = minOf(west, point.longitude)
        east = maxOf(east, point.longitude)
    }
    if (east - west > 180) return null
    return LatLong((south + north) / 2, (west + east) / 2)
}

/** Reuse the renderer's decoded features. Only the tile owning a label's anchor emits it. */
@JvmOverloads
internal fun mapLandmarks(data: MapReadResult, tile: Tile, supplemental: List<PointOfInterest> = emptyList()): List<MapLandmark> {
    val zoom = tile.zoomLevel.toInt()
    if (zoom < 14) return emptyList()
    val bounds = tile.boundingBox
    val result = ArrayList<MapLandmark>(maxLandmarksPerTile)
    fun collect(tags: List<Tag>, position: LatLong?, way: Way? = null) {
        val raw = tags.firstOrNull { it.key == "name" }?.value ?: return
        val type = landmarkType(tags, raw) ?: return
        if (zoom < type.zoom || result.size == maxLandmarksPerTile && result.last().priority >= type.priority) return
        val point = position ?: way?.areaCenter() ?: return
        val lat = point.latitude
        val lon = point.longitude
        if (!(lat > bounds.minLatitude && lat <= bounds.maxLatitude &&
                lon >= bounds.minLongitude && lon < bounds.maxLongitude)) return
        val name = cleanLandmarkName(raw) ?: return
        val duplicate = result.indexOfFirst { it.name == name }
        if (duplicate >= 0) {
            if (result[duplicate].priority >= type.priority) return
            result.removeAt(duplicate)
        }
        if (result.size == maxLandmarksPerTile) result.removeAt(result.lastIndex)
        val index = result.indexOfFirst { it.priority < type.priority }
        result.add(if (index < 0) result.size else index, MapLandmark(lat, lon, name, type.kind, type.priority))
    }
    for (poi in data.pois) collect(poi.tags, poi.position)
    for (way in data.ways) collect(way.tags, way.labelPosition, way)
    // Keep the vector map's more precise position when the point index repeats the same feature.
    for (poi in supplemental) collect(poi.tags, poi.position)
    return result
}
