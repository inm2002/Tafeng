package cn.roadmeter

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class ShareRange(val radiusM: Int, val label: String) {
    Short(200, "200 m"), Default(500, "500 m"), Wide(1000, "1 km"), Full(0, "全程");

    fun preview(source: BikeCourse): BikeCourse? =
        privateSharedRoute(source, radiusM)?.takeIf { it.distanceM.isFinite() && it.distanceM > 0 }
}

private data class RouteToShare(
    val route: BikeCourse? = null,
    val paths: List<List<RoutePoint>> = emptyList(),
    val error: String? = null
)

/** Only the displayed snapshot may go to the system share sheet. A radius change invalidates it immediately. */
@Composable internal fun ShareRouteDialog(source: Lazy<BikeCourse>, close: () -> Unit) {
    var selected by rememberSaveable(source) { mutableStateOf(ShareRange.Default) }
    val range = selected
    // Invalidate asynchronous work when the range changes without recreating the dialog.
    val snapshot by key(source, range) {
        produceState<RouteToShare?>(null) {
            value = try {
                withContext(Dispatchers.IO) {
                    val route = range.preview(source.value)
                    when {
                        route != null -> RouteToShare(route, courseStampGeometry(route.segments))
                        range == ShareRange.Full -> RouteToShare(error = "没有足够的有效轨迹可以分享。")
                        else -> RouteToShare(error = "隐藏后没有可分享的路线。可缩小隐藏范围，或选择全程。")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                RouteToShare(error = "暂时无法准备路线，请稍后重试。")
            }
        }
    }
    val preview = snapshot
    val route = preview?.route
    val share = key(source, range) { rememberCourseShare(route, onLaunched = close) }
    AlertDialog(onDismissRequest = close, shape = RoadShape.card,
        title = { Text("分享 GPX 路书") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Section("隐藏起点和终点附近的轨迹")
                val options = ShareRange.entries
                BoxWithConstraints {
                    val perRow = if (maxWidth.value / LocalDensity.current.fontScale < 236f) 2 else 4
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        options.chunked(perRow).forEach { row ->
                            Choices(row.map { it.label }, row.indexOf(range), { selected = row[it] })
                        }
                    }
                }
                if (route != null) {
                    RouteStamp(preview.paths, RoadIcon.Route, Modifier.fillMaxWidth().height(132.dp))
                    Text("分享里程  " + courseDistanceLabel(route.distanceM),
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = rc.green)
                } else if (preview == null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Label("正在准备路线…")
                } else Label(preview.error.orEmpty(), color = rc.warning)
                if (range == ShareRange.Full) Label("全程包含原名称、起终点和路书提示点。", color = rc.warning)
                else Label("隐藏两端各 ${range.radiusM} 米范围内的轨迹，移除原名称和提示点。沿途地点仍可能被认出。")
            }
        },
        confirmButton = { Button(onClick = share, enabled = route != null, shape = RoadShape.control) {
            Text(if (range == ShareRange.Full) "分享全程" else "分享所示路线")
        } },
        dismissButton = { TextButton(onClick = close) { Text("取消") } })
}
