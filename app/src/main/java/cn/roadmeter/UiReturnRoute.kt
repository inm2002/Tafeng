package cn.roadmeter

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ReturnRouteDialog(guidance: RideCourse, live: Live, dismiss: () -> Unit, started: () -> Unit) {
    val id = live.rideId ?: return
    val previous = remember(guidance, id) { guidance.selected.value }
    if (previous?.returning != null) {
        AlertDialog(onDismissRequest = dismiss, shape = RoadShape.sheet, containerColor = rc.surface,
            title = { Text("结束原路返回？") }, text = { Text("本次骑行记录会保留。") },
            confirmButton = { TextButton(onClick = {
                if (guidance.selected.value === previous) guidance.clear()
                dismiss()
            }) { Text("结束导航") } },
            dismissButton = { TextButton(onClick = dismiss) { Text("取消") } })
        return
    }

    val scope = rememberCoroutineScope()
    var prepared by remember(id) { mutableStateOf<ChosenCourse?>(null) }
    var error by remember(id) { mutableStateOf<String?>(null) }
    var busy by remember(id) { mutableStateOf(false) }
    LaunchedEffect(guidance, id) {
        try {
            prepared = guidance.prepareReturn(id)
            if (prepared == null) error = "还没有足够的定位轨迹，骑行一段后再试。"
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            error = "暂时无法读取骑行轨迹，请稍后重试。"
        }
    }
    val route = prepared
    val close = { if (!busy) dismiss() }
    AlertDialog(onDismissRequest = close, shape = RoadShape.sheet, containerColor = rc.surface,
        title = { Text("原路返回") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    error != null -> Text(error.orEmpty())
                    route == null -> Text("正在读取已骑路线…")
                    else -> {
                        Text("沿已骑轨迹返回 · " + courseDistanceLabel(route.entry.distanceM), fontWeight = FontWeight.SemiBold)
                        if (previous != null) Text("将替换「${previous.entry.name}」的导航。")
                        if (route.course.segments.size > 1) Text("轨迹有断点，缺失路段无法引导。", color = rc.warning)
                        if (live.state == "paused") Text("骑行仍将暂停，点「继续」后开始引导。")
                        Text("返程请留意单行道和禁行标志。", color = rc.muted)
                    }
                }
            }
        },
        confirmButton = {
            if (error == null && route != null) TextButton(enabled = !busy && !live.operationPending, onClick = {
                busy = true
                scope.launch {
                    if (guidance.selectReturn(route, previous)) started()
                    else error = "当前骑行或导航已变化，请重新选择。"
                    busy = false
                }
            }) { Text(if (previous == null) "确认返回" else "替换导航") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = close) { Text(if (error != null) "关闭" else "取消") } })
}
