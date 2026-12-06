package cn.roadmeter

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.view.View
import android.view.MotionEvent
import androidx.compose.foundation.background
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.json.JSONArray
import org.json.JSONObject

private const val MAP_HOST = "appassets.androidplatform.net"
private val mapAssets = mapOf("index.html" to "text/html", "leaflet.js" to "application/javascript",
    "maplibre-gl.js" to "application/javascript", "leaflet-maplibre-gl.js" to "application/javascript",
    "maplibre-gl.css" to "text/css", "online-positron.json" to "application/json", "online-dark.json" to "application/json",
    "ride.js" to "application/javascript", "ride-heading.js" to "application/javascript", "map-policy.js" to "application/javascript", "viewport.js" to "application/javascript", "replay.js" to "application/javascript", "leaflet.css" to "text/css", "ride.css" to "text/css")
private val tilePath = Regex("/[0-9]{1,2}/[0-9]+/[0-9]+\\.png")
private val terrainTile = Regex("terrain/12/([0-9]{1,4})/([0-9]{1,4})[.]png")
private val localTile = Regex("tiles/([A-Za-z0-9_-]+)/([0-9]{1,2})/([0-9]{1,10})/([0-9]{1,10})")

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
        direction?.let { evaluateJavascript("window.setRideDirection && window.setRideDirection(${it.courseUp},${it.moving},${it.bearing})", null) }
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
    fun trimSelection(value:MapTrim?) {
        if(trim==value) return
        trim=value
        if(pageReady) sendTrim()
    }
    private fun sendTrim() {
        trim?.let { evaluateJavascript("window.setTrimRange && window.setTrimRange(${it.from},${it.to},${it.fit})",null) }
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
    fun interactive(value:Boolean) {
        if(released || interactive==value)return
        interactive=value
        if(!value)parent?.requestDisallowInterceptTouchEvent(false)
        if(pageReady)evaluateJavascript("window.setMapBrowsing && window.setMapBrowsing($value)",null)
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
    fun observeNetwork(): () -> Unit {
        val manager=context.getSystemService(ConnectivityManager::class.java) ?: return {}
        var listening=true
        var previous:Boolean?=null
        fun update() {
            if(!listening || released)return
            val available=manager.activeNetwork!=null
            if(previous!=available) {
                previous=available
                setNetworkAvailable(available)
            }
        }
        val callback=object:ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network:Network) = update()
            override fun onLost(network:Network) = update()
        }
        manager.registerDefaultNetworkCallback(callback,Handler(Looper.getMainLooper()))
        update()
        return { listening=false;manager.unregisterNetworkCallback(callback) }
    }
    fun release() {released=true;stopLoading();destroy()}
    fun hostActive(value:Boolean) {
        if(released || hostActive==value)return
        hostActive=value
        if(value)onResume() else onPause()
        if(pageReady)evaluateJavascript("window.setHostActive && window.setHostActive($value)",null)
        if(value){sendReplay();if(pageReady)sendDirection()}
    }
    fun pageStarted() { pageReady=false;sentReplay=null }
    fun pageFinished() {
        pageReady=true
        sendClarity()
        sendTrim()
        if(guidePoint!=null)sendGuide()
        if(planned!=null)sendCourse()
        if(climbArgs!="[],-1")sendClimbs()
        evaluateJavascript("window.setMapBrowsing && window.setMapBrowsing($interactive)",null)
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
                            private val showLayers: (WebView,String?,Boolean,String?,Boolean) -> Unit) : WebViewClient() {
    private val app = context.applicationContext
    private val offline = OfflineMaps.get(app)
    private val terrain by lazy { TerrainElevationStore(app) }
    private fun response(type: String, bytes: ByteArray, status: Int = 200) =
        WebResourceResponse(type, if (type.startsWith("image/")) null else "UTF-8", status,
            if (status == 200) "OK" else "Unavailable", mapOf("Cache-Control" to "no-store"), bytes.inputStream())

    override fun onPageStarted(view:WebView,url:String?,favicon:android.graphics.Bitmap?) { (view as? RideMapView)?.pageStarted() }
    override fun onPageFinished(view:WebView,url:String?) { (view as? RideMapView)?.pageFinished() }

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
                    "packs.json" -> {
                        val packs = JSONArray()
                        offline.packs().forEach { p -> packs.put(JSONObject()
                            .put("id",p.id).put("name",p.name).put("credit",p.attribution)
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
                    val tile = offline.tile(parts[1], parts[2].toInt(), parts[3].toInt(), parts[4].toInt(),
                        dark = uri.getQueryParameter("theme") == "dark",
                        pixels = uri.getQueryParameter("pixels")?.toIntOrNull() ?: 256)
                    if (tile != null) return response(tile.mime, tile.bytes)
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

internal data class MapTrim(val from:Double,val to:Double,val fit:Boolean)
internal data class RideMapDirection(val courseUp:Boolean, val moving:Boolean, val bearing:Int?)

@SuppressLint("SetJavaScriptEnabled")
@Composable internal fun MapSurface(mode: String, route: List<List<RoutePoint>>, modifier: Modifier,
                                   store: Store? = null, ride: Long? = null, pack: String = "",
                                   focus: RoutePoint? = null, samples: List<Sample> = emptyList(),
                                   replaySecond: Long? = null, replayMetric: String = "route", replayFollow: Boolean = false,active:Boolean=true,interactive:Boolean=true,
                                   bottomObscuredFraction:Float=0f,plannedCourse:BikeCourse?=null,guidePoint:RoutePoint?=null,pauses:List<ReplayPause> = emptyList(),replayPaused:Boolean=false,trim:MapTrim?=null,drawing:DrawingMapController?=null,
                                   terrainClimbs:List<TerrainClimb> = emptyList(),selectedClimb:Int=-1,
                                   overviewRequest:Int=0,onOverviewShown:()->Unit={},
                                   terrainSelection:TerrainSelectionController?=null,terrainCoverage:Set<TerrainTile>?=null,
                                   rideDirection:RideMapDirection?=null) {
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
        var pickerView by remember { mutableStateOf<WebView?>(null) }
        var pickerPack by remember { mutableStateOf<String?>(null) }
        var activeSource by remember { mutableStateOf<String?>(null) }
        var mixedSources by remember { mutableStateOf(false) }
        var centerKnown by remember { mutableStateOf(false) }
        if (pickerView!=null) MapLayerPicker(preferences, dismiss={
            pickerView?.evaluateJavascript("window.closeNativeMapLayers && window.closeNativeMapLayers()",null)
            pickerView=null
        },terrainPreview=mode=="terrain" || mode=="terrain-library",currentOfflinePackId=pickerPack,mapCenterKnown=centerKnown,activeMapSource=activeSource,mixedMapSources=mixedSources)
        AndroidView(modifier = modifier, factory = { ctx ->
            RideMapView(ctx,chosen,staticPreview=mode=="preview").apply {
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
                webViewClient = RideMapClient(ctx,route,store,ride,samples,pauses,mode=="terrain-library",terrainCoverage) { view,packId,known,actual,mixed ->
                    pickerPack=packId;centerKnown=known;activeSource=actual;mixedSources=mixed;pickerView=view
                }
                val cursor=focus?.let { "&lat=${it.lat}&lon=${it.lon}" }.orEmpty()
                val obscured=if(bottomObscuredFraction.isFinite())bottomObscuredFraction.coerceIn(0f,1f) else 0f
                val priority=if(chosen.preferOffline)"offline" else "online"
                loadUrl("https://$MAP_HOST/map/index.html?layerPicker=native&mode=$mode&pixels=$tilePixels&theme=$theme&source=${android.net.Uri.encode(chosen.online)}&priority=$priority&region=${android.net.Uri.encode(chosen.preferredRegionId.orEmpty())}&pack=$pack$cursor&coursePreview=${mode=="area" && plannedCourse!=null}&second=${replaySecond ?: -1}&metric=$replayMetric&follow=$replayFollow&obscured=$obscured&pauseLinks=${pauses.isNotEmpty()}")
            }
        }, onRelease = { if(web===it)web=null;it.release() }, update = { view ->
            view.clarity(tilePixels)
            view.direction(rideDirection)
            view.trimSelection(trim)
            view.climbs(climbArgs)
            view.showCourse(plannedCourse)
            view.guide(guidePoint)
            view.interactive(interactive)
            if(mode!="area")view.preferredSource(chosen)
            view.bottomObscured(bottomObscuredFraction)
            if(mode=="replay") view.replay(replaySecond,replayMetric,replayFollow,replayPaused)
        })
    }
}

@Composable internal fun RideRouteCard(route: List<List<RoutePoint>>, distanceM: Double, samples: List<Sample> = emptyList(), onExpand: () -> Unit) {
    if (route.isEmpty()) {
        Panel { Section("路线地图"); Label("这次骑行没有有效定位点。") }
        return
    }
    Column(Modifier.fillMaxWidth().clip(round).background(rc.surface)) {
        Box(Modifier.fillMaxWidth().height(218.dp)) {
            MapSurface("preview", route, Modifier.fillMaxSize(),samples=samples)
            // This preview is not another navigation target. Keep WebView out of the
            // gesture hit chain so a vertical swipe here scrolls the parent history.
            Box(Modifier.matchParentSize().semantics { contentDescription="路线预览" }.pointerInput(Unit) {
                awaitEachGesture { awaitFirstDown(requireUnconsumed=false);waitForUpOrCancellation() }
            })
        }
        Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Section("路线地图")
                Label(decimal(distanceM / 1000, 2) + " km" + if (route.size > 1) "  ·  ${route.size} 段轨迹" else "")
            }
            TextButton(onClick=onExpand,modifier=Modifier.heightIn(min=48.dp)) {
                Text("动态轨迹",color=rc.green,fontWeight=FontWeight.SemiBold,fontSize=14.sp)
            }
        }
    }
}

@Composable internal fun RideMap(route: List<List<RoutePoint>>, distanceM: Double, focusSample: Sample? = null, close: () -> Unit) {
    var manage by rememberSaveable { mutableStateOf(false) }
    Dialog(onDismissRequest = { if (manage) manage = false else close() },
        properties = DialogProperties(usePlatformDefaultWidth = false,decorFitsSystemWindows=false)) {
        ObserveDialogPerformance("route_map")
        Column(Modifier.fillMaxSize().background(rc.bg).safeDrawingPadding()) {
            if (manage) OfflineMapManager { manage = false } else {
                Row(Modifier.fillMaxWidth().heightIn(min=56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick=close) {RoadSymbol(RoadIcon.ChevronLeft,contentDescription="返回")}
                    Column(Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 5.dp)) {
                        Section("路线地图")
                        Label(if(focusSample!=null) "游标  "+clockText(focusSample.elapsedSec)+"  ·  "+decimal(focusSample.distanceM/1000,2)+" km"
                            else decimal(distanceM / 1000, 2) + " km")
                    }
                    TextButton(onClick = { manage = true }) { Text("离线地图") }
                }
                val focus=focusSample?.let { if(it.lat!=null && it.lon!=null) RoutePoint(it.lat,it.lon) else null }
                MapSurface("full", route, Modifier.fillMaxSize(),focus=focus)
            }
        }
    }
}

@Composable internal fun OfflineMapManager(close: () -> Unit) {
    OfflineMapsScreen(onBack=close)
}

@Composable internal fun LiveRideMap(store: Store, live: Live, locked: Boolean, wide: Boolean,active:Boolean=true,onBrowsingChanged:(Boolean)->Unit={},plannedCourse:BikeCourse?=null,guidePoint:RoutePoint?=null,
    overviewRequest:Int=0,onOverviewShown:()->Unit={}) {
    val context=LocalView.current.context
    val settings=remember(context){context.getSharedPreferences("settings",Context.MODE_PRIVATE)}
    var courseUp by remember(settings){mutableStateOf(settings.getBoolean("rideMapCourseUp",true))}
    val moving=live.state=="recording" && (live.recordedSpeedKmh ?: 0.0)>=5.0 &&
        live.fixMeasurementMs>0 && android.os.SystemClock.elapsedRealtime()-live.fixMeasurementMs in 0L..5_000L
    val direction=RideMapDirection(courseUp,moving,live.headingDeg?.takeIf {moving && it.isFinite()}?.let {Math.round(it).toInt() % 360})
    RideMapPage(live, locked, wide, active, onBrowsingChanged,overviewRequest=overviewRequest,courseUp=courseUp,
        changeOrientation={courseUp=!courseUp;settings.edit().putBoolean("rideMapCourseUp",courseUp).apply()}) { browsing ->
        MapSurface("live", emptyList(), Modifier.fillMaxSize(), store, live.rideId, active=active,
            interactive=browsing, plannedCourse=plannedCourse, guidePoint=guidePoint,overviewRequest=overviewRequest,onOverviewShown=onOverviewShown,
            rideDirection=direction)
    }
}

@Composable internal fun RideMapPage(live: Live, locked: Boolean, wide: Boolean, active: Boolean,
    onBrowsingChanged: (Boolean) -> Unit = {}, example: Boolean = false,overviewRequest:Int=0,courseUp:Boolean?=null,
    changeOrientation:()->Unit={}, surface: @Composable (Boolean) -> Unit) {
    var browsing by rememberSaveable(live.rideId) {mutableStateOf(false)}
    LaunchedEffect(locked,active) {if(locked || !active)browsing=false}
    LaunchedEffect(overviewRequest,locked,active) {if(overviewRequest>0 && active && !locked)browsing=true}
    SideEffect {onBrowsingChanged(browsing)}
    DisposableEffect(Unit) {onDispose {onBrowsingChanged(false)}}
    BackHandler(browsing) {browsing=false}
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically) {
            if(courseUp!=null) {
                TextButton(onClick=changeOrientation,enabled=!locked,shape=RoadShape.control,
                    modifier=Modifier.heightIn(min=48.dp).semantics {contentDescription=if(courseUp) "车头朝上，切换为北向上" else "北向上，切换为车头朝上"}) {
                    RoadSymbol(if(courseUp)RoadIcon.Location else RoadIcon.Straight,if(locked)rc.muted else rc.green,Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(if(courseUp) "车头朝上" else "北向上",color=if(locked)rc.muted else rc.green,fontSize=13.sp)
                }
                Spacer(Modifier.weight(1f))
            } else Text(if(browsing) "拖动浏览 · 双指缩放" else if(example) "示例路线" else "左右滑动切页",color=rc.muted,fontSize=12.sp,modifier=Modifier.weight(1f))
            TextButton(onClick={browsing=!browsing},enabled=!locked,shape=RoadShape.control,
                modifier=Modifier.heightIn(min=48.dp)) {
                RoadSymbol(if(browsing)RoadIcon.Location else RoadIcon.Expand,if(locked)rc.muted else rc.green,Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if(!browsing) "浏览地图" else if(example) "返回预览" else "返回跟随",color=if(locked)rc.muted else rc.green,fontSize=13.sp)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().clip(round)) {
            surface(browsing)
            if(!browsing && !locked) Box(Modifier.matchParentSize()
                .semantics {contentDescription=if(example) "示例路线地图" else "地图仪表，左右滑动切页；浏览地图按钮可开启地图操作"}
                .pointerInput(Unit) {awaitEachGesture {awaitFirstDown(requireUnconsumed=false);waitForUpOrCancellation()}})
            if (locked) Box(Modifier.matchParentSize().pointerInput(Unit) {
                awaitEachGesture { do { val event = awaitPointerEvent(); event.changes.forEach { it.consume() } }
                    while (event.changes.any { it.pressed }) }
            })
        }
        val readings=listOf(Triple("速度", decimal(live.speedKmh), "km/h"), Triple(live.power3sLabel, live.displayPower3s?.toString() ?: "—", "W"),
            Triple("心率", live.hr?.toString() ?: "—", "bpm"), Triple("距离", decimal(live.distanceM/1000,2), "km"),
            Triple("踏频", live.cadence?.toString() ?: "—", "rpm"), Triple("坡度", decimal(live.grade), "%"))
        AnimatedVisibility(visible=!browsing,enter=roadExpand(),
            exit=roadCollapse()) {
        Column(Modifier.fillMaxWidth().clip(RoadShape.inset).background(instrument)) {
            val columns=if(wide && LocalDensity.current.fontScale<=1.2f)6 else 3
            readings.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth().padding(horizontal=12.dp, vertical=if(wide) 2.dp else 7.dp),
                    horizontalArrangement=Arrangement.SpaceBetween, verticalAlignment=Alignment.CenterVertically) {
                    row.forEach { (label, value, unit) ->
                        Column(Modifier.weight(1f)) {
                            Caption("$label · $unit",10,instrumentMuted)
                            Numeral(value, if (wide) 23f else 29f, androidx.compose.ui.graphics.Color.White)
                        }
                    }
                }
            }
        }
        }
    }
}
