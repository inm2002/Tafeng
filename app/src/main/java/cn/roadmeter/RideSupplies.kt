package cn.roadmeter

import android.content.Context
import org.mapsforge.core.model.BoundingBox
import java.io.File
import java.util.concurrent.CancellationException
import kotlin.math.*

internal data class SupplySearch(
    val stops: List<SupplyStop>, val hasData: Boolean, val dateMs: Long?, val failed: Boolean = false
)

internal enum class SupplyKind(val label:String) {
    SHOP("便利店"), SUPERMARKET("超市"), BICYCLE("自行车店"), WATER("饮水点")
}

internal data class SupplyStop(
    val name: String, val category: SupplyKind, val point: RoutePoint, val aheadM: Double, val offsetM: Double
) {
    val kind get() = category.label
}

internal const val SUPPLY_WINDOW_M = 10_000.0
private const val radiusM = 250.0
private const val spacingM = 500.0

/** A POI is only evidence of a mapped location. Neither hours nor availability can be inferred. */
private fun supplyLabel(data: String): Pair<String, SupplyKind>? {
    if ("shop=" !in data && "amenity=" !in data && "water_tap" !in data) return null
    var shop: String? = null
    var amenity: String? = null
    var tap = false
    var potable = false
    var customers = false
    var english: String? = null
    val name = readPoiTags(data) { key, value ->
        when (key) {
            "access" -> when (value) {
                "private", "no" -> return null
                "customers" -> customers = true
            }
            "drinking_water" -> when (value) {
                "no" -> return null
                "yes" -> potable = true
            }
            "shop" -> shop = value
            "amenity" -> amenity = value
            "man_made" -> tap = value == "water_tap"
            "name:en" -> english = value
        }
    }
    val kind = when {
        shop == "convenience" -> SupplyKind.SHOP
        shop == "supermarket" -> SupplyKind.SUPERMARKET
        shop == "bicycle" -> SupplyKind.BICYCLE
        customers -> return null
        amenity == "drinking_water" || (potable && (tap || amenity == "water_point")) -> SupplyKind.WATER
        else -> return null
    }
    val label = (name ?: english)?.trim()?.takeIf { it.isNotBlank() } ?: kind.label
    return label.take(80) to kind
}

/** Use a circle enclosing each half-step plus the corridor, splitting at the antimeridian. */
private fun searchBounds(at: RoutePoint): List<BoundingBox> {
    val arc = (radiusM + spacingM / 2 + 1) / 6_371_000
    val south = max(-90.0, at.lat - Math.toDegrees(arc))
    val north = min(90.0, at.lat + Math.toDegrees(arc))
    if (south == -90.0 || north == 90.0) return listOf(BoundingBox(south, -180.0, north, 180.0))
    val width = Math.toDegrees(asin(sin(arc) / cos(Math.toRadians(at.lat))))
    val west = at.lon - width
    val east = at.lon + width
    fun box(left: Double, right: Double) = BoundingBox(south, left, north, right)
    return when {
        west < -180 -> listOf(box(west + 360, 180.0), box(-180.0, east))
        east > 180 -> listOf(box(west, 180.0), box(-180.0, east - 360))
        else -> listOf(box(west, east))
    }
}

private fun OfflineMapPack.overlaps(bounds: BoundingBox): Boolean {
    if (south > bounds.maxLatitude || north < bounds.minLatitude) return false
    val left = west <= bounds.maxLongitude
    val right = east >= bounds.minLongitude
    return if (west <= east) left && right else left || right
}

/** Work budgets are shared across map packs. Never expand dense searches into a province scan. */
internal class SupplyCorridor(course: BikeCourse, fromM: Double, private val checkActive: () -> Unit) {
    private val path = CourseWindow(course, fromM, fromM + SUPPLY_WINDOW_M, checkActive)
    val windows = path.centers(spacingM, limit = 96).flatMap(::searchBounds).distinct()
    private val candidates = ArrayList<SupplyStop>()
    private var queries = 0
    private var inspected = 0
    private var projections = 0

    fun accept(point: RoutePoint, data: String) {
        if (inspected % 64 == 0) checkActive()
        require(++inspected <= 16_384)
        val (name, kind) = supplyLabel(data) ?: return
        require(++projections <= 512)
        val hit = path.project(point, radiusM) ?: return
        candidates.add(SupplyStop(name, kind, point, hit.aheadM, hit.offsetM))
    }

    fun scan(reader: MapsforgePoi.Reader, areas: List<BoundingBox>) {
        val seen = HashSet<Long>()
        fun read(box: BoundingBox, depth: Int) {
            checkActive()
            require(++queries <= 128)
            val complete = reader.scan(box, seen) { at, tags -> accept(RoutePoint(at.latitude, at.longitude), tags) }
            if (complete) return
            require(depth < 4)
            val center = box.centerPoint
            for ((south, north) in listOf(box.minLatitude to center.latitude, center.latitude to box.maxLatitude)) {
                read(BoundingBox(south, box.minLongitude, north, center.longitude), depth + 1)
                read(BoundingBox(south, center.longitude, north, box.maxLongitude), depth + 1)
            }
        }
        areas.forEach { read(it, 0) }
    }

    fun stops(): List<SupplyStop> {
        val result = ArrayList<SupplyStop>()
        for (stop in candidates.sortedWith(compareBy({ it.aheadM }, { it.offsetM }, { it.name == it.kind }, { it.name }))) {
            if (result.none {
                it.category == stop.category && pauseDistance(it.point, stop.point) <= if (it.name == stop.name) 20 else 4
            }) result.add(stop)
        }
        return result
    }
}

/** A private read-only connection avoids blocking or altering the map renderer's tile reader. */
internal fun findRideSupplies(context: Context, course: BikeCourse, fromM: Double, checkActive: () -> Unit): SupplySearch {
    var attempted = 0
    var loaded = 0
    var oldest: Long? = null
    var failed = false
    return try {
        checkActive()
        require(fromM.isFinite() && fromM >= 0)
        val search = SupplyCorridor(course, fromM, checkActive)
        for ((pack, tiles) in OfflineMaps.installedRoadMaps(context)) {
            checkActive()
            val file = File(tiles.parentFile, MapsforgePoi.FILE_NAME)
            if (!file.isFile) continue
            val areas = search.windows.filter(pack::overlaps)
            if (areas.isEmpty()) continue
            if (++attempted > 8) { failed = true; break }
            val reader = MapsforgePoi.open(file)
            if (reader == null) { failed = true; continue }
            try {
                reader.use {
                    val date = it.dataDateMs()
                    oldest = if (loaded == 0) date else oldest?.let { prior -> date?.coerceAtMost(prior) }
                    loaded++
                    search.scan(it, areas)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                // A broken regional index must not hide results already read in another province.
                failed = true
            }
        }
        checkActive()
        SupplySearch(search.stops(), loaded > 0, oldest, failed)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: RuntimeException) {
        SupplySearch(emptyList(), loaded > 0, oldest, failed = true)
    }
}
