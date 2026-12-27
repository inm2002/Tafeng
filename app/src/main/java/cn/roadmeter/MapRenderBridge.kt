package cn.roadmeter

internal data class MapTrim(val from:Double,val to:Double,val fit:Boolean,
                            val focus:Double?=null,val focusRequest:Int=0,val stopPicker:Boolean=false)
internal data class RideMapDirection(val courseUp:Boolean, val moving:Boolean, val bearing:Int?, val zoom:Double?, val fixReady:Boolean)
internal data class LiveMapState(val detached:Boolean, val tools:Boolean)

/** One native update. Keep route identity out of equals/hashCode on the live path. */
internal class MapRenderState(
    val pixels: Int = 256,
    val direction: RideMapDirection? = null,
    val trim: MapTrim? = null,
    val climbArgs: String = "[],-1",
    val course: BikeCourse? = null,
    val guide: RoutePoint? = null,
    val interactive: Boolean = true,
    val live: LiveMapState? = null,
    val policyArgs: String? = null,
    obscured: Float = 0f,
    val replayArgs: String? = null,
    val catalogRevision: Long = 0,
    val terrainRevision: Long = 0,
    val shading: Boolean = false
) {
    val bottom = if (obscured.isFinite()) obscured.coerceIn(0f, 1f) else 0f
}

/**
 * The document and the Android host have independent lifetimes. Only diff against
 * what the current document actually received. Loading and paused maps retain
 * the latest state, never a backlog of cursor positions or course requests.
 */
internal class MapRenderBridge(initial: MapRenderState, private val evaluate: (String) -> Unit) {
    // course.json is the only reader outside the UI thread.
    @Volatile var current = initial
        private set
    private var sent: MapRenderState? = null
    private val initialPolicy = initial.policyArgs
    private var loadedCatalog = initial.catalogRevision
    private var loadedTerrain = initial.terrainRevision
    private var loadedShading = initial.shading
    private var courseRevision = 0
    private var overviewPending = false
    private var ready = false
    var active = true
        private set
    var released = false
        private set
    val visible get() = ready && active && !released

    fun pageStarted() {
        ready = false
        sent = null
    }

    fun pageFinished() {
        if (released || ready) return
        ready = true
        if (active) render(activating = true) else call("setHostActive", "false")
    }

    fun hostActive(value: Boolean) {
        if (released || active == value) return
        active = value
        if (!ready) return
        if (value) render(activating = true) else call("setHostActive", "false")
    }

    fun update(state: MapRenderState) {
        if (released) return
        current = state
        if (!state.interactive) overviewPending = false
        if (visible) render()
    }

    fun fitRecorded() {
        if (released || !current.interactive) return
        overviewPending = true
        if (visible) render()
    }

    fun release() {
        released = true
        sent = null
    }

    private fun call(name: String, args: String = "") = evaluate("window.$name && window.$name($args)")

    private fun render(activating: Boolean = false) {
        val old = sent
        val next = current
        if (old?.pixels != next.pixels) call("setOfflineTilePixels", next.pixels.toString())
        if (old?.trim != next.trim) next.trim?.let {
            call("setTrimRange", "${it.from},${it.to},${it.fit},${it.focus},${it.focusRequest},${it.stopPicker}")
        }
        if (old?.guide != next.guide) {
            call("setGuidePoint", next.guide?.let { "[${it.lat},${it.gpsLongitude()}]" } ?: "null")
        }
        if (old?.course !== next.course) showCourse(next.course)
        if ((old?.climbArgs ?: "[],-1") != next.climbArgs) call("setTerrainClimbs", next.climbArgs)
        if (old == null || old.interactive != next.interactive || old.live != next.live) {
            val live = next.live
            if (live == null) call("setMapBrowsing", next.interactive.toString())
            else call("setLiveMapState", "${next.interactive},${live.detached},${live.tools}")
        }
        // The initial URL sets the policy, and ride.js loads catalog and terrain on startup.
        if (next.policyArgs != null && (old?.policyArgs ?: initialPolicy) != next.policyArgs)
            call("setMapPolicy", next.policyArgs)
        if (loadedCatalog != next.catalogRevision) {
            call("refreshMapCatalog")
            loadedCatalog = next.catalogRevision
        }
        if (loadedTerrain != next.terrainRevision || loadedShading != next.shading) {
            call("refreshTerrainData")
            loadedTerrain = next.terrainRevision
            loadedShading = next.shading
        }
        if (activating) call("setHostActive", "true")
        if (activating || old?.direction != next.direction) next.direction?.let {
            call("setRideDirection", "${it.courseUp},${it.moving},${it.bearing},${it.zoom},${it.fixReady}")
        }
        if (old?.bottom != next.bottom) call("setBottomObscured", next.bottom.toString())
        if (next.replayArgs != null && old?.replayArgs != next.replayArgs) call("setReplay", next.replayArgs)
        if (overviewPending) {
            call("showRecordedOverview")
            overviewPending = false
        }
        sent = next
    }

    private fun showCourse(course: BikeCourse?) {
        // A slow response must not restore a route after the rider clears or replaces it.
        courseRevision++
        val command = if (course == null) "window.setCourseOverlay([])" else
            "fetch('course.json?r=$courseRevision').then(function(r){return r.json()}).then(function(s){if(window.courseRevision==$courseRevision)window.setCourseOverlay(s)}).catch(function(){})"
        evaluate("window.courseRevision=$courseRevision;if(window.setCourseOverlay){$command}")
    }
}
