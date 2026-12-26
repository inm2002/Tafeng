package cn.roadmeter

import org.mapsforge.core.model.Rectangle
import org.mapsforge.core.model.Tile

/** Only boxes use local 256px bitmap coordinates. All other features use latitude and longitude. */
internal data class LandmarkTile(
    val points: List<MapLandmark>,
    val boxes: List<Rectangle> = emptyList(),
    val restricted: List<RestrictedFacility> = emptyList(),
    val roads: List<MapRoad> = emptyList()
)

internal fun Tile.labelBox(rect: Rectangle): Rectangle {
    val scale = 256.0 / tileSize
    val start = origin
    return Rectangle((rect.left - start.x) * scale, (rect.top - start.y) * scale,
        (rect.right - start.x) * scale, (rect.bottom - start.y) * scale)
}

/** Holds only the small, immutable label lists. Requests in a WebView can run in parallel. */
internal class LandmarkTileCache<K>(private val capacity: Int) {
    private val entries = LinkedHashMap<K, LandmarkTile>(capacity, .75f, true)

    @Synchronized operator fun get(key: K): LandmarkTile? = entries[key]

    @Synchronized operator fun set(key: K, value: LandmarkTile) {
        entries[key] = value
        if (entries.size > capacity) entries.remove(entries.keys.first())
    }
}

private const val maxLandmarkTiles = 32
private val landmarkKey = Regex("[0-9a-f]{64}/(0|[1-9][0-9]?)/(0|[1-9][0-9]{0,6})/(0|[1-9][0-9]{0,6})")

/** Only explicit overlay requests may read unrendered tiles, at landmark zoom levels. */
internal fun landmarkTileKeys(query: String?, overlay: Boolean = false): List<String>? {
    if (query.isNullOrEmpty() || query.length > maxLandmarkTiles * 84) return null
    val keys = query.split(',', limit = maxLandmarkTiles + 1)
    if (keys.size > maxLandmarkTiles) return null
    for (key in keys) {
        val parts = landmarkKey.matchEntire(key)?.groupValues ?: return null
        val z = parts[1].toInt()
        if (z > 21 || (overlay && z < 14) || offlineTileRow(z, parts[2].toInt(), parts[3].toInt(), true) == null) return null
    }
    return keys.distinct()
}
