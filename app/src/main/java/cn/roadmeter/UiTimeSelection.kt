package cn.roadmeter

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToLong

/** Segment reviews already use their own clock. Do not rebase the first sample to zero. */
internal val TrainingReview.recordedSeconds: LongRange
    get() = samples.firstOrNull()?.let { it.elapsedSec..samples.last().elapsedSec } ?: LongRange.EMPTY

/** Inclusive seconds, e.g. the first measured effort is commonly 1..1200. */
internal fun ftpWindow(bounds: LongRange, start: Long): LongRange {
    val first = start.coerceIn(bounds.first, bounds.last - ftpTestSeconds + 1)
    return first..first + ftpTestSeconds - 1
}

internal fun LongRange.isFtpWindowIn(recorded: LongRange) =
    first in recorded && last in recorded && last - first == ftpTestSeconds - 1L

internal enum class TimeEdit {
    Free, Fixed, EndOnly;

    fun limits(bounds: LongRange, range: LongRange, end: Boolean): LongRange = when {
        this == Fixed && end -> (bounds.first + (range.last - range.first))..bounds.last
        this == Fixed -> bounds.first..(bounds.last - (range.last - range.first))
        end -> range.first..bounds.last
        else -> bounds.first..range.last
    }

    fun move(bounds: LongRange, range: LongRange, end: Boolean, second: Long): LongRange {
        val value = second.coerceIn(limits(bounds, range, end))
        val span = range.last - range.first
        return when {
            this == Fixed && end -> value - span..value
            this == Fixed -> value..value + span
            end -> range.first..value
            else -> value..range.last
        }
    }
}

/** Keep the working range local so a pointer move cannot recompute a report or FTP estimate. */
@Composable internal fun TimeSelection(
    bounds: LongRange, range: LongRange, mode: TimeEdit, enabled: Boolean = true,
    overview: TimeOverview? = null, commit: (LongRange) -> Unit
) {
    var editEnd by rememberSaveable(mode) { mutableStateOf(mode == TimeEdit.EndOnly) }
    var entering by rememberSaveable { mutableStateOf(false) }
    var preview by remember(bounds, range, mode) { mutableStateOf(range) }
    val limits = mode.limits(bounds, range, editEnd)
    val value = if (editEnd) preview.last else preview.first
    val movable = limits.first < limits.last
    val label = if (mode == TimeEdit.EndOnly) "标记时间" else if (editEnd) "终点" else "起点"
    // Pointer handlers outlive a selection. Capture the current range and preview state in
    // lambdas, since references to a local function can compare equal across recompositions.
    val adjust: (Long) -> Unit = { second -> preview = mode.move(bounds, range, editEnd, second) }
    val settle: () -> Unit = { if (preview != range) commit(preview) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (overview != null) TimeOverviewChart(overview, preview, editEnd, mode == TimeEdit.Fixed,
            limits, enabled && movable, adjust, settle, cancel = { preview = range })
        BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup()) {
            val single = mode == TimeEdit.EndOnly
            val width = maxWidth.value / LocalDensity.current.fontScale
            val stacked = !single && (width < 212f || maxWidth < 216.dp)
            val compact = !single && !stacked && width < 314f
            @Composable fun point(end: Boolean, modifier: Modifier) {
                val domain = mode.limits(bounds, range, end)
                TimePoint(end, if (single) label else if (end) "终点" else "起点",
                    if (end) preview.last else preview.first, editEnd == end, compact,
                    enabled && domain.first < domain.last, modifier,
                    activate = { editEnd = end }, edit = { editEnd = end; entering = true })
            }
            when {
                single -> point(true, Modifier.fillMaxWidth())
                stacked -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    point(false, Modifier.fillMaxWidth())
                    point(true, Modifier.fillMaxWidth())
                }
                else -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    point(false, Modifier.weight(1f))
                    point(true, Modifier.weight(1f))
                }
            }
        }
        if (movable) key(mode, editEnd) {
            TrimRuler(value = value.toDouble(), minimum = limits.first.toDouble(), limit = limits.last.toDouble(),
                step = 1.0, unitLabel = "s", enabled = enabled, description = if (mode == TimeEdit.Fixed) "20 分钟片段$label" else label,
                onChange = { adjust(it.roundToLong()) }, onFinished = settle)
        }
    }
    if (entering && enabled && movable) {
        EnterTime(if (mode == TimeEdit.EndOnly) label else label + "时间", value, limits, dismiss = { entering = false }) {
            entering = false
            commit(mode.move(bounds, range, editEnd, it))
        }
    }
}

@Composable private fun TimePoint(
    end: Boolean, label: String, second: Long, active: Boolean, compact: Boolean, enabled: Boolean,
    modifier: Modifier, activate: () -> Unit, edit: () -> Unit
) {
    val selectedColor = active && enabled
    @Composable fun heading() {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            if (end) RoadSymbol(RoadIcon.Flag, rc.accent, Modifier.size(14.dp))
            else Box(Modifier.size(12.dp).border(3.dp, rc.green, CircleShape))
            Caption(label, 13, rc.ink, bold = true)
        }
    }
    @Composable fun time() {
        Text(clockText(second), color = rc.ink, fontSize = 23.sp, lineHeight = 27.sp,
            fontFamily = RaceFont, style = TextStyle(fontFeatureSettings = "tnum"), maxLines = 1)
    }
    @Composable fun pencil() {
        if (enabled) IconButton(onClick = edit, modifier = Modifier.semantics { contentDescription = "输入$label" }) {
            TrimEditIcon(if (active) rc.green else rc.muted)
        }
    }
    val container = modifier.clip(RoadShape.inset)
        .background(if (selectedColor) rc.tint else rc.bg)
        .border(if (selectedColor) 1.5.dp else 1.dp, if (selectedColor) rc.green else rc.line, RoadShape.inset)
    val select = Modifier.selectable(active, enabled = enabled, role = Role.Tab, onClick = activate)
    if (compact) {
        Column(container.then(select).padding(start = 10.dp, bottom = 7.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                heading()
                pencil()
            }
            time()
        }
    } else {
        Row(container, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).then(select).padding(start = 12.dp, top = 9.dp, bottom = 9.dp)) {
                heading()
                time()
            }
            pencil()
        }
    }
}

internal fun parseRideTime(hours: String, minutes: String, seconds: String, limits: LongRange): Long? {
    val h = hours.toIntOrNull()?.takeIf { it >= 0 } ?: return null
    val m = minutes.toIntOrNull()?.takeIf { it in 0..59 } ?: return null
    val s = seconds.toIntOrNull()?.takeIf { it in 0..59 } ?: return null
    return (h * 3600L + m * 60L + s).takeIf { it in limits }
}

// A touch can collapse the select-all set on focus before the first IME edit arrives.
internal fun editTimePart(
    old: TextFieldValue, next: TextFieldValue, length: Int, firstEdit: Boolean
): TextFieldValue {
    if (next.text.any { it !in '0'..'9' }) return old
    if (next.text.length <= length) return next
    val added = next.text.length - old.text.length
    val cursor = next.selection.end
    if (!firstEdit || old.text.length != length || added !in 1..length || cursor < added) return old
    return TextFieldValue(next.text.substring(cursor - added, cursor), TextRange(added))
}

@Composable private fun EnterTime(
    label: String, initial: Long, limits: LongRange, dismiss: () -> Unit, submit: (Long) -> Unit
) {
    fun initialField(number: Long) = TextFieldValue(number.toString().padStart(2, '0'))
    var h by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(initialField(initial / 3600)) }
    var m by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(initialField(initial / 60 % 60)) }
    var s by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(initialField(initial % 60)) }
    val focus = remember { FocusRequester() }
    val hasHours = limits.last >= 3600
    val parsed = parseRideTime(h.text, m.text, s.text, limits)
    fun accept() { if (parsed != null) submit(parsed) }
    AlertDialog(onDismissRequest = dismiss, shape = RoadShape.sheet, title = { Text(label) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                @Composable fun part(name: String, field: TextFieldValue, first: Boolean, change: (TextFieldValue) -> Unit) {
                    val length = if (name == "时") maxOf(2, (limits.last / 3600).toString().length) else 2
                    var firstEdit by remember { mutableStateOf(false) }
                    OutlinedTextField(value = field,
                        onValueChange = { next ->
                            val result = editTimePart(field, next, length, firstEdit)
                            if (result.text != field.text) firstEdit = false
                            change(result)
                        },
                        modifier = Modifier.weight(1f).then(if (first) Modifier.focusRequester(focus) else Modifier).onFocusChanged {
                            firstEdit = it.isFocused
                            if (it.isFocused) change(field.copy(selection = TextRange(0, field.text.length)))
                        },
                        label = { Text(name) }, singleLine = true, shape = RoadShape.control,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number,
                            imeAction = if (name == "秒") ImeAction.Done else ImeAction.Next),
                        keyboardActions = KeyboardActions(onDone = { accept() }))
                }
                if (hasHours) part("时", h, true) { h = it }
                part("分", m, !hasHours) { m = it }
                part("秒", s, false) { s = it }
            }
            LaunchedEffect(Unit) { focus.requestFocus() }
            Label(clockText(limits.first) + " – " + clockText(limits.last),
                color = if (parsed == null) rc.warning else rc.muted)
        }
    }, confirmButton = { TextButton(enabled = parsed != null, onClick = { accept() }) { Text("确定") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } })
}
