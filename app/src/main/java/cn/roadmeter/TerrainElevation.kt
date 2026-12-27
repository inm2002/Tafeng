package cn.roadmeter

import kotlin.math.*

internal const val terrainSourceAttributionUrl = "https://github.com/tilezen/joerd/blob/master/docs/attribution.md"
internal const val terrainTileLimit = 128
internal const val terrainAreaTileLimit = 1024
internal const val terrainTileByteLimit = 256 * 1024
internal const val terrainRiseThresholdM = 3.0
private const val terrainSpacingM = 30.0
private const val terrainPointLimit = 30_000
private const val terrainPixels = 4096 * 256

internal data class TerrainTile(val x: Int, val y: Int)
internal data class TerrainBounds(val west: Double, val south: Double, val east: Double, val north: Double)
internal data class TerrainArea(val id: String, val name: String, val bounds: TerrainBounds, val regionId: String? = null) {
    internal val manifest by lazy { terrainAreaManifest(this) }
    val tiles get() = manifest.tiles
}

/** Include the neighbouring pixel required by height interpolation at each boundary. */
internal fun terrainAreaManifest(area: TerrainArea): TerrainManifest {
    fun rejected(message: String) = TerrainManifest(emptyList(), emptySet(), message)
    val idFormat = Regex("[A-Za-z0-9_-]{1,100}")
    if (!idFormat.matches(area.id) || area.regionId?.let { !idFormat.matches(it) } == true ||
        area.name.isBlank() || area.name.length > 120 || area.name.any { it.isISOControl() })
        return rejected("地区名称或标识无效。")
    val (west, south, east, north) = area.bounds
    if (west !in -180.0..180.0 || east !in -180.0..180.0 || west == east ||
        south !in -85.05112878..85.05112878 || north !in -85.05112878..85.05112878 || south >= north ||
        west == 180.0 && east == -180.0) return rejected("请选择有效的高程范围。")
    val nw = terrainPixel(north, west)!!
    val se = terrainPixel(south, if (east < west) east + 360.0 else east)!!
    val left = floor(nw.x / 256).toInt()
    val right = Math.floorDiv(ceil(se.x).toInt(), 256)
    val top = floor(nw.y / 256).toInt().coerceIn(0,4095)
    val bottom = Math.floorDiv(ceil(se.y).toInt(), 256).coerceIn(0,4095)
    if ((right - left + 1).coerceAtMost(4096).toLong() * (bottom - top + 1) > terrainAreaTileLimit)
        return rejected("所选范围过大，请缩小范围后再下载。")
    val tiles = LinkedHashSet<TerrainTile>()
    for (y in top..bottom) for (x in left..right) tiles += TerrainTile(Math.floorMod(x,4096),y)
    return TerrainManifest(emptyList(),tiles,null)
}
internal data class TerrainPixel(val x: Double, val y: Double) {
    fun visitPixels(block: (TerrainTile, Int, Int, Double) -> Unit) {
        val left = floor(x).toInt()
        val top = floor(y).toInt()
        val fx = x - left
        val fy = y - top
        for (dy in 0..1) for (dx in 0..1) {
            val weight = (if (dx == 0) 1 - fx else fx) * (if (dy == 0) 1 - fy else fy)
            if (weight <= 1e-12) continue
            val px = Math.floorMod(left + dx, terrainPixels)
            val py = (top + dy).coerceIn(0, terrainPixels - 1)
            block(TerrainTile(px / 256, py / 256), px % 256, py % 256, weight)
        }
    }
}

internal fun terrainPixel(lat: Double, lon: Double): TerrainPixel? {
    if (!lat.isFinite() || abs(lat) > 85.05112878 || !lon.isFinite()) return null
    val x = (lon + 180) / 360 * terrainPixels - .5
    val y = (1 - asinh(tan(Math.toRadians(lat))) / PI) * .5 * terrainPixels - .5
    return TerrainPixel(x, y)
}

internal data class TerrainPosition(val distanceM: Double, val segment: Int, val pixel: TerrainPixel?)
internal data class TerrainManifest(val points: List<TerrainPosition>, val tiles: Set<TerrainTile>, val issue: String?)
/** Keeps a pending save tied to this lifetime of its course, even if the content ID is reimported. */
internal class TerrainSaveRequest

/** Sample each source at the same distances. Edge i joins vertices i-1 and i of one segment. */
internal fun sampleTerrainPath(
    course: BikeCourse,
    emit: (distanceM: Double, segment: Int, edge: Int, edgeM: Double, fraction: Double) -> Boolean
): String? {
    val oversized = "路书范围过大，可截取一段路线下载高程。"
    var total = 0.0
    var count = 0
    for ((segment, line) in course.segments.withIndex()) {
        var lastEdge = 0
        var lastLength = 0.0
        var next = total + terrainSpacingM
        for (i in 1 until line.size) {
            val a = line[i - 1]
            val b = line[i]
            val distance = 1000 * weatherDistanceKm(a.lat, a.gpsLongitude(), b.lat, b.gpsLongitude())
            if (!distance.isFinite()) return "路书包含无效坐标。"
            if (distance == 0.0) continue
            if (lastEdge == 0 && (++count > terrainPointLimit || !emit(total, segment, i, distance, 0.0))) return oversized
            val end = total + distance
            if (end > terrainPointLimit * terrainSpacingM) return oversized
            while (next < end) {
                val t = (next - total) / distance
                if (++count > terrainPointLimit || !emit(next, segment, i, distance, t)) return oversized
                next += terrainSpacingM
            }
            total = end
            lastEdge = i
            lastLength = distance
        }
        if (lastEdge != 0 && (++count > terrainPointLimit || !emit(total, segment, lastEdge, lastLength, 1.0))) return oversized
    }
    return if (count < 2 || total <= 0) "路书没有可分析的路线。" else null
}

internal fun terrainManifest(course: BikeCourse): TerrainManifest {
    val points = ArrayList<TerrainPosition>()
    val tiles = LinkedHashSet<TerrainTile>()
    val issue = sampleTerrainPath(course) { distance, segment, edge, _, t ->
        val line = course.segments[segment]
        val a = line[edge - 1]
        val b = line[edge]
        val delta = ((b.gpsLongitude() - a.gpsLongitude() + 540) % 360) - 180
        val pixel = if (t == 1.0) terrainPixel(b.lat, b.gpsLongitude())
            else terrainPixel(a.lat + (b.lat - a.lat) * t, a.gpsLongitude() + delta * t)
        pixel?.visitPixels { tile, _, _, _ -> tiles += tile }
        points += TerrainPosition(distance, segment, pixel)
        tiles.size <= terrainTileLimit
    }
    if (issue != null) return TerrainManifest(emptyList(), emptySet(), issue)
    return TerrainManifest(points, tiles, if (tiles.isEmpty()) "这条路线位于地形数据覆盖范围之外。" else null)
}

internal data class TerrainPlan(val manifest: TerrainManifest, val missingTiles: Int, val cachedBytes: Long,
    private val typicalTileBytes: Long, val routeId:String?=null, val managed:Boolean=false,
    internal val saveRequest:TerrainSaveRequest?=null, val area:TerrainArea?=null) {
    val totalTiles get() = manifest.tiles.size
    val issue get() = manifest.issue
    val canDownload get() = issue == null && totalTiles in 1..(if(area==null) terrainTileLimit else terrainAreaTileLimit)
    val maxDownloadBytes get() = missingTiles.toLong() * terrainTileByteLimit
    val maxRefreshBytes get() = totalTiles.toLong() * terrainTileByteLimit
    val estimatedDownloadBytes get() = typicalTileBytes * missingTiles
    val estimatedRefreshBytes get() = typicalTileBytes * totalTiles
}

internal data class TerrainSample(val distanceM: Double, val elevationM: Double?, val segment: Int)
internal data class TerrainClimb(val startM: Double, val endM: Double, val gainM: Double, val averageGradePct: Double)
internal data class TerrainReading(val distanceM: Double, val elevationM: Double?, val gradePct: Double?, val climbNumber: Int?)
internal class TerrainProfile(
    val samples: List<TerrainSample>, val totalAscentM: Double?, val coverage: Double, val climbs: List<TerrainClimb>,
    private val rising: DoubleArray, private val covered: DoubleArray, val fromGpx: Boolean = false
) {
    fun currentClimb(distanceM: Double) = climbs.firstOrNull { distanceM >= it.startM && distanceM < it.endM }

    /** A disconnected track can have the same mileage on both sides of a gap. */
    fun climbAhead(at: Double, segment: Int): TerrainClimb? {
        if (samples.isEmpty() || !at.isFinite() || samples[sampleIndex(at)].segment != segment) return null
        val index = climbs.binarySearchBy(at) { it.startM }
        if (index >= 0) return null
        val insert = -index - 1
        if (insert > 0 && at < climbs[insert - 1].endM) return null
        val next = climbs.getOrNull(insert) ?: return null
        if (samples[sampleIndex(next.startM)].segment != segment) return null
        return next.takeIf { remainingAscentM(at, it.startM) != null }
    }

    /** Read the plotted (smoothed) profile. Never interpolate across missing DEM cells or GPX track breaks. */
    fun readingAt(distanceM: Double): TerrainReading? {
        if (samples.isEmpty() || !distanceM.isFinite()) return null
        val at = distanceM.coerceIn(samples.first().distanceM, samples.last().distanceM)
        val index = sampleIndex(at)
        val left = samples[index]
        val next = samples.getOrNull(index + 1)?.takeIf { it.segment == left.segment && it.elevationM != null }
        val height = left.elevationM
        val elevation = when {
            at == left.distanceM -> height
            height == null || next == null -> null
            else -> height + (next.elevationM!! - height) * ((at - left.distanceM) / (next.distanceM - left.distanceM))
        }
        val previous = if (at == left.distanceM) samples.getOrNull(index - 1)?.takeIf {
            it.segment == left.segment && it.elevationM != null && it.distanceM < at
        } else null
        val from = previous ?: left
        val to = next ?: left
        val grade = if (elevation != null && to.distanceM > from.distanceM)
            (to.elevationM!! - from.elevationM!!) * 100 / (to.distanceM - from.distanceM) else null
        val climb = climbs.indexOfFirst { at >= it.startM && at <= it.endM }
        return TerrainReading(at, elevation, grade, (climb + 1).takeIf { climb >= 0 && elevation != null })
    }

    /** Last point at or before distance, including the start of a new track at a shared distance. */
    private fun sampleIndex(distance: Double): Int {
        var low = 0
        var high = samples.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (samples[mid].distanceM <= distance) low = mid + 1 else high = mid
        }
        return (low - 1).coerceAtLeast(0)
    }

    private fun interpolate(data: DoubleArray, distance: Double): Double {
        val a = sampleIndex(distance)
        if (a == samples.lastIndex || distance <= samples[a].distanceM) return data[a]
        val b = a + 1
        val fraction = (distance - samples[a].distanceM) / (samples[b].distanceM - samples[a].distanceM)
        return data[a] + (data[b] - data[a]) * fraction
    }

    fun remainingAscentM(distanceM: Double, untilM: Double): Double? {
        if (samples.isEmpty() || !distanceM.isFinite() || !untilM.isFinite()) return null
        val first = distanceM.coerceIn(samples.first().distanceM, samples.last().distanceM)
        val end = untilM.coerceIn(first, samples.last().distanceM)
        if (end <= first) return if (totalAscentM == null) null else 0.0
        if (interpolate(covered, end) - interpolate(covered, first) < end - first - .001) return null
        return (interpolate(rising, end) - interpolate(rising, first)).coerceAtLeast(0.0)
    }
}

internal fun terrainElevation(argb: Int): Double? {
    if (argb ushr 24 != 255) return null
    val meters = ((argb ushr 16) and 255) * 256.0 + ((argb ushr 8) and 255) + (argb and 255) / 256.0 - 32768
    return meters.takeIf { it in -11000.0..8900.0 }
}

/** Hysteresis rejects DEM ripple; broad summits or descents close a climb. Gaps split every calculation. */
internal fun analyzeTerrain(raw: List<TerrainSample>, fromGpx: Boolean = false): TerrainProfile {
    val samples = raw.mapIndexed { i, cur ->
        val a = raw.getOrNull(i - 1)
        val b = raw.getOrNull(i + 1)
        val height = cur.elevationM
        if (height != null && a?.segment == cur.segment && b?.segment == cur.segment &&
            a.elevationM != null && b.elevationM != null)
            cur.copy(elevationM = (a.elevationM + 2 * height + b.elevationM) * .25)
        else cur
    }
    val rises = DoubleArray(samples.size)
    val coverage = DoubleArray(samples.size)
    val climbs = ArrayList<TerrainClimb>()
    fun height(i: Int) = samples[i].elevationM!!
    fun runs(first: Int, last: Int, drop: Double, maxFlatM: Double, accept: (Int, Int) -> Unit) {
        var low = first
        var peak = first
        for (i in first + 1..last) {
            if (height(i) >= height(peak) + .01) peak = i
            if (height(i) <= height(low) || height(peak) - height(i) >= drop ||
                samples[i].distanceM - samples[peak].distanceM > maxFlatM) {
                if (peak > low && height(peak) - height(low) >= drop) accept(low, peak)
                low = i
                peak = i
            }
        }
        if (peak > low && height(peak) - height(low) >= drop) accept(low, peak)
    }
    var i = 0
    while (i < samples.size) {
        if (samples[i].elevationM == null) { i++; continue }
        val first = i
        while (i + 1 < samples.size && samples[i + 1].segment == samples[i].segment && samples[i + 1].elevationM != null) {
            i++
            coverage[i] = samples[i].distanceM - samples[i - 1].distanceM
        }
        runs(first, i, terrainRiseThresholdM, Double.POSITIVE_INFINITY) { a, b ->
            var previousHigh = height(a)
            for (j in a + 1..b) {
                val nextHigh = max(previousHigh, height(j))
                rises[j] = nextHigh - previousHigh
                previousHigh = nextHigh
            }
        }
        runs(first, i, 8.0, 180.0) { a, b ->
            val length = samples[b].distanceM - samples[a].distanceM
            val netRise = height(b) - height(a)
            val grade = 100 * netRise / length
            if (length >= 300 && netRise >= 20 && grade >= 2) {
                val ascent = (a + 1..b).sumOf { rises[it] }
                climbs += TerrainClimb(samples[a].distanceM, samples[b].distanceM, ascent, grade)
            }
        }
        i++
    }
    for (j in 1 until samples.size) { rises[j] += rises[j - 1]; coverage[j] += coverage[j - 1] }
    val distance = samples.lastOrNull()?.distanceM ?: 0.0
    val measured = coverage.lastOrNull() ?: 0.0
    return TerrainProfile(samples, rises.lastOrNull()?.takeIf { measured > 0 },
        if (distance > 0) (measured / distance).coerceIn(0.0, 1.0) else 0.0, climbs, rises, coverage, fromGpx)
}
