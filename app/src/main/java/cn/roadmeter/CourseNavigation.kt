package cn.roadmeter

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import java.net.URLEncoder

internal enum class CourseDestination(val action: String, val label: String) {
    Start("导航到起点", "路书起点"),
    Finish("导航到终点", "路书终点"),
    Rejoin("返回路线", "路书接回点")
}

internal fun amapCyclingIntent(point: RoutePoint, label: String): Intent {
    val uri = Uri.Builder().scheme("amapuri").authority("route").path("/plan/")
        .appendQueryParameter("sourceApplication", "踏风")
        .appendQueryParameter("dlat", point.lat.toString())
        .appendQueryParameter("dlon", point.gpsLongitude().toString())
        .appendQueryParameter("dname", label)
        .appendQueryParameter("dev", "1").appendQueryParameter("t", "3").build()
    return Intent(Intent.ACTION_VIEW, uri).setPackage("com.autonavi.minimap")
}

// Only the selected waypoint leaves the app. The web API expects longitude first.
internal fun cyclingWebUrl(point: RoutePoint, target: CourseDestination): String =
    "https://uri.amap.com/navigation?to=${point.gpsLongitude()},${point.lat}," +
        URLEncoder.encode(target.label, "UTF-8") + "&mode=ride&coordinate=wgs84&callnative=0&src=tafeng"

internal enum class CyclingApp(val label: String) {
    Native("高德地图 · 骑行"), Web("高德地图网页版 · 骑行");

    fun open(launch: () -> Unit, onNativeOpened: () -> Unit): Boolean {
        try {
            launch()
        } catch (_: ActivityNotFoundException) {
            return false
        } catch (_: SecurityException) {
            return false
        }
        // A browser may only show a chooser or an offline page. Keep local voice cues.
        if (this == Native) onNativeOpened()
        return true
    }
}

@Composable internal fun CourseNavigationLink(
    course: BikeCourse, riding: Boolean, progress: CourseProgress?, startDistance:String?=null,
    onNativeOpened: () -> Unit
) {
    val rejoin = progress?.takeIf { riding && it.state == CourseState.OFF_ROUTE }?.rejoinPoint
    val (point, target) = when {
        rejoin != null -> rejoin to CourseDestination.Rejoin
        riding -> course.segments.last().last() to CourseDestination.Finish
        else -> course.segments.first().first() to CourseDestination.Start
    }
    val context = LocalContext.current
    val lifecycle = LocalView.current.findViewTreeLifecycleOwner()?.lifecycle
    fun resolveApp(): CyclingApp = try {
        val native = amapCyclingIntent(point, target.label).resolveActivity(context.packageManager)
        if (native != null) CyclingApp.Native else CyclingApp.Web
    } catch (_: SecurityException) {
        CyclingApp.Web
    }
    var app by remember(context) { mutableStateOf(resolveApp()) }
    DisposableEffect(context, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) app = resolveApp()
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    val open: () -> Unit = {
        val intent = when (app) {
            CyclingApp.Native -> amapCyclingIntent(point, target.label)
            CyclingApp.Web -> Intent(Intent.ACTION_VIEW, Uri.parse(cyclingWebUrl(point, target)))
        }
        if (!app.open({ context.startActivity(intent) }, onNativeOpened)) {
            val message = when (app) {
                CyclingApp.Native -> "高德地图无法打开，可再次点按使用网页版。"
                CyclingApp.Web -> "无法打开网页，请检查默认浏览器设置。"
            }
            app = CyclingApp.Web
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }
    if(startDistance!=null && target==CourseDestination.Start) {
        PreparationStartLink(startDistance,app,open)
    } else SettingLink(target.action, app.label, open, RoadIcon.Location)
}
