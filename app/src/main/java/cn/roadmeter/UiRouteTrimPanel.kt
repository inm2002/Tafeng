package cn.roadmeter

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlin.math.roundToLong

private fun trimDistance(m: Double) = if (m >= 1000) decimal(m / 1000, 3) + " km"
    else if (m > 0 && m < 1) "<1 m" else "${m.roundToLong()} m"

@Composable internal fun TrimMapLabel(
    end: Boolean, parts: List<BikeCourse>, line: Int, choose: (Int) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val multiple = parts.size > 1
    Box(Modifier.padding(12.dp)) {
        Surface(color = rc.bg, shape = RoadShape.control, shadowElevation = 3.dp) {
            Row(Modifier.then(if (multiple) Modifier.clickable { expanded = true } else Modifier)
                .heightIn(min = if (multiple) 48.dp else 38.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                if (multiple) Caption("${line + 1} / ${parts.size} 段", 13, rc.muted)
                RoadSymbol(if (end) RoadIcon.Flag else RoadIcon.Location,
                    if (end) rc.accent else rc.green, Modifier.size(17.dp))
                Caption(if (end) "点选终点" else "点选起点", 14, rc.ink, bold = true)
                if (multiple) RoadSymbol(RoadIcon.ChevronDown, rc.muted, Modifier.size(16.dp))
            }
        }
        if (multiple) DropdownMenu(expanded, { expanded = false }, modifier = Modifier.heightIn(max = 320.dp)) {
            parts.forEachIndexed { i, part ->
                DropdownMenuItem(text = { Text("第 ${i + 1} 段    " + trimDistance(part.distanceM)) },
                    trailingIcon = { if (line == i) RoadSymbol(RoadIcon.Check, rc.green) },
                    onClick = { expanded = false; choose(i) })
            }
        }
    }
}

@Composable internal fun TrimPanel(
    editor: TrimEditorState, modifier: Modifier, edit: () -> Unit, save: () -> Unit
) {
    Column(modifier.background(rc.bg).verticalScroll(rememberScrollState())
        .padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (finish in listOf(false, true)) {
                val value = if (finish) editor.range.endM else editor.range.startM
                TrimEndpoint(finish, value, editor.end == finish, Modifier.weight(1f),
                    locate = { editor.activate(finish) }, edit = { editor.activate(finish); edit() })
            }
        }
        key(editor.end) {
            TrimRuler(editor.current, if (editor.end) editor.length else editor.range.endM,
                step = 10.0, onChange = editor::drag, onFinished = editor::settle,
                description = if (editor.end) "终点里程" else "起点里程",
                minimum = if (editor.end) editor.range.startM else 0.0)
        }
        HorizontalDivider(color = rc.line)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Caption("已选距离", 12, rc.muted)
                Text(trimDistance(editor.range.distanceM), fontFamily = RaceFont, fontSize = 29.sp,
                    lineHeight = 32.sp, color = rc.ink, maxLines = 1)
            }
            Button(enabled = editor.range.distanceM > 0, onClick = save, shape = RoadShape.control,
                modifier = Modifier.heightIn(min = 50.dp).widthIn(min = 132.dp)) {
                Text("保存选段", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable private fun TrimEndpoint(
    end: Boolean, meters: Double, active: Boolean, modifier: Modifier, locate: () -> Unit, edit: () -> Unit
) {
    val label = if (end) "终点" else "起点"
    val tint = if (end) rc.accent else rc.green
    val pen = if (active) rc.green else rc.muted
    Row(modifier.clip(RoadShape.inset).background(if (active) rc.tint else rc.surface)
        .border(if (active) 1.5.dp else 1.dp, if (active) rc.green else rc.line, RoadShape.inset),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).selectable(active, role = Role.Tab, onClick = locate)
            .padding(start = 12.dp, top = 9.dp, bottom = 9.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (end) RoadSymbol(RoadIcon.Flag, tint, Modifier.size(14.dp))
                else Box(Modifier.size(12.dp).border(3.dp, tint, CircleShape))
                Caption(label, 13, rc.ink, bold = true)
            }
            Text(trimDistance(meters), color = rc.ink, fontSize = 23.sp, lineHeight = 27.sp,
                fontFamily = RaceFont, style = TextStyle(fontFeatureSettings = "tnum"),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = edit, modifier = Modifier.semantics { contentDescription = "输入${label}里程" }) {
            TrimEditIcon(pen)
        }
    }
}

@Composable internal fun TrimEditIcon(pen: androidx.compose.ui.graphics.Color) {
    Canvas(Modifier.size(19.dp)) {
        val w = size.width
        val path = androidx.compose.ui.graphics.Path().apply {
            moveTo(.14f*w, .86f*w); lineTo(.19f*w,.65f*w); lineTo(.71f*w,.13f*w)
            lineTo(.87f*w,.29f*w); lineTo(.35f*w,.81f*w); close()
        }
        drawPath(path, pen, style = Stroke(1.6.dp.toPx(), join = androidx.compose.ui.graphics.StrokeJoin.Round))
        drawLine(pen, Offset(.6f*w,.24f*w), Offset(.75f*w,.39f*w), 1.6.dp.toPx(), StrokeCap.Round)
    }
}

@Composable internal fun TrimInputDialog(editor: TrimEditorState, dismiss: () -> Unit) {
    val low = if (editor.end) editor.range.startM else 0.0
    val high = if (editor.end) editor.length else editor.range.endM
    var text by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val target = editor.range.input(editor.end, text, editor.length)
    val apply = {
        if (target != null) {
            editor.drag(if (editor.end) target.endM else target.startM)
            editor.settle()
            dismiss()
        }
    }
    AlertDialog(onDismissRequest = dismiss, shape = RoadShape.sheet,
        title = { Text(if (editor.end) "终点里程" else "起点里程") },
        text = {
            OutlinedTextField(text, { text = it.take(12) }, modifier = Modifier.fillMaxWidth().focusRequester(focus),
                singleLine = true, shape = RoadShape.control, label = { Text("距本段起点") }, suffix = { Text("米") },
                placeholder = { Text(decimal(editor.current, 1)) },
                supportingText = { Text("${decimal(low, 1)} – ${decimal(high, 1)} 米") },
                isError = text.isNotBlank() && target == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { apply() }))
            LaunchedEffect(Unit) { focus.requestFocus() }
        },
        confirmButton = { TextButton(enabled = target != null, onClick = apply) { Text("确定") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } })
}

@Composable internal fun TrimPassDialog(
    values: List<Double>, end: Boolean, select: (Double) -> Unit, dismiss: () -> Unit
) {
    AlertDialog(onDismissRequest = dismiss, shape = RoadShape.sheet, title = { Text("多次经过这里") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            values.forEach { m ->
                TextButton(onClick = { select(m) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(trimDistance(m), Modifier.weight(1f))
                    Text(if (end) "设为终点" else "设为起点")
                }
            }
        } }, confirmButton = { TextButton(onClick = dismiss) { Text("取消") } })
}

@Composable internal fun TrimSaveDialog(
    title: String, range: RouteTrim, forSegment: Boolean, saving: Boolean, error: String,
    dismiss: () -> Unit, save: (String, Boolean) -> Unit
) {
    var asSegment by rememberSaveable { mutableStateOf(forSegment && range.canSave) }
    var name by rememberSaveable { mutableStateOf(title.take(94) + " · 选段") }
    AlertDialog(onDismissRequest = dismiss, shape = RoadShape.sheet, title = { Text("保存选段") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Label(trimDistance(range.startM) + "  →  " + trimDistance(range.endM))
            Choices(listOf("路书", "赛段"), if (asSegment) 1 else 0, { if (!saving) asSegment = it == 1 })
            OutlinedTextField(name, { name = it.take(100) }, modifier = Modifier.fillMaxWidth(),
                label = { Text(if (asSegment) "赛段名称" else "路书名称") }, singleLine = true,
                enabled = !saving, shape = RoadShape.control)
            if (asSegment && !range.canSave) Label("赛段至少需要 60 米，可改存为路书。", color = rc.warning)
            if (error.isNotEmpty()) Label(error, color = rc.warning)
        } },
        confirmButton = {
            TextButton(enabled = !saving && name.isNotBlank() && (!asSegment || range.canSave),
                onClick = { save(name.trim(), asSegment) }) {
                Text(if (saving) "保存中…" else if (asSegment) "保存赛段" else "保存路书")
            }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = dismiss) { Text("取消") } })
}
