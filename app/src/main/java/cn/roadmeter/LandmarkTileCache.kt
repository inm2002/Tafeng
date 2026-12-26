package cn.roadmeter

/** Holds only the small, immutable label lists. Requests in a WebView can run in parallel. */
internal class LandmarkTileCache<K>(private val capacity: Int) {
    private val entries = LinkedHashMap<K, List<MapLandmark>>(capacity, .75f, true)

    @Synchronized operator fun get(key: K): List<MapLandmark>? = entries[key]

    @Synchronized operator fun set(key: K, value: List<MapLandmark>) {
        entries[key] = value
        if (entries.size > capacity) entries.remove(entries.keys.first())
    }
}

private const val maxLandmarkTiles = 32
private val landmarkKey = Regex("[0-9a-f]{64}/(0|[1-9][0-9]?)/(0|[1-9][0-9]{0,6})/(0|[1-9][0-9]{0,6})")

/** Keys refer to previously rendered tiles, never to paths to open or coordinates to load. */
internal fun landmarkTileKeys(query: String?): List<String>? {
    if (query.isNullOrEmpty() || query.length > maxLandmarkTiles * 84) return null
    val keys = query.split(',', limit = maxLandmarkTiles + 1)
    if (keys.size > maxLandmarkTiles) return null
    for (key in keys) {
        val parts = landmarkKey.matchEntire(key)?.groupValues ?: return null
        val z = parts[1].toInt()
        if (z > 21 || offlineTileRow(z, parts[2].toInt(), parts[3].toInt(), true) == null) return null
    }
    return keys.distinct()
}
