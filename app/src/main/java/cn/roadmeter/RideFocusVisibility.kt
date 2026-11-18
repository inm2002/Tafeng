package cn.roadmeter

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/** Visibility is a UI lease, separate from the recording service's longer lifetime. */
@Composable internal fun RideFocusVisibility(enabled:Boolean) {
    val context=LocalContext.current
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle,enabled) {
        val focus=RideFocus.get(context)
        fun update() {focus.setMeterVisible(enabled && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))}
        val observer=LifecycleEventObserver {_,_ ->update()}
        lifecycle.addObserver(observer);update()
        onDispose {lifecycle.removeObserver(observer);focus.setMeterVisible(false)}
    }
}
