package cn.roadmeter

import kotlin.math.*

internal enum class RouteTileCoverage { COMPLETE, PARTIAL, OVERVIEW, NONE, UNVERIFIED }

/** Conservative proof for two or more partial packs: each crossed street tile must exist locally. */
internal fun unionTileBoundsCover(west:Double,south:Double,east:Double,north:Double,packs:List<OfflineMapPack>):Boolean {
    val xCuts=(listOf(west,east)+packs.flatMap { listOf(it.west,it.east) }.filter { it>west && it<east }).distinct().sorted()
    val yCuts=(listOf(south,north)+packs.flatMap { listOf(it.south,it.north) }.filter { it>south && it<north }).distinct().sorted()
    return xCuts.zipWithNext().all { (w,e)-> yCuts.zipWithNext().all { (s,n)-> packs.any { it.contains((s+n)/2,(w+e)/2) } } }
}

/** Inspect every tile crossed by each GPX polyline at street scale. Do not bridge GPX breaks. */
internal fun routeTileCoverage(
    course: BikeCourse,
    pack: OfflineMapPack,
    checkActive: () -> Unit = {},
    hasTile: (z: Int, x: Int, y: Int) -> Boolean
): RouteTileCoverage {
    if (pack.minZoom > 20) return RouteTileCoverage.UNVERIFIED
    val zoom = 14.coerceIn(pack.minZoom, pack.maxZoom)
    val count = 1 shl zoom
    fun tileX(lon: Double) = (lon + 180.0) / 360.0 * count
    fun tileY(lat: Double): Double {
        val radians = Math.toRadians(lat.coerceIn(-85.05112878, 85.05112878))
        return ((1.0 - asinh(tan(radians)) / PI) * 0.5 * count).coerceIn(0.0, Math.nextDown(count.toDouble()))
    }
    val west = floor(tileX(pack.west)).toInt().coerceIn(0, count - 1)
    val east = floor(tileX(pack.east)).toInt().coerceIn(0, count - 1)
    val north = floor(tileY(pack.north)).toInt()
    val south = floor(tileY(pack.south)).toInt()
    val checked = HashSet<Long>()
    var hits = 0
    var missing = false
    var remainingSteps = 250_000
    fun visit(col: Int, row: Int): Boolean {
        if (--remainingSteps < 0) return false
        val x = Math.floorMod(col, count)
        val inColumns = if (west <= east) x in west..east else x >= west || x <= east
        if (row !in north..south || !inColumns) {
            missing = true
            return true
        }
        val key = (x.toLong() shl 32) or row.toLong()
        if (!checked.add(key)) return true
        checkActive()
        if (checked.size > 1024) return false
        if (hasTile(zoom, x, row)) hits++ else missing = true
        return true
    }
    for (line in course.segments) {
        var previous: RoutePoint? = null
        for ((index, p) in line.withIndex()) {
            if (index % 256 == 0) checkActive()
            if (!pack.contains(p.lat, p.gpsLongitude())) missing = true
            val x = tileX(p.gpsLongitude())
            val y = tileY(p.lat)
            val origin = previous ?: p
            previous = p
            val rawX = tileX(origin.gpsLongitude())
            // Choose the same (short) side of the date line as the route display.
            val startX = rawX + round((x - rawX) / count) * count
            val startY = tileY(origin.lat)
            var col = floor(startX).toInt()
            var row = floor(startY).toInt()
            val endCol = floor(x).toInt()
            val endRow = floor(y).toInt()
            val dx = x - startX
            val dy = y - startY
            val stepX = dx.compareTo(0.0)
            val stepY = dy.compareTo(0.0)
            if (!visit(col, row)) return RouteTileCoverage.UNVERIFIED
            while (col != endCol || row != endRow) {
                val crossX = if (col == endCol) Double.POSITIVE_INFINITY else
                    (col + (if (stepX > 0) 1 else 0) - startX) / dx
                val crossY = if (row == endRow) Double.POSITIVE_INFINITY else
                    (row + (if (stepY > 0) 1 else 0) - startY) / dy
                if (crossX <= crossY) col += stepX
                if (crossY <= crossX) row += stepY
                if (!visit(col, row)) return RouteTileCoverage.UNVERIFIED
            }
        }
    }
    return when {
        hits == 0 -> RouteTileCoverage.NONE
        pack.maxZoom < 12 && !pack.mapsforge -> RouteTileCoverage.OVERVIEW
        missing -> RouteTileCoverage.PARTIAL
        else -> RouteTileCoverage.COMPLETE
    }
}
