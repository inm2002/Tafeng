package cn.roadmeter

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

@Composable internal fun rememberCompositionMonitor():PerformanceMonitor {
    val context=LocalContext.current
    return remember(context) {Diagnostics.get(context).performance}
}

/** Inline deliberately: a separately skippable tracing child would undercount its parent's commits. */
@Composable internal inline fun ObserveUiComposition(section:String) {
    val monitor=rememberCompositionMonitor()
    val began=monitor.beginComposition()
    SideEffect {monitor.endComposition(section,began)}
}
