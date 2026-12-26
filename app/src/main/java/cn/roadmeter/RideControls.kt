package cn.roadmeter

import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay

/** An open menu and a finger still on an action both suspend the idle timer. */
internal class RideControls(state:String,locked:Boolean,touchExploration:Boolean) {
    val pinned=state!="recording" || locked || touchExploration
    var shown by mutableStateOf(pinned)
        private set
    var pressed by mutableStateOf(false)
        private set
    var interaction by mutableIntStateOf(0)
        private set
    private var startedOnBar=false

    fun press() {
        pressed=true
        startedOnBar=false
        interaction++
    }

    fun markBarPress() { startedOnBar=true }

    fun release(tapOnBackground:Boolean) {
        pressed=false
        if(!pinned && !startedOnBar && tapOnBackground) shown=!shown
    }

    // WebView consumes pointer events, then reports confirmed taps on the UI thread.
    // A delayed callback cannot affect another page, an open menu, or the touch lock.
    fun mapTap(settled:Boolean,modalOpen:Boolean) {
        if(!settled || modalOpen || pinned) return
        interaction++
        shown=!shown
    }

    fun canExpire(menuOpen:Boolean)=shown && !pinned && !pressed && !menuOpen

    fun expire(previousInteraction:Int,menuOpen:Boolean) {
        if(previousInteraction==interaction && canExpire(menuOpen)) shown=false
    }
}

/** Initial goes from parent to child. A near miss between buttons should keep the bar open
 *  for another try. Observe only, so clicks and the hold-to-unlock gesture stay with the buttons. */
internal fun Modifier.rideActionBar(controls:RideControls)=pointerInput(controls) {
    if(controls.pinned) return@pointerInput
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
        controls.markBarPress()
    }
}

@Composable internal fun rememberRideControls(live:Live,locked:Boolean,page:Int,menuOpen:Boolean):RideControls {
    val manager=LocalContext.current.getSystemService(AccessibilityManager::class.java)
    var exploring by remember(manager) {mutableStateOf(manager?.isTouchExplorationEnabled==true)}
    DisposableEffect(manager) {
        val listener=AccessibilityManager.TouchExplorationStateChangeListener { exploring=it }
        manager?.addTouchExplorationStateChangeListener(listener)
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
    val controls=remember(live.rideId,live.startMs,live.state,locked,page,exploring) {
        RideControls(live.state,locked,exploring)
    }
    val interaction=controls.interaction
    val countdown=controls.canExpire(menuOpen)
    val menu by rememberUpdatedState(menuOpen)
    LaunchedEffect(controls,interaction,countdown) {
        if(countdown) {
            delay(5_000)
            controls.expire(interaction,menu)
        }
    }
    return controls
}

/** Observe the final pass without consuming taps intended for tabs, charts, or the map.
 *  New controls are composed only after release, so that tap can never activate them. */
internal fun Modifier.rideControlTaps(controls:RideControls)=pointerInput(controls) {
    if(controls.pinned) return@pointerInput
    awaitEachGesture {
        val down=awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
        controls.press()
        var candidate=true
        var tap=false
        try {
            do {
                val event=awaitPointerEvent(PointerEventPass.Final)
                val change=event.changes.singleOrNull()
                if(change==null || change.id!=down.id || change.isConsumed ||
                    (change.position-down.position).getDistance()>viewConfiguration.touchSlop ||
                    change.uptimeMillis-down.uptimeMillis>=viewConfiguration.longPressTimeoutMillis) candidate=false
                if(event.changes.none { it.pressed }) {
                    tap=candidate
                    break
                }
            } while(true)
        } finally {
            controls.release(tap)
        }
    }
}
