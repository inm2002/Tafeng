package cn.roadmeter

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.view.View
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
    "ride.js" to "application/javascript", "viewport.js" to "application/javascript", "replay.js" to "application/javascript", "leaflet.css" to "text/css", "ride.css" to "text/css")
private val tilePath = Regex("/[0-9]{1,2}/[0-9]+/[0-9]+\\.png")
private val localTile = Regex("tiles/([A-Za-z0-9_-]+)/([0-9]{1,2})/([0-9]{1,10})/([0-9]{1,10})")

/** Retain a single page; recomposition only sends a changed cursor/metric once it is ready. */
private class RideMapView(context:Context,private val initialSource:String):WebView(context) {
    private var pageReady=false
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
    private var interactive=true
    private var source=initialSource
    fun preferredSource(value:String) {
        if(released || source==value)return
        source=value
        if(pageReady)sendSource()
    }
    private fun sendSource() {
        evaluateJavascript("window.setPreferredMapSource && window.setPreferredMapSource("+JSONObject.quote(source)+")",null)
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
        if(pageReady)evaluateJavascript("window.setMapBrowsing && window.setMapBrowsing($value)",null)
    }
    private var released=false
    fun release() {released=true;stopLoading();destroy()}
    fun hostActive(value:Boolean) {
        if(released || hostActive==value)return
        hostActive=value
        if(value)onResume() else onPause()
        if(pageReady)evaluateJavascript("window.setHostActive && window.setHostActive($value)",null)
        if(value)sendReplay()
    }
    fun pageStarted() { pageReady=false;sentReplay=null }
    fun pageFinished() {
        pageReady=true
        if(planned!=null)sendCourse()
        evaluateJavascript("window.setMapBrowsing && window.setMapBrowsing($interactive)",null)
        if(source!=initialSource)sendSource()
        evaluateJavascript("window.setHostActive && window.setHostActive($hostActive)",null)
        evaluateJavascript("window.setBottomObscured && window.setBottomObscured($obscuredFraction)",null)
        sendReplay()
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
                            private val store: Store?, private val ride: Long?, private val samples: List<Sample>, private val pauses:List<ReplayPause>) : WebViewClient() {
    private val app = context.applicationContext
    private val offline = OfflineMaps.get(app)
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
                val parts = localTile.matchEntire(name)?.groupValues
                if (parts != null) {
                    val tile = offline.tile(parts[1], parts[2].toInt(), parts[3].toInt(), parts[4].toInt(),
                        dark = uri.getQueryParameter("theme") == "dark")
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
        // Keep the map in its local page. Open fixed attribution links in the system browser.
        if (request.isForMainFrame && request.hasGesture() && uri.toString() in setOf(
                "https://www.openstreetmap.org/copyright", "https://openfreemap.org/", "https://openmaptiles.org/")) {
            try {
                app.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, uri)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: android.content.ActivityNotFoundException) {
                android.widget.Toast.makeText(app, "暂时无法打开链接", android.widget.Toast.LENGTH_SHORT).show()
            }
            return true
        }
        if(request.isForMainFrame && uri.scheme=="https" && uri.host==MAP_HOST && uri.path=="/map/select-source") {
            val source=uri.getQueryParameter("source")
            if(source!=null)offline.selectSource(source)
        }
        return true
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable internal fun MapSurface(mode: String, route: List<List<RoutePoint>>, modifier: Modifier,
                                   store: Store? = null, ride: Long? = null, pack: String = "",
                                   focus: RoutePoint? = null, samples: List<Sample> = emptyList(),
                                   replaySecond: Long? = null, replayMetric: String = "route", replayFollow: Boolean = false,active:Boolean=true,interactive:Boolean=true,
                                   bottomObscuredFraction:Float=0f,plannedCourse:BikeCourse?=null,pauses:List<ReplayPause> = emptyList(),replayPaused:Boolean=false) {
    val theme = if (rc.dark) "dark" else "light"
    val parentView=LocalView.current
    val preferences=remember(parentView) {parentView.context.getSharedPreferences("settings",Context.MODE_PRIVATE)}
    val chosen=rememberMapSources(preferences).current
    var web by remember {mutableStateOf<RideMapView?>(null)}
    DisposableEffect(web,parentView,active) {
        val target=web
        val lifecycle=parentView.findViewTreeLifecycleOwner()?.lifecycle
        fun update() {target?.hostActive(active && lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED)!=false)}
        val observer=LifecycleEventObserver {_,_ -> update()}
        lifecycle?.addObserver(observer);update()
        onDispose {lifecycle?.removeObserver(observer);target?.hostActive(false)}
    }
    // List.hashCode walks every coordinate. Do not pay that cost on each replay tick.
    val contentKey=remember(route,samples,pauses) { Any() }
    key(mode, ride, theme, contentKey, pack, focus) {
        AndroidView(modifier = modifier, factory = { ctx ->
            RideMapView(ctx,chosen).apply {
                web=this
                bottomObscured(bottomObscuredFraction)
                settings.javaScriptEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                @Suppress("DEPRECATION")
                if(android.os.Build.VERSION.SDK_INT>=29) settings.forceDark=android.webkit.WebSettings.FORCE_DARK_OFF
                if(android.os.Build.VERSION.SDK_INT>=33) settings.isAlgorithmicDarkeningAllowed=false
                settings.userAgentString = "RoadMeter/0.6 (Android; cn.roadmeter) " + settings.userAgentString
                if (mode == "preview") { isFocusable=false;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
                webViewClient = RideMapClient(ctx, route, store, ride, samples,pauses)
                val cursor=focus?.let { "&lat=${it.lat}&lon=${it.lon}" }.orEmpty()
                val obscured=if(bottomObscuredFraction.isFinite())bottomObscuredFraction.coerceIn(0f,1f) else 0f
                loadUrl("https://$MAP_HOST/map/index.html?mode=$mode&theme=$theme&source=${android.net.Uri.encode(chosen)}&pack=$pack$cursor&second=${replaySecond ?: -1}&metric=$replayMetric&follow=$replayFollow&obscured=$obscured&pauseLinks=${pauses.isNotEmpty()}")
            }
        }, onRelease = { if(web===it)web=null;it.release() }, update = { view ->
            view.showCourse(plannedCourse)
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
    var pack by rememberSaveable { mutableStateOf<OfflineMapPack?>(null) }
    val current = pack
    androidx.activity.compose.BackHandler(current != null) { pack = null }
    if (current == null) OfflineMapsScreen(onBack=close, onPreview={pack=it})
    else OfflineMapPreview(current) {pack=null}
}

@Composable internal fun LiveRideMap(store: Store, live: Live, locked: Boolean, wide: Boolean,active:Boolean=true,onBrowsingChanged:(Boolean)->Unit={},plannedCourse:BikeCourse?=null) {
    var browsing by rememberSaveable(live.rideId) {mutableStateOf(false)}
    LaunchedEffect(locked,active) {if(locked || !active)browsing=false}
    SideEffect {onBrowsingChanged(browsing)}
    DisposableEffect(Unit) {onDispose {onBrowsingChanged(false)}}
    BackHandler(browsing) {browsing=false}
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically) {
            Text(if(browsing) "拖动浏览 · 双指缩放" else "左右滑动切页",color=rc.muted,fontSize=12.sp,modifier=Modifier.weight(1f))
            TextButton(onClick={browsing=!browsing},enabled=!locked,shape=RoadShape.control,
                modifier=Modifier.heightIn(min=48.dp)) {
                RoadSymbol(if(browsing)RoadIcon.Location else RoadIcon.Expand,if(locked)rc.muted else rc.green,Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if(browsing) "返回跟随" else "浏览地图",color=if(locked)rc.muted else rc.green,fontSize=13.sp)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().clip(round)) {
            MapSurface("live", emptyList(), Modifier.fillMaxSize(), store, live.rideId,active=active,interactive=browsing,plannedCourse=plannedCourse)
            if(!browsing && !locked) Box(Modifier.matchParentSize()
                .semantics {contentDescription="地图仪表，左右滑动切页；浏览地图按钮可开启地图操作"}
                .pointerInput(Unit) {awaitEachGesture {awaitFirstDown(requireUnconsumed=false);waitForUpOrCancellation()}})
            if (locked) Box(Modifier.matchParentSize().pointerInput(Unit) {
                awaitEachGesture { do { val event = awaitPointerEvent(); event.changes.forEach { it.consume() } }
                    while (event.changes.any { it.pressed }) }
            })
        }
        val readings=listOf(Triple("速度", decimal(live.speedKmh), "km/h"), Triple("3 秒功率", live.power3s?.toString() ?: "—", "W"),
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
