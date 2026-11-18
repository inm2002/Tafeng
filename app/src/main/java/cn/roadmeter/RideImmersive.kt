package cn.roadmeter

import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

/** The live dashboard owns bar visibility only while it is the resumed screen. */
@Composable
internal fun RideImmersiveMode(activity:ComponentActivity, enabled:Boolean) {
    DisposableEffect(activity,enabled) {
        if(!enabled)return@DisposableEffect onDispose {}

        val window=activity.window
        val decor=window.decorView
        val lifecycle=activity.lifecycle
        val controller=WindowCompat.getInsetsController(window,decor)
        val originalBehavior=controller.systemBarsBehavior
        var disposed=false
        var ownsBars=false

        fun enter() {
            if(disposed || activity.isFinishing || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))return
            controller.systemBarsBehavior=WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
            ownsBars=true
            ViewCompat.requestApplyInsets(decor)
        }

        fun restore() {
            if(!ownsBars)return
            ownsBars=false
            controller.systemBarsBehavior=originalBehavior
            controller.show(WindowInsetsCompat.Type.systemBars())
            ViewCompat.requestApplyInsets(decor)
        }

        val observer=LifecycleEventObserver {_,event ->
            when(event) {
                Lifecycle.Event.ON_RESUME -> enter()
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> restore()
                else -> Unit
            }
        }
        // Reapply after returning from a system window, but never from a timer or
        // inset callback: an edge swipe must be allowed to reveal transient bars.
        val focusListener=ViewTreeObserver.OnWindowFocusChangeListener {focused -> if(focused)enter()}
        lifecycle.addObserver(observer)
        decor.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)
        enter()

        onDispose {
            disposed=true
            lifecycle.removeObserver(observer)
            decor.viewTreeObserver.takeIf {it.isAlive}?.removeOnWindowFocusChangeListener(focusListener)
            restore()
        }
    }
}
