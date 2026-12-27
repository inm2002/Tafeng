package cn.roadmeter

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceResponse
import org.json.JSONArray
import org.json.JSONObject

internal const val MAP_HOST = "appassets.androidplatform.net"

private val mapAssets = mapOf("index.html" to "text/html", "leaflet.js" to "application/javascript",
    "landmarks.js" to "application/javascript",
    "landmark-icons.js" to "application/javascript",
    "landmark-layout.js" to "application/javascript",
    "vector-landmarks.js" to "application/javascript",
    "road-match.js" to "application/javascript",
    "ride-road-labels.js" to "application/javascript",
    "maplibre-gl.js" to "application/javascript", "leaflet-maplibre-gl.js" to "application/javascript",
    "maplibre-gl.css" to "text/css", "online-positron.json" to "application/json", "online-dark.json" to "application/json",
    "ride.js" to "application/javascript", "ride-heading.js" to "application/javascript", "map-policy.js" to "application/javascript", "viewport.js" to "application/javascript", "replay.js" to "application/javascript", "leaflet.css" to "text/css", "ride.css" to "text/css")
private val tilePath = Regex("/[0-9]{1,2}/[0-9]+/[0-9]+\\.png")
private val terrainTile = Regex("terrain/12/([0-9]{1,4})/([0-9]{1,4})[.]png")
private val localTile = Regex("tiles/([A-Za-z0-9_-]+)/([0-9]{1,2})/([0-9]{1,10})/([0-9]{1,10})")

/** One resource namespace per WebView. Requests run on WebView workers and must
 * never read Compose state or invoke a view. Only permitted tile hosts pass through. */
internal class RideMapResources(
    private val app: Context,
    private val route: List<List<RoutePoint>>,
    private val store: Store?,
    private val ride: Long?,
    private val samples: List<Sample>,
    private val pauses: List<ReplayPause>,
    private val terrainLibrary: Boolean,
    private val terrainCoverage: Set<TerrainTile>?
) {
    private val offline = OfflineMaps.get(app)
    private val landmarks = LandmarkTileCache<Pair<String, Boolean>>(128)
    private val terrain by lazy { TerrainElevationStore(app) }
    private fun response(type: String, bytes: ByteArray, status: Int = 200) =
        WebResourceResponse(type, if (type.startsWith("image/")) null else "UTF-8", status,
            if (status == 200) "OK" else "Unavailable", mapOf("Cache-Control" to "no-store"), bytes.inputStream())

    fun request(uri: Uri, course: BikeCourse?): WebResourceResponse? {
        val path = uri.path.orEmpty()
        if (uri.scheme == "https" && uri.host == MAP_HOST && path.startsWith("/map/")) {
            val name = path.removePrefix("/map/")
            try {
                mapAssets[name]?.let { return WebResourceResponse(it, "UTF-8", app.assets.open("map/$name")) }
                when (name) {
                    // MapLibre treats a vector 404 as a successfully loaded empty tile.
                    "unavailable-tile" -> return response("text/plain", byteArrayOf(), 503)
                    "terrain.json" -> return response("application/json",JSONObject().put("available",terrain.hasCachedTiles())
                        .put("revision",TerrainElevationStore.revision.value).put("enabled",app.getSharedPreferences("settings",Context.MODE_PRIVATE).getBoolean(terrainShadePreference,false)).toString().toByteArray())
                    "terrain-coverage.json" -> {
                        val cells = JSONArray()
                        val tiles=terrainCoverage ?: if(terrainLibrary)terrain.cachedTiles() else terrainManifest(BikeCourse("",route)).tiles
                        for (tile in tiles) {
                            cells.put(JSONArray().put(tile.x).put(tile.y).put((terrainLibrary && terrainCoverage==null) || terrain.cachedTile(tile.x,tile.y)!=null))
                        }
                        return response("application/json",cells.toString().toByteArray())
                    }
                    "course.json" -> {
                        return response("application/json",(course?.segments?.coordinatesJson() ?: "[]").toByteArray())
                    }
                    "pause-links.json" -> return response("application/json",pauseEndpoints(samples,pauses).coordinatesJson().toByteArray())
                    "route.json" -> return response("application/json", route.coordinatesJson().toByteArray())
                    "replay.json" -> {
                        val rows = JSONArray()
                        samples.forEach { s -> rows.put(JSONArray().put(s.elapsedSec).put(s.timeMs).put(s.segment)
                            .put(s.lat?.takeIf { it.isFinite() } ?: if(s.lat!=null) 91.0 else null)
                            .put(s.lon?.takeIf { it.isFinite() } ?: if(s.lon!=null) 181.0 else null)
                            .put(s.speedKmh?.takeIf { it.isFinite() }).put(s.power).put(s.hr?.takeIf { it>0 })
                            .put(s.altitudeM?.takeIf { it.isFinite() })) }
                        return response("application/json", rows.toString().toByteArray())
                    }
                    "track.json" -> if (ride != null && store != null) {
                        val t = uri.getQueryParameter("t")?.toLongOrNull()?.coerceAtLeast(0) ?: 0L
                        val row = uri.getQueryParameter("row")?.toLongOrNull()?.coerceAtLeast(0) ?: 0L
                        return response("application/json", store.routeUpdates(ride, t, row).toByteArray())
                    }
                    "landmarks.json" -> {
                        val overlay = uri.getQueryParameter("overlay") == "1"
                        val rideNames = uri.getQueryParameter("rideNames") == "1"
                        val keys = landmarkTileKeys(uri.getQueryParameter("tiles"), overlay)
                            ?: return response("application/json", "{}".toByteArray(), 400)
                        val extra = if (overlay) offline.landmarkOverlay(keys, rideNames) else null
                        val result = JSONObject()
                        for (key in keys) {
                            val tile = if (extra == null) landmarks[key to rideNames] else extra[key]
                            if (tile == null) continue
                            val rows = JSONArray()
                            for (point in tile.points) {
                                rows.put(JSONArray().put(point.lat).put(point.lon).put(point.name)
                                    .put(point.kind).put(point.priority))
                            }
                            val boxes = JSONArray()
                            for (box in tile.boxes) {
                                boxes.put(JSONArray().put(box.left).put(box.top).put(box.right).put(box.bottom))
                            }
                            val entry = JSONObject().put("points", rows).put("boxes", boxes)
                            if (rideNames) {
                                val roads = JSONArray()
                                for (road in tile.roads) {
                                    val coords = JSONArray()
                                    for (coordinate in road.coords) coords.put(coordinate)
                                    roads.put(JSONArray().put(road.name).put(road.kind).put(road.layer).put(coords))
                                }
                                entry.put("roads", roads)
                            }
                            if (tile.restricted.isNotEmpty()) {
                                val restricted = JSONArray()
                                for ((at, kind) in tile.restricted) {
                                    restricted.put(JSONArray().put(at.latitude).put(at.longitude).put(kind))
                                }
                                entry.put("restricted", restricted)
                            }
                            result.put(key, entry)
                        }
                        return response("application/json", result.toString().toByteArray())
                    }
                    "packs.json" -> {
                        val packs = JSONArray()
                        offline.packs().forEach { p -> packs.put(JSONObject()
                            .put("id",p.id).put("name",p.name).put("credit",p.attribution)
                            .put("landmarks",p.landmarkRevision)
                            .put("min",p.minZoom).put("max",p.maxZoom).put("mapsforge",p.mapsforge)
                            .put("bounds",JSONArray(listOf(p.west,p.south,p.east,p.north)))) }
                        return response("application/json", packs.toString().toByteArray())
                    }
                }
                terrainTile.matchEntire(name)?.groupValues?.let { tile ->
                    return response("image/png",TerrainShadeTiles.read(terrain,tile[1].toInt(),tile[2].toInt()))
                }
                val parts = localTile.matchEntire(name)?.groupValues
                if (parts != null) {
                    val rideNames = uri.getQueryParameter("rideNames") == "1"
                    val tile = offline.tile(parts[1], parts[2].toInt(), parts[3].toInt(), parts[4].toInt(),
                        dark = uri.getQueryParameter("theme") == "dark",
                        pixels = uri.getQueryParameter("pixels")?.toIntOrNull() ?: 256,
                        rideNames = rideNames)
                    if (tile != null) {
                        tile.landmarks?.let { landmarks[name.removePrefix("tiles/") to rideNames] = it }
                        return response(tile.mime, tile.bytes)
                    }
                }
            } catch (_: java.io.IOException) { return response("text/plain", byteArrayOf(), 503) }
              catch (_: android.database.SQLException) { return response("text/plain", byteArrayOf(), 503) }
              catch (_: NumberFormatException) { return response("text/plain", byteArrayOf(), 400) }
        }
        if (uri.scheme == "https" && uri.host == "tile.openstreetmap.org" && tilePath.matches(path)) return null
        if (uri.scheme == "https" && uri.host == "tiles.openfreemap.org") return null
        if (uri.scheme == "https" && uri.host == "a.tile-cyclosm.openstreetmap.fr" &&
            path.startsWith("/cyclosm/") && tilePath.matches(path.removePrefix("/cyclosm"))) return null
        return response("text/plain", byteArrayOf(), 404)
    }
}
