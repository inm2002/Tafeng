package cn.roadmeter

import org.mapsforge.core.model.LatLong
import org.mapsforge.core.model.Tag
import org.mapsforge.core.model.Tile
import org.mapsforge.map.datastore.MapReadResult
import org.mapsforge.map.datastore.PointOfInterest
import org.mapsforge.map.datastore.Way
import kotlin.math.abs
import kotlin.math.cos

internal data class MapLandmark(
    val lat: Double, val lon: Double, val name: String, val kind: String, val priority: Int
)

// Bound native/JS transfer for unusually dense imported maps. The layout engine,
// not the order of records in the file, decides what fits on the screen.
private const val maxLandmarksPerTile = 128

// The priority and first visible Leaflet zoom also apply to vector-landmarks.js.
private enum class LandmarkType(val kind: String, val priority: Int, val zoom: Int, val fallback: String? = null) {
    HOSPITAL("health", 96, 15),
    STATION("station", 94, 15),
    FERRY("ferry", 94, 15),
    CAMPUS("school", 91, 15),
    PARK("park", 89, 14),
    BIKE("bike", 88, 16),
    REPAIR("bike", 88, 16, "修车点"),
    WATER("water", 88, 16, "饮水点"),
    SIGHT("sight", 85, 15),
    CIVIC("building", 84, 15),
    MALL("shop", 82, 15),
    SCHOOL("school", 79, 15),
    BUS_STATION("bus", 75, 16),
    GROCERY("shop", 72, 16),
    TOILET("toilet", 69, 16, "卫生间"),
    BUS_STOP("bus", 66, 16),
    OFFICE("building", 61, 16),
    HOME("building", 60, 17),
    CULTURE("sight", 59, 16),
    LOCAL("health", 57, 17),
    HOTEL("hotel", 56, 16),
    BUILDING("building", 55, 17),
    BANK("bank", 49, 17),
    FOOD("food", 43, 17),
    COFFEE("coffee", 40, 17),
    SHOP("shop", 35, 17),
    GATE("gate", 28, 18),
    NUMBER("number", 15, 19)
}

// The Shanghai download stores 上海博物馆 as building=yes and 上海市人民政府 as building=office.
private fun namedBuilding(value: String, name: String) = when {
    name.endsWith("人民政府") -> LandmarkType.CIVIC
    name.endsWith("博物馆") || name.endsWith("美术馆") || name.endsWith("体育馆") ||
        name.endsWith("体育中心") || name.endsWith("大剧院") -> LandmarkType.SIGHT
    name.endsWith("购物中心") || name.endsWith("百货商店") -> LandmarkType.MALL
    value == "office" || value == "commercial" -> LandmarkType.OFFICE
    value == "hotel" -> LandmarkType.HOTEL
    value == "apartments" || value == "residential" -> LandmarkType.HOME
    value == "retail" -> LandmarkType.GROCERY
    else -> LandmarkType.BUILDING
}

private fun amenityType(value: String) = when (value) {
    "hospital" -> LandmarkType.HOSPITAL
    "clinic", "pharmacy", "dentist" -> LandmarkType.LOCAL
    "university", "college" -> LandmarkType.CAMPUS
    "school" -> LandmarkType.SCHOOL
    "townhall", "library", "theatre", "police" -> LandmarkType.CIVIC
    "drinking_water" -> LandmarkType.WATER
    "toilets" -> LandmarkType.TOILET
    "bicycle_repair_station" -> LandmarkType.REPAIR
    "ferry_terminal" -> LandmarkType.FERRY
    "bus_station" -> LandmarkType.BUS_STATION
    "bank", "atm" -> LandmarkType.BANK
    "restaurant", "fast_food", "food_court", "bar", "pub", "biergarten" -> LandmarkType.FOOD
    "cafe", "ice_cream" -> LandmarkType.COFFEE
    "cinema", "arts_centre", "place_of_worship" -> LandmarkType.CULTURE
    "marketplace" -> LandmarkType.GROCERY
    "post_office", "fire_station", "kindergarten" -> LandmarkType.BUILDING
    else -> null
}

// Mapsforge exports many campuses and shopping centres only as ways. Prefer a
// specific use to a generic building tag, irrespective of the order of the tags.
private fun landmarkType(tags: List<Tag>, name: String): LandmarkType? {
    var best: LandmarkType? = null
    var building: LandmarkType? = null
    var publicAccess = true
    for (tag in tags) {
        val type = when (tag.key) {
            "place", "waterway" -> return null
            "highway" -> if (tag.value == "bus_stop") LandmarkType.BUS_STOP else return null
            "public_transport" -> if (tag.value == "station" || tag.value == "platform") continue else return null
            "natural" -> if (tag.value == "water") return null else continue
            "indoor" -> if (tag.value == "no" || tag.value == "0") continue else return null
            "access" -> {
                if (tag.value == "no" || tag.value == "private") return null
                if (!allowsPublicUse(tag.value)) publicAccess = false
                continue
            }
            "amenity" -> amenityType(tag.value)
            "barrier" -> if (tag.value == "gate") LandmarkType.GATE else continue
            "entrance" -> if (tag.value == "no" || tag.value == "service") return null else LandmarkType.GATE
            "railway" -> when (tag.value) {
                "station", "halt" -> LandmarkType.STATION
                "subway_entrance" -> LandmarkType.GATE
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
                "bakery", "beverages", "confectionery" -> LandmarkType.COFFEE
                "no", "vacant", "closed" -> return null
                else -> LandmarkType.SHOP
            }
            "office" -> if (tag.value == "government") LandmarkType.CIVIC else LandmarkType.OFFICE
            "tourism" -> when (tag.value) {
                "museum", "attraction", "viewpoint", "zoo" -> LandmarkType.SIGHT
                "artwork", "gallery" -> LandmarkType.CULTURE
                "hotel", "guest_house", "hostel", "motel", "apartment" -> LandmarkType.HOTEL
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
                else -> {
                    building = namedBuilding(tag.value, name)
                    continue
                }
            }
            else -> null
        }
        if (type != null && (best == null || type.priority > best.priority)) best = type
    }
    if (best?.fallback != null && !publicAccess) return null
    if (best == LandmarkType.WATER && tags.any { it.key == "drinking_water" && it.value == "no" }) return null
    if (name.isBlank() && best?.fallback == null && best != LandmarkType.GATE && tags.any { it.key == "addr:housenumber" })
        return LandmarkType.NUMBER
    return best ?: building
}

/** Only these records can be labelled without a name tag. */
internal fun hasLandmarkDetail(tags: List<Tag>) = tags.any {
    it.key == "addr:housenumber" || it.key == "amenity" && amenityType(it.value)?.fallback != null ||
        it.key == "railway" && it.value == "subway_entrance"
}

private val separator = Regex("""[\p{Z}\p{Cc}\p{Cf}]+""")
private val bilingualSuffix = Regex("""(?<=[一-鿿]) (?:[-/·] )?[A-Za-zÀ-ÿ]+ [A-Za-zÀ-ÿ .,'()-]+$""")

// Do not guess addresses from numeric names or treat entrance refs as house numbers.
private val houseNumber = Regex("""[A-Za-z]?[0-9]{1,6}(?:-[0-9]{1,5})?[A-Za-z]?号?""")
private val gateCode = Regex("""[A-Za-z][0-9]?|[0-9]{1,2}[A-Za-z]?""")

// A Mapsforge feature without a base name can retain the language tag
// "en<backspace>..." after extraction. Plain names beginning with "en " are legitimate.
private val languagePrefix = Regex("""^[a-zA-Z]{2,3}(?:[-_][a-zA-Z0-9]{2,8}){0,2}\x08""")

internal fun mapLabelText(raw: String): String {
    val value = if ('\b' in raw) raw.replaceFirst(languagePrefix, "") else raw
    val text = value.replace(separator, " ").trim()
    // In the Macau download a single name can include both Chinese and Portuguese.
    return if (' ' in text) text.replace(bilingualSuffix, "") else text
}

private fun cleanLandmarkName(raw: String, type: LandmarkType): String? {
    if (raw.length > 256) return null
    if (type == LandmarkType.NUMBER) return raw.trim().takeIf(houseNumber::matches)
    val text = mapLabelText(raw)
    if (type == LandmarkType.GATE && gateCode.matches(text))
        return if (text.all(Char::isDigit)) "${text}号口" else "${text}口"
    return text.takeIf { it.length <= 48 && it != "未命名" && it.any(Char::isLetter) }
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

private fun allowsPublicUse(value: String) = value == "yes" || value == "public" || value == "permissive"

internal data class RestrictedFacility(val at: LatLong, val kind: String)

// Exports of the same OSM point in .map and online tiles can omit access and
// indoor tags. Pass only the location and kind to the common placement step.
internal fun landmarkTile(data: MapReadResult, tile: Tile, index: List<PointOfInterest>,
                          rideNames: Boolean = false): LandmarkTile {
    val restricted = if (tile.zoomLevel < 16) emptyList() else index.mapNotNull { point ->
        val amenity = point.tags.firstOrNull { it.key == "amenity" } ?: return@mapNotNull null
        val type = amenityType(amenity.value) ?: return@mapNotNull null
        if (type.fallback == null) return@mapNotNull null
        val blocked = point.tags.any {
            when (it.key) {
                "access" -> !allowsPublicUse(it.value)
                "indoor" -> it.value != "no" && it.value != "0"
                "drinking_water" -> type == LandmarkType.WATER && it.value == "no"
                else -> false
            }
        }
        if (blocked) RestrictedFacility(point.position, type.kind) else null
    }
    val roads = if (rideNames) mapRoads(data, tile) else emptyList()
    return LandmarkTile(mapLandmarks(data, tile, index), restricted = restricted, roads = roads)
}

/** A batch of validated keys for one Mapsforge region. Match the offline renderer's tile ownership. */
internal fun overlayTileLandmarks(tileKeys: List<String>, minZoom: Int, read: (Tile) -> MapReadResult?,
                                  supplemental: (Tile) -> List<PointOfInterest>,
                                  rideNames: Boolean = false): Map<String, LandmarkTile> = buildMap {
    for (key in tileKeys) {
        val (_, z, x, y) = key.split('/')
        val zoom = z.toInt()
        if (zoom < minZoom) continue
        val tile = Tile(x.toInt(), y.toInt(), zoom.toByte(), 256)
        val data = read(tile) ?: continue
        if (data.hasTileData()) put(key, landmarkTile(data, tile, supplemental(tile), rideNames))
    }
}

/** Reuse the renderer's decoded features. Only the tile owning a label's anchor emits it. */
@JvmOverloads
internal fun mapLandmarks(data: MapReadResult, tile: Tile, supplemental: List<PointOfInterest> = emptyList()): List<MapLandmark> {
    val zoom = tile.zoomLevel.toInt()
    if (zoom < 14) return emptyList()
    val bounds = tile.boundingBox
    val lonScale = cos(Math.toRadians(bounds.centerPoint.latitude))
    val result = ArrayList<MapLandmark>()
    fun collect(tags: List<Tag>, position: LatLong?, way: Way? = null) {
        val raw = tags.firstOrNull { it.key == "name" }?.value.orEmpty()
        if (raw.isBlank() && !hasLandmarkDetail(tags)) return
        val type = landmarkType(tags, raw) ?: return
        if (zoom < type.zoom || result.size == maxLandmarksPerTile && result.last().priority >= type.priority) return
        val point = position ?: way?.areaCenter() ?: return
        val lat = point.latitude
        val lon = point.longitude
        if (!(lat > bounds.minLatitude && lat <= bounds.maxLatitude &&
                lon >= bounds.minLongitude && lon < bounds.maxLongitude)) return
        val text = when {
            raw.isNotBlank() -> raw
            type == LandmarkType.NUMBER -> tags.firstOrNull { it.key == "addr:housenumber" }?.value
            type == LandmarkType.GATE -> tags.firstOrNull { it.key == "ref" }?.value
            else -> type.fallback
        } ?: return
        val name = cleanLandmarkName(text, type) ?: return
        // A .map feature and its .poi entry can differ by a few metres. Chain
        // branches, bus stops and addresses on different streets may share a name.
        val epsilon = (if (type == LandmarkType.NUMBER) 2.0 else 10.0) / 111_320.0
        val duplicate = result.indexOfFirst {
            it.name == name && abs(it.lat - lat) <= epsilon && abs(it.lon - lon) * lonScale <= epsilon
        }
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
