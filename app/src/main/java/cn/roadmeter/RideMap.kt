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
// Constructed only by AndroidView with the selected map and interaction mode.
// XML inflation cannot provide these required parameters.
@SuppressLint("ViewConstructor")
private class RideMapView(context: Context, initial: MapRenderState, private val staticPreview: Boolean) : WebView(context) {
    val render = MapRenderBridge(initial) { evaluateJavascript(it, null) }
    private val acceptsInput get() = !staticPreview && render.visible && render.current.interactive
    private var pickTrim: ((List<Double>) -> Unit)? = null
    private var detachMap: (() -> Unit)? = null
    private var tapMap: (() -> Unit)? = null

    fun update(state: MapRenderState, onPick: ((List<Double>) -> Unit)?, onDetach: (() -> Unit)?, onTap: (() -> Unit)?) {
        if (render.released) return
        pickTrim = onPick
        detachMap = onDetach
        tapMap = onTap
        if (!state.interactive && render.current.interactive) parent?.requestDisallowInterceptTouchEvent(false)
        render.update(state)
    }

    // Callbacks and the current trim can change before the posted event runs.
    fun trimEvent(indices: List<Double>) {
        val selection = render.current.trim ?: return
        if (!acceptsInput) return
        post {
            if (acceptsInput && render.current.trim == selection) pickTrim?.invoke(indices)
        }
    }

    fun liveEvent(detach: Boolean) {
        if (!acceptsInput || render.current.live == null) return
        post {
            if (!acceptsInput || render.current.live == null) return@post
            if (detach) detachMap?.invoke() else tapMap?.invoke()
        }
    }

    fun readMap(expression: String, done: (String?) -> Unit) {
        if (!render.visible) return done(null)
        evaluateJavascript(expression) { value -> done(value.takeIf { render.visible }) }
    }

    private val zoomInId=View.generateViewId()
    private val zoomOutId=View.generateViewId()
    override fun onInitializeAccessibilityNodeInfo(info:android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if(acceptsInput){
            info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(zoomInId,"放大地图"))
            info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(zoomOutId,"缩小地图"))
        }
    }
    override fun performAccessibilityAction(action:Int,arguments:android.os.Bundle?):Boolean {
        if((action==zoomInId || action==zoomOutId) && acceptsInput){
            evaluateJavascript(if(action==zoomInId)"window.adjustMapZoom(1)" else "window.adjustMapZoom(-1)",null)
            return true
        }
        return super.performAccessibilityAction(action,arguments)
    }
    override fun dispatchTouchEvent(event:MotionEvent):Boolean {
        if(!acceptsInput)return false
        // A drag starting on an editor map belongs to Leaflet for the whole gesture,
        // including a second finger. The surrounding form can scroll outside the map.
        if(event.actionMasked==MotionEvent.ACTION_DOWN)parent?.requestDisallowInterceptTouchEvent(true)
        val handled=super.dispatchTouchEvent(event)
        if(!handled || event.actionMasked==MotionEvent.ACTION_UP || event.actionMasked==MotionEvent.ACTION_CANCEL)
            parent?.requestDisallowInterceptTouchEvent(false)
        return handled
    }
    private var stopNetworkObserver:(()->Unit)?=null
    fun observeNetwork(): () -> Unit {
        if (render.released) return {}
        val manager=context.getSystemService(ConnectivityManager::class.java) ?: return {}
        var listening=true
        var previous:Boolean?=null
        fun update() {
            if(!listening || render.released)return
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
        if (render.released) return
        render.release()
        detachMap=null
        tapMap=null
        pickTrim=null
        stopNetworkObserver?.invoke()
        // Remove only our child. Compose owns the outer AndroidView and its holder.
        (parent as? FrameLayout)?.removeView(this)
        if (!rendererGone) stopLoading()
        destroy()
    }
    fun hostActive(value: Boolean) {
        if (render.released || render.active == value) return
        if (value) onResume() else onPause()
        render.hostActive(value)
    }
}

private class RideMapClient(context: Context, private val route: List<List<RoutePoint>>,
                            store: Store?, ride: Long?, samples: List<Sample>, pauses:List<ReplayPause>,
                            terrainLibrary:Boolean, terrainCoverage:Set<TerrainTile>?,
                            private val rendererLost:(RideMapView,Boolean)->Unit,
                            private val showLayers: (WebView,String?,Boolean,String?,Boolean) -> Unit) : WebViewClient() {
    private val app = context.applicationContext
    private val resources = RideMapResources(app, route, store, ride, samples, pauses, terrainLibrary, terrainCoverage)

    override fun onPageStarted(view:WebView,url:String?,favicon:android.graphics.Bitmap?) { (view as? RideMapView)?.render?.pageStarted() }
    override fun onPageFinished(view:WebView,url:String?) { (view as? RideMapView)?.render?.pageFinished() }

    override fun onRenderProcessGone(view:WebView,detail:RenderProcessGoneDetail):Boolean {
        // WebViews can share a renderer. Android calls us separately for each affected map.
        val map=view as? RideMapView ?: return false
        map.release(rendererGone=true)
        rendererLost(map,detail.didCrash())
        return true
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
        resources.request(request.url, (view as? RideMapView)?.render?.current?.course)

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
            if(source!=null)OfflineMaps.get(app).selectSource(source)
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

private val MapSources.priority get() = if (preferOffline) "offline" else "online"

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
    val climbArgs=remember(terrainClimbs,selectedClimb,theme) {
        val ranges=JSONArray()
        terrainClimbs.forEachIndexed { i,hill->ranges.put(JSONArray().put(hill.startM).put(hill.endM).put(climbColorHex(i,theme=="dark"))) }
        "$ranges,$selectedClimb"
    }
    LaunchedEffect(web,overviewRequest,interactive,active) {
        if(web!=null && active && interactive && overviewRequest>0){web?.render?.fitRecorded();onOverviewShown()}
    }
    val terrainRevision by TerrainElevationStore.revision.collectAsState()
    val shading=rememberTerrainShading(preferences)
    val policyArgs = remember(mode, chosen) {
        if (mode == "area") null else listOf(chosen.online, chosen.priority, chosen.preferredRegionId.orEmpty())
            .joinToString(",") { JSONObject.quote(it) }
    }
    val replayArgs = if (mode == "replay") remember(replaySecond, replayMetric, replayFollow, replayPaused) {
        "${replaySecond ?: -1},${JSONObject.quote(replayMetric)},$replayFollow,$replayPaused"
    } else null
    val display = MapRenderState(
        pixels = tilePixels, direction = rideDirection, trim = trim, climbArgs = climbArgs,
        course = plannedCourse, guide = guidePoint, interactive = interactive, live = liveState,
        policyArgs = policyArgs, obscured = bottomObscuredFraction, replayArgs = replayArgs,
        catalogRevision = catalogRevision, terrainRevision = terrainRevision, shading = shading
    )
    DisposableEffect(drawing, web) {
        val target = web
        if (drawing != null && target != null && mode == "draw") drawing.readCenter = { done ->
            target.readMap("window.drawingCenter ? window.drawingCenter() : null") { payload ->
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
            target.readMap("window.selectedTerrainBounds ? window.selectedTerrainBounds() : null") { raw->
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
                    .fillMaxHeight(1f - display.bottom),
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
                    RideMapView(ctx,display,staticPreview=mode=="preview")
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
                    loadUrl("https://$MAP_HOST/map/index.html?layerPicker=native&mode=$mode&pixels=$tilePixels&theme=$theme&source=${android.net.Uri.encode(chosen.online)}&priority=${chosen.priority}&region=${android.net.Uri.encode(chosen.preferredRegionId.orEmpty())}&pack=$pack$cursor&coursePreview=${mode=="area" && plannedCourse!=null}&second=${replaySecond ?: -1}&metric=$replayMetric&follow=$replayFollow&obscured=${display.bottom}&pauseLinks=${pauses.isNotEmpty()}")
                }
                container
            }, onRelease = { container ->
                val view=container.getChildAt(0) as? RideMapView
                if (web===view) web=null
                view?.release()
            }, update = { container ->
                (container.getChildAt(0) as? RideMapView)?.update(
                    display, if (mode == "trim") onTrimPick else null, onMapDetached, onMapTap
                )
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
