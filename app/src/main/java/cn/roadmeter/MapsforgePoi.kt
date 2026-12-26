package cn.roadmeter

import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import org.mapsforge.core.model.BoundingBox
import org.mapsforge.core.model.LatLong
import org.mapsforge.core.model.Tag
import org.mapsforge.core.model.Tile
import org.mapsforge.map.datastore.PointOfInterest
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs

/** Optional Mapsforge v4 place index. The vector map remains usable on any index failure. */
internal object MapsforgePoi {
    const val FILE_NAME = "landmarks.poi"

    fun open(file: File): Reader? = try {
        if (!file.isFile) null else Reader(SQLiteDatabase.openDatabase(file.path, null,
            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            DatabaseErrorHandler { /* A damaged index must not delete the installed file. */ }))
    } catch (_: RuntimeException) { null }

    fun validate(file: File, pack: OfflineMapPack): Boolean = try {
        pack.mapsforge && open(file)?.use { it.valid(file.length(), pack) } == true
    } catch (_: RuntimeException) { false }

    class Reader(private val db: SQLiteDatabase) : Closeable {
        private val index = PoiIndex(::readRTree, ::node)
        // One owner per reader. Adjacent map tiles or route windows share upper nodes.
        private val nodes = object : LinkedHashMap<Long, ByteArray>(64, .75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?) = size > 64
        }
        private var failed = false

        private fun readRTree(bounds: BoundingBox, limit: Int): Map<Long, LatLong> {
            val args = arrayOf(bounds.minLatitude.toString(), bounds.maxLatitude.toString(),
                bounds.minLongitude.toString(), bounds.maxLongitude.toString(), limit.toString())
            return db.rawQuery(RTREE_QUERY, args).use { rows ->
                buildMap {
                    while (rows.moveToNext()) put(rows.getLong(0), LatLong(rows.getDouble(1), rows.getDouble(2)))
                }
            }
        }

        private fun node(id: Long): ByteArray = nodes.getOrPut(id) {
            db.rawQuery("SELECT data FROM poi_index_node WHERE nodeno=? AND length(data) BETWEEN 4 AND 1228",
                arrayOf(id.toString())).use {
                require(it.moveToFirst())
                it.getBlob(0)
            }
        }

        private fun value(sql: String) = db.compileStatement(sql).use { it.simpleQueryForString() }

        fun dataDateMs(): Long? = db.rawQuery("SELECT value FROM metadata WHERE name='date' LIMIT 1", null).use {
            if (it.moveToFirst()) it.getString(0)?.toLongOrNull()?.takeIf { date -> date > 0 } else null
        }

        internal fun valid(bytes: Long, pack: OfflineMapPack): Boolean {
            if (bytes <= 0 || value("PRAGMA page_count").toLong() * db.pageSize != bytes) return false
            if (value("SELECT value FROM metadata WHERE name='version'") != "4") return false
            if (!poiRegionMatches(value("SELECT value FROM metadata WHERE name='bounds'"), pack)) return false
            val bounds = BoundingBox(pack.south, pack.west, pack.north, pack.east)
            val first = index.positions(bounds, 1).keys.firstOrNull() ?: return false
            return db.rawQuery("SELECT 1 FROM poi_data WHERE id=? AND data IS NOT NULL",
                arrayOf(first.toString())).use { it.moveToFirst() }
        }

        private fun read(positions: Map<Long, LatLong>, visit: (LatLong, String) -> Unit) {
            if (positions.isEmpty()) return
            val args = positions.keys.map { it.toString() }.toTypedArray()
            val sql = "SELECT id,data FROM poi_data WHERE id IN (" +
                args.joinToString(",") { "?" } + ") AND length(data) BETWEEN 1 AND 8192"
            db.rawQuery(sql, args).use { rows ->
                while (rows.moveToNext()) {
                    val point = positions[rows.getLong(0)] ?: continue
                    visit(point, rows.getString(1))
                }
            }
        }

        /** A dense window must be split by the caller. Never truncate to an arbitrary set of IDs. */
        fun scan(bounds: BoundingBox, seen: MutableSet<Long>, visit: (LatLong, String) -> Unit): Boolean {
            val positions = index.positions(bounds, 513, strict = true)
            if (positions.size > 512) return false
            read(positions.filterKeys { seen.add(it) }, visit)
            return true
        }

        fun points(tile: Tile): List<PointOfInterest> {
            if (failed || tile.zoomLevel < 14) return emptyList()
            return try {
                buildList {
                    // The index is not ordered by cartographic importance. In city
                    // centres, filter a larger bounded sample before selecting labels.
                    read(index.positions(tile.boundingBox, 512)) { point, data -> decodeMapPoi(data, point)?.let { add(it) } }
                }
            } catch (_: RuntimeException) {
                failed = true
                emptyList()
            }
        }

        override fun close() = db.close()
    }
}

// Keep the inner predicates indexable. The outer filter uses the same half-open midpoint
// ownership as the fallback. Android rawQuery binds strings, hence the explicit REAL casts.
private const val RTREE_QUERY = """
SELECT id,lat,lon FROM (
    SELECT id,(minLat+maxLat)*0.5 AS lat,(minLon+maxLon)*0.5 AS lon
    FROM poi_index
    WHERE maxLat>CAST(?1 AS REAL) AND minLat<=CAST(?2 AS REAL)
        AND maxLon>=CAST(?3 AS REAL) AND minLon<CAST(?4 AS REAL)
)
WHERE lat>CAST(?1 AS REAL) AND lat<=CAST(?2 AS REAL)
    AND lon>=CAST(?3 AS REAL) AND lon<CAST(?4 AS REAL)
LIMIT ?5
"""

/** One instance per open database. An empty result is a successful query, not a missing module. */
internal class PoiIndex(
    private val readRTree: (BoundingBox, Int) -> Map<Long, LatLong>,
    private val readNode: (Long) -> ByteArray
) {
    private var useRTree = true

    fun positions(bounds: BoundingBox, limit: Int = 128, strict: Boolean = false): Map<Long, LatLong> {
        if (useRTree) {
            try {
                return readRTree(bounds, limit)
            } catch (_: RuntimeException) {
                // Some Android builds cannot open this virtual table. Avoid retrying on every tile.
                useRTree = false
            }
        }
        return poiPositions(bounds, readNode, limit, strict)
    }
}

internal fun poiRegionMatches(raw: String, pack: OfflineMapPack): Boolean {
    val values = raw.split(',')
    val expected = listOf(pack.south, pack.west, pack.north, pack.east)
    return values.size == 4 && expected.indices.all { i ->
        val value = values[i].trim().toDoubleOrNull() ?: return false
        abs(value - expected[i]) <= .001
    }
}

// Fallback for Android builds lacking RTREE. Neither path needs the separate FTS5 extension.
// SQLite ext/rtree/rtree.c: big-endian depth (root only), count, then 2-D cells of 8 + 4*4 bytes.
// Each cell points to a child node, or at depth zero to a POI in poi_data.
internal fun poiPositions(bounds: BoundingBox, node: (Long) -> ByteArray, limit: Int = 128,
                          strict: Boolean = false): Map<Long, LatLong> {
    val result = LinkedHashMap<Long, LatLong>()
    var remaining = 64
    fun visit(id: Long, level: Int?) {
        val buffer = ByteBuffer.wrap(node(id))
        val height = buffer.short.toInt()
        val depth = level ?: height
        val count = buffer.short.toInt()
        require(depth in 0..8 && count in 0..51 && buffer.remaining() >= count * 24)
        remaining--
        repeat(count) {
            if (result.size >= limit || remaining <= 0) return
            val ref = buffer.long
            val south = buffer.float.toDouble()
            val north = buffer.float.toDouble()
            val west = buffer.float.toDouble()
            val east = buffer.float.toDouble()
            require(south >= -90 && south <= north && north <= 90 && west >= -180 && west <= east && east <= 180)
            if (north <= bounds.minLatitude || south > bounds.maxLatitude ||
                east < bounds.minLongitude || west >= bounds.maxLongitude) return@repeat
            if (depth > 0) visit(ref, depth - 1)
            else {
                // RTree stores outward-rounded bounds, not exact coordinates. Own each midpoint once.
                val lat = (south + north) / 2
                val lon = (west + east) / 2
                if (lat > bounds.minLatitude && lat <= bounds.maxLatitude &&
                    lon >= bounds.minLongitude && lon < bounds.maxLongitude) result[ref] = LatLong(lat, lon)
            }
        }
    }
    visit(1L, null)
    if (strict) require(remaining > 0)
    return result
}

/** Both map labels and route searches use the same Mapsforge language preference. */
internal inline fun readPoiTags(data: String, tag: (String, String) -> Unit): String? {
    var local: String? = null
    var chinese: String? = null
    var english: String? = null
    for (line in data.lineSequence()) {
        val split = line.indexOf('=')
        if (split <= 0 || split == line.lastIndex) continue
        val key = line.substring(0, split)
        val value = line.substring(split + 1)
        when (key) {
            "name" -> local = value
            "name:en" -> if (value.isNotBlank()) english = value
            "name:zh", "name:zh-hans", "name:zh-Hans" -> if (value.isNotBlank()) chinese = value
            else -> tag(key, value)
        }
    }
    // Match the local map spelling to avoid duplicate labels on translated features.
    return local?.takeIf { it.isNotEmpty() && it.first() in '一'..'鿿' }
        ?: chinese ?: local?.takeIf { it.isNotBlank() } ?: english
}

internal fun decodeMapPoi(data: String, at: LatLong): PointOfInterest? {
    val tags = ArrayList<Tag>()
    val label = readPoiTags(data) { key, value ->
        when (key) {
            "amenity", "building", "shop", "office", "landuse", "tourism", "historic", "leisure",
            "railway", "public_transport", "place", "highway", "waterway", "natural",
            "access", "indoor", "drinking_water", "entrance", "barrier", "ref", "addr:housenumber" ->
                tags.add(Tag(key, value))
        }
    }
    if (tags.isEmpty() || label == null && !hasLandmarkDetail(tags)) return null
    if (label != null) tags.add(Tag("name", label))
    return PointOfInterest(0, tags, at)
}
