package cn.roadmeter

import androidx.compose.runtime.Composable
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

@Composable internal fun ObserveActivityPerformance(activity:ComponentActivity, monitor:PerformanceMonitor?) {
    DisposableEffect(activity,monitor) {
        if(monitor==null) return@DisposableEffect onDispose {}
        val detach=monitor.attach(activity.window,"main")
        val observer=LifecycleEventObserver { _,event ->
            when(event) {
                Lifecycle.Event.ON_RESUME -> monitor.foreground(true)
                Lifecycle.Event.ON_PAUSE -> monitor.foreground(false)
                else -> Unit
            }
        }
        activity.lifecycle.addObserver(observer)
        onDispose {
            activity.lifecycle.removeObserver(observer)
            monitor.foreground(false)
            detach()
        }
    }
}

@Composable internal fun rememberCompositionMonitor():PerformanceMonitor? {
    val context=LocalContext.current
    return remember(context) {Diagnostics.get(context)}.performance
}

/** Inline deliberately: a separately skippable tracing child would undercount its parent's commits. */
@Composable internal inline fun ObserveUiComposition(section:String) {
    val monitor=rememberCompositionMonitor() ?: return
    val began=monitor.beginComposition()
    SideEffect {monitor.endComposition(section,began)}
}
