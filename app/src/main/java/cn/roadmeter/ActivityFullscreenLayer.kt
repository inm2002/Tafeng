package cn.roadmeter

import android.app.Activity
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/** Configure inset dispatch before the first composition, including Android 8–10 siblings. */
internal fun ComponentActivity.setFullscreenReadyContent(content:@Composable ()->Unit) {
    val root=ComposeView(this).apply {
        consumeWindowInsets=false
        setContent(content)
    }
    setContentView(root,ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT))
}

/**
 * A full-screen surface inside the Activity's existing window, not a floating Dialog.
 * MATCH_PARENT uses the measured content bounds after every configuration/inset change.
 * This avoids OEM dialog origins and display-metric widths disagreeing after rotation.
 */
@Composable internal fun ActivityFullscreenLayer(activity:Activity,onDismiss:()->Unit,
    screenName:String="comparison_chart",immersive:Boolean=true,content:@Composable ()->Unit) {
    val parentComposition=rememberCompositionContext()
    val currentContent by rememberUpdatedState(content)
    val currentDismiss by rememberUpdatedState(onDismiss)
    val window=activity.window
    val controller=WindowCompat.getInsetsController(window,window.decorView)
    val existingInsets=ViewCompat.getRootWindowInsets(window.decorView)
    // These values survive the landscape recreation, so the recreated full-screen
    // Activity does not mistake its own hidden bars for the user's original state.
    @Suppress("DEPRECATION")
    val statusWasVisible=rememberSaveable {existingInsets?.isVisible(WindowInsetsCompat.Type.statusBars())
        ?: (window.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_FULLSCREEN==0)}
    @Suppress("DEPRECATION")
    val navigationWasVisible=rememberSaveable {existingInsets?.isVisible(WindowInsetsCompat.Type.navigationBars())
        ?: (window.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION==0)}
    val originalBehavior=rememberSaveable {controller.systemBarsBehavior}
    val originalCutout=rememberSaveable {if(Build.VERSION.SDK_INT>=28)window.attributes.layoutInDisplayCutoutMode else 0}
    val overlayId=rememberSaveable {View.generateViewId()}
    val monitor=Diagnostics.get(activity.applicationContext).performance
    DisposableEffect(monitor,screenName) {
        val release=monitor?.pushScreenOverride(screenName)
        onDispose {release?.invoke()}
    }
    DisposableEffect(activity,parentComposition,overlayId,screenName,immersive) {
        val host=checkNotNull(activity.findViewById<ViewGroup>(android.R.id.content))
        val siblings=(0 until host.childCount).map {host.getChildAt(it)}
        val accessibility=siblings.associateWith {it.importantForAccessibility}
        val previousFocus=activity.currentFocus
        var disposed=false
        fun enterImmersive() {
            if(disposed || activity.isFinishing || !immersive)return
            // MainActivity and the showcase fixture already use edge-to-edge. Keep
            // that application contract on exit; only visibility/cutout are leased.
            WindowCompat.setDecorFitsSystemWindows(window,false)
            if(Build.VERSION.SDK_INT>=28) {
                val attrs=window.attributes
                val mode=if(Build.VERSION.SDK_INT>=30)
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                if(attrs.layoutInDisplayCutoutMode!=mode) {attrs.layoutInDisplayCutoutMode=mode;window.attributes=attrs}
            }
            controller.systemBarsBehavior=WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        val overlay=ComposeView(activity).apply {
            id=overlayId
            consumeWindowInsets=false
            setParentCompositionContext(parentComposition)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            isClickable=true // Empty chart margins must never tap the report underneath.
            isFocusableInTouchMode=true
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
            translationZ=(siblings.maxOfOrNull {it.z} ?: 0f)+1f
            setContent {
                BackHandler {currentDismiss()}
                currentContent()
            }
        }
        val focusListener=ViewTreeObserver.OnWindowFocusChangeListener {focused ->if(focused)enterImmersive()}
        var lastGeometry=""
        val layoutListener=ViewTreeObserver.OnGlobalLayoutListener {
            val view=overlay
            val location=IntArray(2);view.getLocationInWindow(location)
            val insets=ViewCompat.getRootWindowInsets(view)
            val bars=insets?.getInsets(WindowInsetsCompat.Type.systemBars())
            val cutout=insets?.getInsets(WindowInsetsCompat.Type.displayCutout())
            val geometry="${location[0]},${location[1]},${view.width},${view.height},${host.width},${host.height},$bars,$cutout"
            if(geometry!=lastGeometry && view.width>0 && view.height>0) {
                lastGeometry=geometry
                Diagnostics.get(activity.applicationContext).event("ui",
                    if(screenName=="comparison_chart")"comparison_fullscreen_layout" else "${screenName}_layout",mapOf(
                    "host" to "activity_root","x" to location[0],"y" to location[1],
                    "width" to view.width,"height" to view.height,"contentWidth" to host.width,"contentHeight" to host.height,
                    "decorWidth" to window.decorView.width,"decorHeight" to window.decorView.height,
                    "statusBarsVisible" to insets?.isVisible(WindowInsetsCompat.Type.statusBars()),
                    "navigationBarsVisible" to insets?.isVisible(WindowInsetsCompat.Type.navigationBars()),
                    "systemBarInsets" to bars?.toString(),"cutoutInsets" to cutout?.toString()))
            }
        }
        accessibility.keys.forEach {it.importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS}
        enterImmersive()
        // Keep the Activity's original ComposeView in its first child slot. Both roots
        // pass insets through so Android 8–10 also deliver them to this later sibling.
        host.addView(overlay,FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,Gravity.FILL))
        overlay.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)
        overlay.viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
        overlay.requestFocus()
        ViewCompat.requestApplyInsets(overlay)
        onDispose {
            disposed=true
            overlay.viewTreeObserver.takeIf {it.isAlive}?.removeOnWindowFocusChangeListener(focusListener)
            overlay.viewTreeObserver.takeIf {it.isAlive}?.removeOnGlobalLayoutListener(layoutListener)
            host.removeView(overlay)
            overlay.disposeComposition()
            accessibility.forEach {(view,importance)->view.importantForAccessibility=importance}
            if(!activity.isChangingConfigurations) {
                // Non-immersive panels do not own the bars. In particular, a panel
                // opened from the ride dashboard must not restore its hidden bars.
                if(immersive) {
                    controller.systemBarsBehavior=originalBehavior
                    if(Build.VERSION.SDK_INT>=28)window.attributes=window.attributes.apply {layoutInDisplayCutoutMode=originalCutout}
                    if(statusWasVisible)controller.show(WindowInsetsCompat.Type.statusBars()) else controller.hide(WindowInsetsCompat.Type.statusBars())
                    if(navigationWasVisible)controller.show(WindowInsetsCompat.Type.navigationBars()) else controller.hide(WindowInsetsCompat.Type.navigationBars())
                }
                previousFocus?.takeIf {it.isAttachedToWindow}?.requestFocus()
            }
            ViewCompat.requestApplyInsets(host)
        }
    }
}
