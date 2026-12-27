package cn.roadmeter

import android.content.Context
import android.os.*
import android.view.FrameMetrics
import android.view.MotionEvent
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/** Passive frame callbacks; a one-second foreground heartbeat. No per-frame disk I/O or forced redraw. */
internal class PerformanceMonitor(appContext:Context,private val log:DiagnosticSink) {
    private val app=appContext.applicationContext
    private val power=app.getSystemService(PowerManager::class.java)
    private val thread=HandlerThread("Ride-performance",android.os.Process.THREAD_PRIORITY_BACKGROUND).apply {start()}
    private val worker=Handler(thread.looper)
    private val main=Handler(Looper.getMainLooper())
    private val windows=CopyOnWriteArrayList<TrackedWindow>()
    private class ScreenOverride(val name:String)
    private val screenOverrides=ArrayList<ScreenOverride>()
    @Volatile private var activeScreenOverride:String?=null
    @Volatile private var foreground=false
    @Volatile private var generation=0
    @Volatile private var page=Page("starting","idle",null)
    private var lastStackMs= -30_000L
    private var lastDelayMs= -2_000L
    private var lastResourceMs=0L
    private var lastCpuMs=0L
    private var pendingProbe:Long?=null
    private val compositionStats=CompositionStats()
    @Volatile private var lastInteractionUptime= -10_000L
    private var lastInteractiveStackMs= -5_000L
    private data class Page(val screen:String,val state:String,val ride:Long?) {
        fun fields()=mapOf("screen" to screen,"state" to state,"viewedRideId" to ride)
    }
    fun screen(name:String,state:String,ride:Long?) {page=Page(name.take(48),state.take(24),ride)}
    /** Same-Window overlays only change attribution, never install a duplicate frame listener. */
    @Synchronized fun pushScreenOverride(name:String):()->Unit {
        val entry=ScreenOverride(name.take(48))
        screenOverrides.add(entry)
        activeScreenOverride=entry.name
        return {synchronized(this) {
            screenOverrides.remove(entry)
            activeScreenOverride=screenOverrides.lastOrNull()?.name
        };Unit}
    }
    private fun effectivePage():Page=activeScreenOverride?.let {page.copy(screen=it)} ?: page
    fun beginComposition():Long=if(foreground)SystemClock.elapsedRealtimeNanos() else -1L
    fun endComposition(section:String,began:Long) {
        if(!foreground || began<0)return
        compositionStats.record(effectivePage().screen,section,SystemClock.elapsedRealtimeNanos()-began)
    }
    fun homeScroll(scrolling:Boolean,first:Int?,last:Int?,visible:Int) {
        if(!foreground)return
        if(scrolling)lastInteractionUptime=SystemClock.uptimeMillis()
        log.event("performance","home_scroll",mapOf("screen" to "home","scrolling" to scrolling,
            "firstItem" to first,"lastItem" to last,"visibleItems" to visible))
    }
    private fun flushCompositions(reason:String) {
        compositionStats.drain().forEach {fields->log.event("performance","composition_summary",fields+mapOf("reason" to reason))}
    }
    private fun currentPage():Page {
        // COW iterator is one snapshot; size + listIterator(size) can race a main-thread detach.
        var modal:String?=null
        for(window in windows)if(window.label!="main")modal=window.label
        return modal?.let {page.copy(screen=it)} ?: effectivePage()
    }
    fun attach(window:Window,label:String):()->Unit {
        val tracked=TrackedWindow(window,label)
        windows.add(tracked)
        try {window.addOnFrameMetricsAvailableListener(tracked.listener,worker)}
        catch(error:RuntimeException) {
            windows.remove(tracked)
            log.event("performance","window_unavailable",mapOf("window" to label,"type" to error.javaClass.name))
            return {}
        }
        val callback=window.callback
        var touchX=0f;var touchY=0f;var touchStart=0L;var pointers=0
        val observer=object:Window.Callback by callback {
            override fun dispatchTouchEvent(event:MotionEvent):Boolean {
                if(event.actionMasked==MotionEvent.ACTION_DOWN) {
                    if(foreground)lastInteractionUptime=SystemClock.uptimeMillis()
                    touchX=event.x;touchY=event.y;touchStart=event.eventTime;pointers=1
                }
                pointers=maxOf(pointers,event.pointerCount)
                if(event.actionMasked==MotionEvent.ACTION_UP && touchStart>0 && foreground) {
                    val density=app.resources.displayMetrics.density.coerceAtLeast(.1f)
                    val dx=(event.x-touchX)/density;val dy=(event.y-touchY)/density
                    if(kotlin.math.abs(dx)>=24 || kotlin.math.abs(dy)>=24)log.event("performance","gesture",
                        (if(label=="main")effectivePage() else page.copy(screen=label)).fields()+mapOf("window" to label,
                            "gestureDurationMs" to event.eventTime-touchStart,"gestureDxDp" to dx,"gestureDyDp" to dy,"pointerCount" to pointers))
                    touchStart=0L
                }
                if(event.actionMasked==MotionEvent.ACTION_CANCEL)touchStart=0L
                return callback.dispatchTouchEvent(event)
            }
        }
        window.callback=observer
        val display=app.resources.displayMetrics
        log.event("performance","window_attached",mapOf("window" to label,"widthPx" to display.widthPixels,
            "heightPx" to display.heightPixels,"density" to display.density,
            "fontScale" to app.resources.configuration.fontScale,"refreshHz" to window.decorView.display?.refreshRate))
        return {
            tracked.attached=false
            if(window.callback===observer)window.callback=callback
            runCatching {window.removeOnFrameMetricsAvailableListener(tracked.listener)}
            windows.remove(tracked)
            worker.post {tracked.flush("detached");log.event("performance","window_detached",mapOf("window" to label))}
        }
    }
    fun foreground(value:Boolean) {
        if(foreground==value)return
        foreground=value;generation++
        val token=generation
        // All timer mutations share the worker queue, so pause/resume cannot duplicate a timer chain.
        worker.post {
            worker.removeCallbacks(heartbeat);worker.removeCallbacks(periodic)
            if(token!=generation)return@post
            pendingProbe=null
            if(value) {
                lastResourceMs=SystemClock.uptimeMillis();lastCpuMs=android.os.Process.getElapsedCpuTime()
                log.event("performance","monitor_started",page.fields()+mapOf("frameSummaryMs" to 10_000,"heartbeatMs" to 1000,"stallThresholdMs" to 250))
                worker.postDelayed(heartbeat,1000);worker.postDelayed(periodic,10_000)
            } else {
                windows.forEach {it.flush("paused")}
                flushCompositions("paused")
                log.event("performance","monitor_stopped",page.fields())
            }
        }
    }
    /** Wait only on an export IO coroutine, never the main thread or recorder worker. */
    fun flushForExport() {
        check(Looper.myLooper()!=Looper.getMainLooper())
        val done=java.util.concurrent.CountDownLatch(1)
        worker.post {try {windows.forEach {it.flush("export")};flushCompositions("export")} finally {done.countDown()}}
        if(!done.await(2,java.util.concurrent.TimeUnit.SECONDS))log.event("performance","flush_timeout")
    }
    private val periodic=object:Runnable {
        override fun run() {
            if(!foreground)return
            windows.forEach {it.flush("interval")}
            flushCompositions("interval")
            val now=SystemClock.uptimeMillis();val cpu=android.os.Process.getElapsedCpuTime()
            val runtime=Runtime.getRuntime()
            log.event("performance","resources",currentPage().fields()+mapOf(
                "intervalUptimeMs" to now-lastResourceMs,"processCpuMs" to cpu-lastCpuMs,
                "javaHeapUsedBytes" to runtime.totalMemory()-runtime.freeMemory(),"javaHeapMaxBytes" to runtime.maxMemory(),
                "nativeHeapBytes" to Debug.getNativeHeapAllocatedSize(),"powerSaveMode" to power.isPowerSaveMode,
                "thermalStatus" to if(Build.VERSION.SDK_INT>=29)power.currentThermalStatus else null))
            lastResourceMs=now;lastCpuMs=cpu
            worker.postDelayed(this,10_000)
        }
    }
    private val heartbeat=object:Runnable {
        override fun run() {
            if(!foreground)return
            if(power.isInteractive && pendingProbe==null) {
                val token=generation;val sent=SystemClock.uptimeMillis();val wall=System.currentTimeMillis()
                pendingProbe=sent
                val context=currentPage();val ack=AtomicBoolean(false)
                // Short scroll jank rarely reaches the 250ms watchdog. Sample once at 80ms only
                // after interaction, at most once every five seconds, without changing stall semantics.
                if(sent-lastInteractionUptime in 0L..1500L && sent-lastInteractiveStackMs>=5000L)worker.postDelayed({
                    val now=SystemClock.uptimeMillis()
                    if(foreground && token==generation && power.isInteractive && !ack.get() && now-lastInteractiveStackMs>=5000L) {
                        lastInteractiveStackMs=now
                        val stack=Looper.getMainLooper().thread.stackTrace
                        log.event("performance","main_thread_sample",context.fields()+mapOf("reason" to "interactive_delay",
                            "sampleThresholdMs" to 80,"delayAtCaptureMs" to now-sent,"probeUptimeMs" to sent,"probeWallMs" to wall,
                            "stack" to stack.take(16).map {it.toString()},"stackDepth" to stack.size,"stackTruncated" to (stack.size>16)))
                    }
                },80)
                main.post {
                    val delay=SystemClock.uptimeMillis()-sent
                    ack.set(true)
                    worker.post {
                        if(pendingProbe==sent)pendingProbe=null
                        if(foreground && token==generation && delay>=100 && sent-lastDelayMs>=2000) {
                            lastDelayMs=sent
                            log.event("performance","main_thread_delay",context.fields()+mapOf("delayMs" to delay,"probeUptimeMs" to sent,"probeWallMs" to wall))
                        }
                    }
                }
                worker.postDelayed({
                    val now=SystemClock.uptimeMillis()
                    if(foreground && token==generation && power.isInteractive && !ack.get() && now-lastStackMs>=30_000) {
                        lastStackMs=now
                        // StackTraceElement contains class/method/file/line only, never view text or locals.
                        val fullStack=Looper.getMainLooper().thread.stackTrace
                        val stack=fullStack.take(16).map {it.toString()}
                        log.event("performance","main_thread_stall",context.fields()+mapOf(
                            "delayAtCaptureMs" to now-sent,"probeUptimeMs" to sent,"probeWallMs" to wall,
                            "stack" to stack,"stackDepth" to fullStack.size,"stackTruncated" to (fullStack.size>16)))
                    }
                },250)
            }
            worker.postDelayed(this,1000)
        }
    }
    private inner class TrackedWindow(val window:Window,val label:String) {
        @Volatile var attached=true
        private var stats=PerformanceStats()
        private var refreshStats=RefreshBudgetStats()
        private var context=pageForWindow()
        private var start=SystemClock.elapsedRealtime()
        private var lastSlow= -2000L
        private var refreshCheckedAt=Long.MIN_VALUE
        private var measuredRefreshHz:Double?=null
        private fun refreshRate(now:Long):Double? {
            if(refreshCheckedAt==Long.MIN_VALUE || now-refreshCheckedAt>=1000L) {
                refreshCheckedAt=now
                measuredRefreshHz=runCatching {window.decorView.display?.refreshRate?.toDouble()}.getOrNull()
                    ?.takeIf {it.isFinite() && it>0}
            }
            return measuredRefreshHz
        }
        private fun pageForWindow()=if(label=="main")effectivePage() else page.copy(screen=label)
        fun flush(reason:String) {
            if(stats.hasData())log.event("performance","frame_summary",context.fields()+stats.fields()+mapOf(
                "window" to label,"startElapsedMs" to start,"reason" to reason))
            if(refreshStats.hasData())log.event("performance","refresh_budget_summary",context.fields()+refreshStats.fields()+mapOf(
                "window" to label,"startElapsedMs" to start,"reason" to reason))
            stats=PerformanceStats();refreshStats=RefreshBudgetStats();start=SystemClock.elapsedRealtime()
        }
        val listener=Window.OnFrameMetricsAvailableListener { _,metric,dropped ->
            if(attached && foreground) {
                val next=pageForWindow()
                if(next!=context) {flush("screen_changed");context=next}
                val total=metric.getMetric(FrameMetrics.TOTAL_DURATION)
                val first=metric.getMetric(FrameMetrics.FIRST_DRAW_FRAME)==1L
                val deadline=if(Build.VERSION.SDK_INT>=31)metric.getMetric(FrameMetrics.DEADLINE) else -1L
                val observedHz=refreshRate(SystemClock.elapsedRealtime())
                val hz=observedHz ?: 60.0
                val budget=if(deadline>0)deadline else (1_000_000_000.0/hz).toLong()
                stats.add(total,budget,first,dropped,deadline>0)
                refreshStats.add(total,observedHz,first,dropped)
                if(!first && total>=50_000_000) {
                    val now=SystemClock.elapsedRealtime()
                    if(now-lastSlow>=2000) {
                        lastSlow=now
                        fun duration(id:Int)=metric.getMetric(id).takeIf {it>=0}?.div(1_000_000.0)
                        log.event("performance","slow_frame",context.fields()+mapOf(
                            "window" to label,"durationMs" to total/1_000_000.0,"budgetMs" to budget/1_000_000.0,
                            "budgetSource" to if(deadline>0)"deadline" else "refresh_estimate","refreshHz" to hz,
                            "unknownDelayMs" to duration(FrameMetrics.UNKNOWN_DELAY_DURATION),
                            "inputMs" to duration(FrameMetrics.INPUT_HANDLING_DURATION),"animationMs" to duration(FrameMetrics.ANIMATION_DURATION),
                            "layoutMs" to duration(FrameMetrics.LAYOUT_MEASURE_DURATION),"drawMs" to duration(FrameMetrics.DRAW_DURATION),
                            "syncMs" to duration(FrameMetrics.SYNC_DURATION),"commandMs" to duration(FrameMetrics.COMMAND_ISSUE_DURATION),
                            "swapMs" to duration(FrameMetrics.SWAP_BUFFERS_DURATION),
                            "gpuMs" to if(Build.VERSION.SDK_INT>=31)duration(FrameMetrics.GPU_DURATION) else null))
                    } else stats.suppressedSlowEvents++
                }
            }
        }
    }
}

/** Compose dialogs own a separate Window; the Activity frame listener cannot see its frames. */
@Composable internal fun ObserveDialogPerformance(label:String) {
    val view=LocalView.current
    val monitor=Diagnostics.get(view.context).performance
    DisposableEffect(view,label,monitor) {
        val window=(view.parent as? DialogWindowProvider)?.window
        val detach=window?.let { monitor?.attach(it,label) }
        onDispose {detach?.invoke()}
    }
}
