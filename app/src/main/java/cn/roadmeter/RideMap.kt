package cn.roadmeter

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.clickable
import android.view.View
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

private const val MAP_HOST = "appassets.androidplatform.net"
private val providerRequested = java.util.concurrent.atomic.AtomicBoolean()
// Main thread only. Resolving the provider does not pay the cost of the first actual view.
private var mapViewCreated = false

internal fun coldMapWaitMs(created: Boolean, nextSampleInMs: Long?): Long =
    if (!created && nextSampleInMs != null && nextSampleInMs in 1L..750L) nextSampleInMs else 0L

/** Resolve the system provider off the recording thread before a first map switch.
 * Do not retain the agent string, construct a view or fetch map tiles here. */
internal fun prepareRideMapProvider(app: Context) {
    if (!providerRequested.compareAndSet(false, true)) return
    try {
        android.webkit.WebSettings.getDefaultUserAgent(app)
    } catch (_: RuntimeException) {
        // Preparation is optional. Opening a map still uses the normal WebView path.
    } catch (_: LinkageError) {
        // System WebView can be unavailable while its package is being replaced.
    }
}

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

/** One automatic recovery per map, only after an OS eviction. Never loop on a crashing page. */
internal data class MapRendererRecovery(val generation:Int = 0, val phase:Phase = Phase.Showing) {
    enum class Phase { Showing, WaitingForForeground, NeedsRetry }

    fun lost(failedGeneration:Int, crashed:Boolean):MapRendererRecovery {
        if (failedGeneration != generation || phase != Phase.Showing) return this
        return copy(phase = if (!crashed && generation == 0) Phase.WaitingForForeground else Phase.NeedsRetry)
    }

    fun resume(manual:Boolean = false):MapRendererRecovery =
        if (phase == Phase.WaitingForForeground || manual && phase == Phase.NeedsRetry)
            MapRendererRecovery(generation + 1)
        else this
}

/** Retain a single page; recomposition only sends a changed cursor/metric once it is ready. */
private class RideMapView(context:Context,private val initialSource:MapSources,private val staticPreview:Boolean):WebView(context) {
    private var pageReady=false
    private var direction: RideMapDirection? = null
    fun direction(value: RideMapDirection?) {
        if (direction == value || released) return
        direction = value
        if (pageReady && hostActive) sendDirection()
    }
    private fun sendDirection() {
        direction?.let { evaluateJavascript("window.setRideDirection && window.setRideDirection(${it.courseUp},${it.moving},${it.bearing},${it.zoom},${it.fixReady})", null) }
    }
    private var pendingReplay:String?=null
    private var sentReplay:String?=null
    private var hostActive=true
    @Volatile var planned:BikeCourse?=null
        private set
    private var routeRevision=0
    fun showCourse(course:BikeCourse?) {
        if(released || planned===course)return
        planned=course
        routeRevision++
        if(pageReady)sendCourse()
    }
    private fun sendCourse() {
        val command=if(planned==null) "window.setCourseOverlay([])" else
            "fetch('course.json?r=$routeRevision').then(function(r){return r.json()}).then(function(s){if(window.courseRevision==$routeRevision)window.setCourseOverlay(s)}).catch(function(){})"
        evaluateJavascript("window.courseRevision=$routeRevision;if(window.setCourseOverlay){$command}",null)
    }
    private var tilePixels=256
    fun clarity(pixels:Int) {
        if(tilePixels==pixels) return
        tilePixels=pixels
        if(pageReady) sendClarity()
    }
    private fun sendClarity() { evaluateJavascript("window.setOfflineTilePixels && window.setOfflineTilePixels($tilePixels)",null) }
    private var trim:MapTrim?=null
    private var pickTrim:((List<Double>)->Unit)?=null
    private var climbArgs="[],-1"
    fun climbs(args:String) {
        if(args==climbArgs)return
        climbArgs=args
        if(pageReady)sendClimbs()
    }
    private fun sendClimbs(){evaluateJavascript("window.setTerrainClimbs && window.setTerrainClimbs($climbArgs)",null)}
    private var overviewPending=false
    fun fitRecorded() {
        overviewPending=true
        if(pageReady)sendOverview()
    }
    private fun sendOverview() {
        if(!overviewPending)return
        overviewPending=false
        evaluateJavascript("window.showRecordedOverview && window.showRecordedOverview()",null)
    }
    fun trimSelection(value:MapTrim?,onPick:((List<Double>)->Unit)?) {
        pickTrim=onPick
        if(trim==value) return
        trim=value
        if(pageReady) sendTrim()
    }
    private fun sendTrim() {
        trim?.let {
            evaluateJavascript("window.setTrimRange && window.setTrimRange(${it.from},${it.to},${it.fit},${it.focus},${it.focusRequest})",null)
        }
    }
    fun trimEvent(indices:List<Double>) {
        val selection=trim ?: return
        if(!pageReady || !interactive || !hostActive || released)return
        post {
            if(pageReady && interactive && hostActive && !released && trim==selection) pickTrim?.invoke(indices)
        }
    }
    private var guidePoint:RoutePoint?=null
    fun guide(point:RoutePoint?) {
        if(guidePoint==point)return
        guidePoint=point
        if(pageReady)sendGuide()
    }
    private fun sendGuide() {
        val pos=guidePoint?.let {"[${it.lat},${it.gpsLongitude()}]"} ?: "null"
        evaluateJavascript("window.setGuidePoint && window.setGuidePoint($pos)",null)
    }
    private var interactive=true
    private var source=initialSource
    fun preferredSource(value:MapSources) {
        if(released || source==value)return
        source=value
        if(pageReady)sendSource()
    }
    private fun sendSource() {
        val mode=if(source.preferOffline)"offline" else "online"
        evaluateJavascript("window.setMapPolicy && window.setMapPolicy("+JSONObject.quote(source.online)+","+
            JSONObject.quote(mode)+","+JSONObject.quote(source.preferredRegionId.orEmpty())+")",null)
    }
    private var obscuredFraction=0f
    fun bottomObscured(value:Float) {
        val fraction=if(value.isFinite())value.coerceIn(0f,1f) else 0f
        if(released || obscuredFraction==fraction)return
        obscuredFraction=fraction
        if(pageReady)evaluateJavascript("window.setBottomObscured && window.setBottomObscured($fraction)",null)
    }
    private var liveState:LiveMapState?=null
    private var detachMap:(()->Unit)?=null
    private var tapMap:(()->Unit)?=null

    fun interactive(value:Boolean,state:LiveMapState?,onDetach:(()->Unit)?,onTap:(()->Unit)?) {
        detachMap=onDetach
        tapMap=onTap
        if(released || interactive==value && liveState==state)return
        interactive=value
        liveState=state
        if(!value) {
            overviewPending=false
            parent?.requestDisallowInterceptTouchEvent(false)
        }
        if(pageReady)sendInteraction()
    }
    private fun sendInteraction() {
        val state=liveState
        if(state==null)evaluateJavascript("window.setMapBrowsing && window.setMapBrowsing($interactive)",null)
        else evaluateJavascript("window.setLiveMapState && window.setLiveMapState($interactive,${state.detached},${state.tools})",null)
    }
    // Only accept events from the bundled, active ride map. Callbacks can change
    // with the current page, touch lock and recording state during a gesture.
    fun liveEvent(detach:Boolean) {
        if(!interactive || !hostActive || liveState==null || released)return
        post {
            if(!interactive || !hostActive || liveState==null || released)return@post
            if(detach)detachMap?.invoke() else tapMap?.invoke()
        }
    }
    private val zoomInId=View.generateViewId()
    private val zoomOutId=View.generateViewId()
    override fun onInitializeAccessibilityNodeInfo(info:android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if(!staticPreview && interactive && hostActive){
            info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(zoomInId,"放大地图"))
            info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(zoomOutId,"缩小地图"))
        }
    }
    override fun performAccessibilityAction(action:Int,arguments:android.os.Bundle?):Boolean {
        if((action==zoomInId || action==zoomOutId) && pageReady && !staticPreview && interactive && hostActive){
            evaluateJavascript(if(action==zoomInId)"window.adjustMapZoom(1)" else "window.adjustMapZoom(-1)",null)
            return true
        }
        return super.performAccessibilityAction(action,arguments)
    }
    override fun dispatchTouchEvent(event:MotionEvent):Boolean {
        if(staticPreview || !interactive)return false
        // A drag starting on an editor map belongs to Leaflet for the whole gesture,
        // including a second finger. The surrounding form can scroll outside the map.
        if(event.actionMasked==MotionEvent.ACTION_DOWN)parent?.requestDisallowInterceptTouchEvent(true)
        val handled=super.dispatchTouchEvent(event)
        if(!handled || event.actionMasked==MotionEvent.ACTION_UP || event.actionMasked==MotionEvent.ACTION_CANCEL)
            parent?.requestDisallowInterceptTouchEvent(false)
        return handled
    }
    private var released=false
    private var stopNetworkObserver:(()->Unit)?=null
    fun observeNetwork(): () -> Unit {
        val manager=context.getSystemService(ConnectivityManager::class.java) ?: return {}
        var listening=true
        var previous:Boolean?=null
        fun update() {
            if(!listening || released)return
            // Network state is advisory. A restricted system service must not close the ride.
            val available = try { manager.activeNetwork != null } catch (_: RuntimeException) { return }
            if(previous!=available) {
                previous=available
                setNetworkAvailable(available)
            }
        }
        val callback=object:ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network:Network) = update()
            override fun onLost(network:Network) = update()
        }
        try {
            manager.registerDefaultNetworkCallback(callback, Handler(Looper.getMainLooper()))
        } catch (failure: RuntimeException) {
            // A device can refuse new callbacks. Leave WebView in charge of connectivity.
            listening = false
            android.util.Log.w("RideMap", "Network observer unavailable", failure)
            return {}
        }
        update()
        val stop:()->Unit = {
            if(listening) {
                listening=false
                stopNetworkObserver=null
                try {
                    manager.unregisterNetworkCallback(callback)
                } catch (failure: RuntimeException) {
                    android.util.Log.w("RideMap", "Network observer already unavailable", failure)
                }
            }
        }
        stopNetworkObserver=stop
        return stop
    }
    fun release(rendererGone:Boolean = false) {
        if (released) return
        released=true
        pageReady=false
        detachMap=null
        tapMap=null
        pickTrim=null
        stopNetworkObserver?.invoke()
        // Remove only our child. Compose owns the outer AndroidView and its holder.
        (parent as? FrameLayout)?.removeView(this)
        if (!rendererGone) stopLoading()
        destroy()
    }
    fun hostActive(value:Boolean) {
        if(released || hostActive==value)return
        hostActive=value
        if(value)onResume() else onPause()
        if(pageReady) {
            evaluateJavascript("window.setHostActive && window.setHostActive($value)",null)
        }
        if(value){sendReplay();if(pageReady)sendDirection()}
    }
    fun pageStarted() { pageReady=false;sentReplay=null }
    fun pageFinished() {
        if(released)return
        pageReady=true
        sendClarity()
        sendTrim()
        if(guidePoint!=null)sendGuide()
        if(planned!=null)sendCourse()
        if(climbArgs!="[],-1")sendClimbs()
        sendInteraction()
        if(source!=initialSource)sendSource()
        evaluateJavascript("window.setHostActive && window.setHostActive($hostActive)",null)
        if(hostActive)sendDirection()
        evaluateJavascript("window.setBottomObscured && window.setBottomObscured($obscuredFraction)",null)
        sendReplay()
        sendOverview()
    }
    fun replay(second:Long?,metric:String,follow:Boolean,paused:Boolean) {
        pendingReplay="window.setReplay && window.setReplay(${second ?: -1},${JSONObject.quote(metric)},$follow,$paused)"
        sendReplay()
    }
    private fun sendReplay() {
        val command=pendingReplay ?: return
        if(!pageReady || !hostActive || sentReplay==command)return
        evaluateJavascript(command,null);sentReplay=command
    }
}

private class RideMapClient(context: Context, private val route: List<List<RoutePoint>>,
                            private val store: Store?, private val ride: Long?, private val samples: List<Sample>, private val pauses:List<ReplayPause>,
                            private val terrainLibrary:Boolean, private val terrainCoverage:Set<TerrainTile>?,
                            private val rendererLost:(RideMapView,Boolean)->Unit,
                            private val showLayers: (WebView,String?,Boolean,String?,Boolean) -> Unit) : WebViewClient() {
    private val app = context.applicationContext
    private val offline = OfflineMaps.get(app)
    private val landmarks = LandmarkTileCache<Pair<String, Boolean>>(128)
    private val terrain by lazy { TerrainElevationStore(app) }
    private fun response(type: String, bytes: ByteArray, status: Int = 200) =
        WebResourceResponse(type, if (type.startsWith("image/")) null else "UTF-8", status,
            if (status == 200) "OK" else "Unavailable", mapOf("Cache-Control" to "no-store"), bytes.inputStream())

    override fun onPageStarted(view:WebView,url:String?,favicon:android.graphics.Bitmap?) { (view as? RideMapView)?.pageStarted() }
    override fun onPageFinished(view:WebView,url:String?) { (view as? RideMapView)?.pageFinished() }

    override fun onRenderProcessGone(view:WebView,detail:RenderProcessGoneDetail):Boolean {
        // WebViews can share a renderer. Android calls us separately for each affected map.
        val map=view as? RideMapView ?: return false
        map.release(rendererGone=true)
        rendererLost(map,detail.didCrash())
        return true
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        val uri = request.url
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
                        val course=(view as? RideMapView)?.planned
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
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val uri=request.url
        if(request.isForMainFrame && uri.scheme=="https" && uri.authority==MAP_HOST && uri.path=="/map/trim-pick") {
            if(request.method=="GET" && view.url?.startsWith("https://$MAP_HOST/map/index.html?")==true) {
                val indices=trimPickIndices(uri.getQueryParameter("indices"),route)
                if(indices.isNotEmpty()) (view as? RideMapView)?.trimEvent(indices)
            }
            return true
        }
        if(request.isForMainFrame && uri.scheme=="https" && uri.authority==MAP_HOST &&
            (uri.path=="/map/live-detached" || uri.path=="/map/live-tap")) {
            (view as? RideMapView)?.liveEvent(detach=uri.path=="/map/live-detached")
            return true
        }
        if (request.isForMainFrame && uri.scheme == "https" && uri.host == MAP_HOST &&
            uri.path == "/map/open-layers") {
            val covered=uri.getQueryParameter("covered")
            showLayers(view,covered?.takeIf {it.isNotEmpty()},covered!=null,uri.getQueryParameter("actual")?.takeIf {it.isNotEmpty()},
                uri.getQueryParameter("mixed")=="true")
            return true
        }
        // Keep the map in its local page. Open fixed attribution links in the system browser.
        if (request.isForMainFrame && request.hasGesture() && uri.toString() in setOf(
                "https://www.openstreetmap.org/copyright", "https://openfreemap.org/", "https://openmaptiles.org/", terrainSourceAttributionUrl)) {
            try {
                app.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, uri)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: android.content.ActivityNotFoundException) {
                android.widget.Toast.makeText(app, "暂时无法打开链接", android.widget.Toast.LENGTH_SHORT).show()
            }
            return true
        }
        if(request.isForMainFrame && uri.scheme=="https" && uri.host==MAP_HOST && uri.path=="/map/terrain-preference") {
            uri.getQueryParameter("enabled")?.toBooleanStrictOrNull()?.let {
                app.getSharedPreferences("settings",Context.MODE_PRIVATE).edit().putBoolean(terrainShadePreference,it).apply()
            }
        }
        if(request.isForMainFrame && uri.scheme=="https" && uri.host==MAP_HOST && uri.path=="/map/select-source") {
            val source=uri.getQueryParameter("source")
            if(source!=null)offline.selectSource(source)
        }
        return true
    }
}

/** Reads the reticle location only on an explicit button press. */
internal class DrawingMapController {
    internal var readCenter: (((RoutePoint?) -> Unit) -> Unit)? = null

    fun center(done: (RoutePoint?) -> Unit) {
        readCenter?.invoke(done) ?: done(null)
    }
}

/** Indices are in the original flattened route. A fractional index cannot cross a recording gap. */
internal fun trimPickIndices(payload:String?,route:List<List<RoutePoint>>):List<Double> {
    if(payload==null || payload.length !in 1..120)return emptyList()
    val fields=payload.split(',')
    if(fields.size>5)return emptyList()
    val result=ArrayList<Double>(fields.size)
    var offset=0
    var run=0
    for(field in fields) {
        val index=field.toDoubleOrNull() ?: return emptyList()
        if(!index.isFinite() || index<0.0 || result.isNotEmpty() && index<=result.last())return emptyList()
        while(run<route.size && index>=offset+route[run].size) {
            offset+=route[run].size
            run++
        }
        if(run>=route.size || index>offset+route[run].lastIndex)return emptyList()
        result.add(index)
    }
    return result
}

internal data class MapTrim(val from:Double,val to:Double,val fit:Boolean,
                            val focus:Double?=null,val focusRequest:Int=0)
internal data class RideMapDirection(val courseUp:Boolean, val moving:Boolean, val bearing:Int?, val zoom:Double?, val fixReady:Boolean)
internal data class LiveMapState(val detached:Boolean, val tools:Boolean)

@SuppressLint("SetJavaScriptEnabled")
@Composable internal fun MapSurface(mode: String, route: List<List<RoutePoint>>, modifier: Modifier,
                                   store: Store? = null, ride: Long? = null, pack: String = "",
                                   focus: RoutePoint? = null, samples: List<Sample> = emptyList(),
                                   replaySecond: Long? = null, replayMetric: String = "route", replayFollow: Boolean = false,active:Boolean=true,interactive:Boolean=true,
                                   bottomObscuredFraction:Float=0f,plannedCourse:BikeCourse?=null,guidePoint:RoutePoint?=null,pauses:List<ReplayPause> = emptyList(),replayPaused:Boolean=false,trim:MapTrim?=null,drawing:DrawingMapController?=null,
                                   terrainClimbs:List<TerrainClimb> = emptyList(),selectedClimb:Int=-1,
                                   overviewRequest:Int=0,onOverviewShown:()->Unit={},
                                   terrainSelection:TerrainSelectionController?=null,terrainCoverage:Set<TerrainTile>?=null,
                                   rideDirection:RideMapDirection?=null,liveState:LiveMapState?=null,
                                   onMapDetached:(()->Unit)?=null,onMapTap:(()->Unit)?=null,
                                   onTrimPick:((List<Double>)->Unit)?=null,
                                   onMapReset:(()->Unit)?=null, supplyPin:Boolean=false) {
    val theme = if (rc.dark) "dark" else "light"
    val parentView=LocalView.current
    val preferences=remember(parentView) {parentView.context.getSharedPreferences("settings",Context.MODE_PRIVATE)}
    val chosen=rememberMapSources(preferences)
    val catalogRevision by OfflineMaps.get(parentView.context).catalogRevision.collectAsState()
    val tilePixels=rememberMapClarity(preferences).pixels(androidx.compose.ui.platform.LocalDensity.current.density)
    var web by remember {mutableStateOf<RideMapView?>(null)}
    LaunchedEffect(web,catalogRevision) {web?.evaluateJavascript("window.refreshMapCatalog && window.refreshMapCatalog()",null)}
    val climbArgs=remember(terrainClimbs,selectedClimb,theme) {
        val ranges=JSONArray()
        terrainClimbs.forEachIndexed { i,hill->ranges.put(JSONArray().put(hill.startM).put(hill.endM).put(climbColorHex(i,theme=="dark"))) }
        "$ranges,$selectedClimb"
    }
    LaunchedEffect(web,overviewRequest,interactive,active) {
        if(web!=null && active && interactive && overviewRequest>0){web?.fitRecorded();onOverviewShown()}
    }
    val terrainRevision by TerrainElevationStore.revision.collectAsState()
    val shading=rememberTerrainShading(preferences)
    LaunchedEffect(web,terrainRevision,shading) {
        web?.evaluateJavascript("window.refreshTerrainData && window.refreshTerrainData()",null)
    }
    DisposableEffect(drawing, web) {
        val target = web
        if (drawing != null && target != null && mode == "draw") drawing.readCenter = { done ->
            target.evaluateJavascript("window.drawingCenter ? window.drawingCenter() : null") { payload ->
                val point = runCatching {
                    val xy = JSONArray(payload)
                    RoutePoint(xy.getDouble(0), xy.getDouble(1))
                }.getOrNull()?.takeIf { validWeatherCoordinates(it.lat, it.lon) }
                done(point)
            }
        }
        onDispose { drawing?.readCenter = null }
    }
    DisposableEffect(web,mode) {
        val stop=if(mode=="area") null else web?.observeNetwork()
        onDispose { stop?.invoke() }
    }
    DisposableEffect(web,terrainSelection) {
        val target=web
        if(target!=null && terrainSelection!=null) terrainSelection.read={done->
            target.evaluateJavascript("window.selectedTerrainBounds ? window.selectedTerrainBounds() : null") { raw->
                done(runCatching {
                    val box=JSONArray(raw)
                    TerrainBounds(box.getDouble(0),box.getDouble(1),box.getDouble(2),box.getDouble(3))
                }.getOrNull())
            }
        }
        onDispose { terrainSelection?.read=null }
    }
    DisposableEffect(web,parentView,active) {
        val target=web
        val lifecycle=parentView.findViewTreeLifecycleOwner()?.lifecycle
        fun update() {target?.hostActive(active && lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED)!=false)}
        val observer=LifecycleEventObserver {_,_ -> update()}
        lifecycle?.addObserver(observer);update()
        onDispose {lifecycle?.removeObserver(observer);target?.hostActive(false)}
    }
    // List.hashCode walks every coordinate. Do not pay that cost on each replay tick.
    val contentKey=remember(route,samples,pauses,terrainCoverage) { Any() }
    key(mode, ride, theme, contentKey, pack, focus) {
        var recovery by remember { mutableStateOf(MapRendererRecovery()) }
        val resetMap by rememberUpdatedState(onMapReset)
        var pickerView by remember { mutableStateOf<WebView?>(null) }
        var pickerPack by remember { mutableStateOf<String?>(null) }
        var activeSource by remember { mutableStateOf<String?>(null) }
        var mixedSources by remember { mutableStateOf(false) }
        var centerKnown by remember { mutableStateOf(false) }
        if (pickerView!=null) MapLayerPicker(preferences, dismiss={
            pickerView?.evaluateJavascript("window.closeNativeMapLayers && window.closeNativeMapLayers()",null)
            pickerView=null
        },terrainPreview=mode=="terrain" || mode=="terrain-library",currentOfflinePackId=pickerPack,mapCenterKnown=centerKnown,activeMapSource=activeSource,mixedMapSources=mixedSources)
        if (recovery.phase != MapRendererRecovery.Phase.Showing) {
            val waiting = recovery.phase == MapRendererRecovery.Phase.WaitingForForeground
            if (waiting && active) LaunchedEffect(parentView) {
                // Do not allocate another renderer while the system is reclaiming background apps.
                parentView.findViewTreeLifecycleOwner()?.lifecycle?.currentStateFlow?.first {
                    it.isAtLeast(Lifecycle.State.RESUMED)
                }
                recovery = recovery.resume()
            }
            Box(modifier.background(rc.bg)) {
                if (!waiting) Box(Modifier.fillMaxWidth()
                    .fillMaxHeight(1f - bottomObscuredFraction.coerceIn(0f,1f)),
                    contentAlignment=Alignment.Center) {
                    OutlinedButton(enabled=interactive, onClick={ recovery=recovery.resume(manual=true) }) {
                        Text("重新加载地图")
                    }
                }
            }
        } else {
            val generation=recovery.generation
            AndroidView(modifier = modifier, factory = { ctx ->
                val container=FrameLayout(ctx)
                val mapView = try {
                    RideMapView(ctx,chosen,staticPreview=mode=="preview")
                } catch (_: RuntimeException) {
                    null
                } catch (_: LinkageError) {
                    null
                }
                if (mapView == null) {
                    // A missing or updating system provider should not interrupt recording.
                    recovery = recovery.lost(generation, crashed = true)
                }
                mapView?.apply {
                    mapViewCreated = true
                    container.addView(this)
                    web=this
                    clarity(tilePixels)
                    bottomObscured(bottomObscuredFraction)
                    settings.javaScriptEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    @Suppress("DEPRECATION")
                    if(android.os.Build.VERSION.SDK_INT>=29) settings.forceDark=android.webkit.WebSettings.FORCE_DARK_OFF
                    if(android.os.Build.VERSION.SDK_INT>=33) settings.isAlgorithmicDarkeningAllowed=false
                    settings.userAgentString = "RoadMeter/0.6 (Android; cn.roadmeter) " + settings.userAgentString
                    if (mode == "preview") { isFocusable=false;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
                    webViewClient = RideMapClient(ctx,route,store,ride,samples,pauses,mode=="terrain-library",terrainCoverage,
                        rendererLost={ lost,crashed ->
                            if (pickerView===lost) pickerView=null
                            if (web===lost) {
                                web=null
                                recovery=recovery.lost(generation,crashed)
                                resetMap?.invoke()
                            }
                        }) { view,packId,known,actual,mixed ->
                        pickerPack=packId;centerKnown=known;activeSource=actual;mixedSources=mixed;pickerView=view
                    }
                    // Supply the initial camera before the first local track response.
                    // The normal pageFinished bridge still sends the latest state.
                    val cursor=if(mode=="live" && rideDirection!=null) {
                        "&courseUp=${rideDirection.courseUp}&moving=${rideDirection.moving}&fixReady=${rideDirection.fixReady}" +
                            (rideDirection.bearing?.let { "&bearing=$it" } ?: "")
                    } else focus?.let { "&lat=${it.lat}&lon=${it.lon}&supply=$supplyPin" }.orEmpty()
                    val obscured=if(bottomObscuredFraction.isFinite())bottomObscuredFraction.coerceIn(0f,1f) else 0f
                    val priority=if(chosen.preferOffline)"offline" else "online"
                    loadUrl("https://$MAP_HOST/map/index.html?layerPicker=native&mode=$mode&pixels=$tilePixels&theme=$theme&source=${android.net.Uri.encode(chosen.online)}&priority=$priority&region=${android.net.Uri.encode(chosen.preferredRegionId.orEmpty())}&pack=$pack$cursor&coursePreview=${mode=="area" && plannedCourse!=null}&second=${replaySecond ?: -1}&metric=$replayMetric&follow=$replayFollow&obscured=$obscured&pauseLinks=${pauses.isNotEmpty()}")
                }
                container
            }, onRelease = { container ->
                val view=container.getChildAt(0) as? RideMapView
                if (web===view) web=null
                view?.release()
            }, update = { container ->
                (container.getChildAt(0) as? RideMapView)?.let { view ->
                    view.clarity(tilePixels)
                    view.direction(rideDirection)
                    view.trimSelection(trim,if(mode=="trim")onTrimPick else null)
                    view.climbs(climbArgs)
                    view.showCourse(plannedCourse)
                    view.guide(guidePoint)
                    view.interactive(interactive,liveState,onMapDetached,onMapTap)
                    if(mode!="area")view.preferredSource(chosen)
                    view.bottomObscured(bottomObscuredFraction)
                    if(mode=="replay") view.replay(replaySecond,replayMetric,replayFollow,replayPaused)
                }
            })
        }
    }
}

@Composable internal fun OfflineMapManager(close: () -> Unit) {
    OfflineMapsScreen(onBack=close)
}

@Composable internal fun LiveRideMap(store: Store, live: Live, locked: Boolean, wide: Boolean,active:Boolean=true,onBrowsingChanged:(Boolean)->Unit={},plannedCourse:BikeCourse?=null,guidePoint:RoutePoint?=null,
    nextSampleInMs:()->Long?,
    overviewRequest:Int=0,onOverviewShown:()->Unit={},equipment:DashboardEquipment,
    progress:CourseProgress?,onMeter:()->Unit,lapNotice:Int?,onGnss:()->Unit,
    courseUp:Boolean,toolsVisible:Boolean,onMapTap:()->Unit,instructions:@Composable ()->Unit) {
    val moving=live.state=="recording" && (live.recordedSpeedKmh ?: 0.0)>=5.0 &&
        live.fixMeasurementMs>0 && android.os.SystemClock.elapsedRealtime()-live.fixMeasurementMs in 0L..5_000L
    val zoom=if(moving && live.navigationFixReady) rideCameraZoom(progress,live.recordedSpeedKmh,wide) else null
    val direction=RideMapDirection(courseUp,moving,live.headingDeg?.takeIf {moving && it.isFinite()}?.let {Math.round(it).toInt() % 360},
        zoom,live.navigationFixReady && live.state=="recording")
    val browsingState=remember(live.rideId,rc.dark,plannedCourse) { mutableStateOf(false) }
    // Pager precomposes the map next to the climb page. Draw native guidance first
    // and leave the WebView out of the page transition. Once mounted, keep its
    // camera and use hostActive for temporary overlays and backgrounding.
    var mapMounted by remember(live.rideId) { mutableStateOf(false) }
    LaunchedEffect(active,live.rideId) {
        if(active && !mapMounted) {
            withFrameNanos { }
            // The first WebView competes with the one-second recording callback on the main
            // thread. Let an imminent tick run first. Leaving the page cancels this wait.
            val waitMs = coldMapWaitMs(mapViewCreated, nextSampleInMs())
            if (waitMs > 0) {
                kotlinx.coroutines.delay(waitMs)
                withFrameNanos { }
            }
            mapMounted=true
        }
    }
    RideMapPage(live, locked, wide, active, onBrowsingChanged,overviewRequest=overviewRequest,browsingState=browsingState,
        equipment=equipment,progress=progress,onMeter=onMeter,lapNotice=lapNotice,onGnss=onGnss,instructions=instructions) { browsing,detach ->
        if(mapMounted) MapSurface("live", emptyList(), Modifier.fillMaxSize(), store, live.rideId, active=active,
            interactive=active && !locked, plannedCourse=plannedCourse,guidePoint=guidePoint,overviewRequest=overviewRequest,onOverviewShown=onOverviewShown,
            rideDirection=direction,liveState=LiveMapState(browsing,toolsVisible && active && !locked),
            onMapDetached=detach,onMapTap=onMapTap,onMapReset={browsingState.value=false})
    }
}

@Composable internal fun RideMapPage(live: Live, locked: Boolean, wide: Boolean, active: Boolean,
    onBrowsingChanged: (Boolean) -> Unit = {}, example: Boolean = false,overviewRequest:Int=0,
    equipment:DashboardEquipment,progress:CourseProgress?,
    onMeter:(()->Unit)?=null,lapNotice:Int?=null,onGnss:(()->Unit)?=null,
    instructions:@Composable ()->Unit,
    browsingState:MutableState<Boolean> = remember(live.rideId,rc.dark) { mutableStateOf(false) },
    surface: @Composable (Boolean,()->Unit) -> Unit) {
    // Camera position lives in this WebView. A fresh map must start in follow mode.
    var browsing by browsingState
    var wasPaused by rememberSaveable(live.rideId) {mutableStateOf(live.state=="paused")}
    LaunchedEffect(live.state) {
        if(wasPaused && live.state=="recording")browsing=false
        wasPaused=live.state=="paused"
    }
    LaunchedEffect(locked,active) {if(locked || !active)browsing=false}
    LaunchedEffect(overviewRequest,locked,active) {if(overviewRequest>0 && active && !locked)browsing=true}
    SideEffect {onBrowsingChanged(browsing)}
    DisposableEffect(Unit) {onDispose {onBrowsingChanged(false)}}
    BackHandler(browsing) {browsing=false}
    RideNavigationPanel(live,progress,wide,locked,browsing,example,equipment,lapNotice,
        onMeter,onGnss,{browsing=false},instructions) {
        surface(browsing) { if(active && !locked)browsing=true }
        // The settings preview belongs to a scrolling editor. Only the real ride
        // map should own the first drag, even while the camera follows the rider.
        if(example && !browsing && !locked) Box(Modifier.matchParentSize()
            .semantics {contentDescription="示例路线地图"}
            .clickable(onClickLabel="展开示例地图"){browsing=true})
        if(locked)Box(Modifier.matchParentSize().pointerInput(Unit) {
            awaitEachGesture { do { val event=awaitPointerEvent();event.changes.forEach { it.consume() } }
                while(event.changes.any { it.pressed }) }
        })
    }
}
