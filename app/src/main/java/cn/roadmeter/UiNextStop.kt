package cn.roadmeter

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToLong

@Composable internal fun NextStopRow(stop: NextStop, position: SupplyPosition?, cancel: () -> Unit) {
    Surface(shape = RoadShape.card, color = rc.tint) {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            RoadSymbol(RoadIcon.Flag, rc.green, Modifier.size(21.dp))
            Column(Modifier.weight(1f)) {
                val prefix = if (stop.announced) "已提醒" else "下一站"
                Text("$prefix · ${stop.name}", fontWeight = FontWeight.SemiBold, color = rc.ink,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                val distance = if (position == null || position.stale) "距起点 " + courseDistanceLabel(stop.atM)
                    else "前方 " + courseDistanceLabel((stop.atM - position.meters).coerceAtLeast(0.0))
                Label(listOfNotNull(distance, stop.offsetLabel).joinToString(" · "), color = rc.green)
            }
            TextButton(onClick = cancel) { Text("取消", color = rc.green) }
        }
    }
}

/** A map tap picks a particular visit. Typed mileage uses exactly the same fractional point index. */
@Composable internal fun NextStopEditor(course: BikeCourse, routeKey: String, currentM: Double,
                                      replacing: Boolean, save: (NextStop) -> Unit) {
    val mileage by produceState<StopMileage?>(null, course) {
        value = withContext(Dispatchers.Default) { StopMileage(course) }
    }
    val track = mileage ?: run {
        Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = rc.green)
        }
        return
    }
    var picked by rememberSaveable { mutableStateOf<Double?>(null) }
    var typed by rememberSaveable { mutableStateOf("") }
    var label by rememberSaveable { mutableStateOf("") }
    var request by remember { mutableIntStateOf(0) }
    var visits by remember { mutableStateOf(emptyList<Double>()) }
    val focus = LocalFocusManager.current
    val at = picked?.let(track.slice::metersAt)
    val valid = at != null && at - currentM >= NEXT_STOP_MIN_AHEAD_M
    val message = when {
        at == null && typed.isNotBlank() && typed != "0" && typed.last() !in ".,，" ->
            "请输入至多三位小数，最远 ${decimal(course.distanceM / 1000, 3)} 公里"
        at != null && !valid -> "请选择前方至少 ${NEXT_STOP_MIN_AHEAD_M.toInt()} 米的位置"
        else -> null
    }
    fun choose(index: Double) {
        focus.clearFocus()
        typed = decimal(track.slice.metersAt(index) / 1000, 3)
        picked = index
        visits = emptyList()
    }
    fun locate() {
        focus.clearFocus()
        if (picked != null) request++
    }
    val map: @Composable (Modifier) -> Unit = { modifier ->
        MapSurface("trim", course.segments, modifier.clip(RoundedCornerShape(16.dp)),
            trim = MapTrim(0.0, track.lastIndex, false, picked, request, stopPicker = true),
            onTrimPick = { indices ->
                val points = indices.distinctBy { track.segmentAt(it) to track.slice.metersAt(it).roundToLong() }
                if (points.size == 1) choose(points.first()) else visits = points
            })
    }
    val fields: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(typed, {
                typed = it.take(12)
                picked = track.indexFor(typed)
            }, label = { Text("距起点（公里）") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                shape = RoadShape.control, isError = message != null,
                supportingText = {
                    Label(message ?: if (at != null && currentM > 0) "前方 " + courseDistanceLabel(at - currentM)
                        else "点选路线或输入里程 · 全程 ${courseDistanceLabel(course.distanceM)}",
                        color = if (message != null) rc.warning else rc.muted)
                }, trailingIcon = {
                    IconButton(onClick = ::locate, enabled = picked != null) {
                        RoadSymbol(RoadIcon.Location, if (picked != null) rc.green else rc.muted,
                            Modifier.size(21.dp), "在地图上查看")
                    }
                }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { locate() }))
            OutlinedTextField(label, { label = it.take(24) }, label = { Text("名称（选填）") },
                placeholder = { Text("集合点、休息处…") }, singleLine = true,
                shape = RoadShape.control, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }))
            Button(onClick = {
                val index = picked
                if (valid && index != null && at != null) {
                    val name = label.trim().ifBlank { "途经点" }
                    focus.clearFocus()
                    save(NextStop(routeKey, course.distanceM, at.coerceAtMost(course.distanceM),
                        track.segmentAt(index), name))
                }
            }, enabled = valid, shape = RoadShape.control, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) {
                Text(if (replacing) "替换下一站" else "设为下一站")
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        if (maxWidth >= 560.dp && maxWidth > maxHeight) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                map(Modifier.weight(1f).heightIn(max = 290.dp).fillMaxHeight())
                fields(Modifier.width(minOf(this@BoxWithConstraints.maxWidth * .5f, 310.dp)))
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (this@BoxWithConstraints.maxHeight >= 330.dp)
                    map(Modifier.fillMaxWidth().height(minOf(300.dp, this@BoxWithConstraints.maxHeight * .42f)))
                fields(Modifier.fillMaxWidth().weight(1f, fill = false))
            }
        }
    }
    if (visits.isNotEmpty()) {
        AlertDialog(onDismissRequest = { visits = emptyList() }, shape = RoadShape.sheet,
            title = { Text("选择经过的里程") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    visits.forEach { index ->
                        val meters = track.slice.metersAt(index)
                        TextButton(onClick = { choose(index) }, enabled = meters - currentM >= NEXT_STOP_MIN_AHEAD_M,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            val part = if (course.segments.size > 1) "第 ${track.segmentAt(index) + 1} 段 · " else ""
                            Text("${part}距起点 ${decimal(meters / 1000, 3)} 公里", Modifier.weight(1f))
                            RoadSymbol(RoadIcon.ChevronRight)
                        }
                    }
                }
            }, confirmButton = { TextButton(onClick = { visits = emptyList() }) { Text("取消") } })
    }
}
