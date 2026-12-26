package cn.roadmeter

import androidx.activity.compose.BackHandler
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlin.math.roundToLong
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable internal fun HistorySegmentEditor(name:String, samples:List<Sample>, pauses:List<ReplayPause>,
    segments:RideSegments, prepared:(()->BikeCourse)?=null, forSegment:Boolean=false, onClose:()->Unit) {
    val context=LocalContext.current.applicationContext
    var retry by remember {mutableIntStateOf(0)}
    var course by remember(name,samples,pauses){mutableStateOf<BikeCourse?>(null)}
    var failed by remember(name,samples,pauses){mutableStateOf(false)}
    LaunchedEffect(name,samples,pauses,retry) {
        failed=false
        try { course=withContext(Dispatchers.IO){prepared?.invoke() ?: derivedRecordedCourse(context,name,samples,pauses)} }
        catch(cancel:CancellationException){throw cancel}
        catch(_:Exception){failed=true}
    }
    val ready=course
    if(ready!=null) SegmentEditor(ready,segments,onClose, forSegment)
    else {
        BackHandler(onBack=onClose)
        SettingsFrame("截取路线",onClose) { Page {
            if(failed) {
                Label("未能读取这段轨迹。")
                TextButton(onClick={retry++}) {Text("重试")}
            } else Label("正在整理路线…")
        } }
    }
}
@Composable internal fun SegmentEditor(
    course: BikeCourse, segments: RideSegments, onClose: () -> Unit, forSegment: Boolean = true,
    onSaved: ((Boolean, CourseEntry) -> Unit)? = null
) {
    val parts by produceState<List<BikeCourse>?>(null, course) {
        value = withContext(Dispatchers.Default) {
            course.trimSections().filter { it.distanceM > 0 }
        }
    }
    val lines = parts.orEmpty()
    val initial = remember(parts) { if (forSegment) initialSegmentSection(lines) else 0 }
    var index by rememberSaveable(course) { mutableIntStateOf(-1) }
    val drafts = rememberSaveableStateHolder()
    val line = if (index in lines.indices) index else initial
    val group = lines.getOrNull(line)
    val selection = key(group) {
        produceState<SegmentSelection?>(null) {
            if (group != null) value = withContext(Dispatchers.Default) { SegmentSelection(group) }
        }.value
    }
    if (selection == null || group == null) {
        BackHandler(onBack = onClose)
        SettingsFrame("截取路线", onClose) {
            Page { Label(if (parts != null && lines.isEmpty()) "这段轨迹没有可截取的路线。" else "正在读取路线…") }
        }
        return
    }
    drafts.SaveableStateProvider(line) {
        TrimEditorContent(course.name, selection, group, lines, line, { index = it },
            segments, forSegment, onSaved, onClose)
    }
}

@Composable private fun TrimEditorContent(
    title: String, selection: SegmentSelection, group: BikeCourse, lines: List<BikeCourse>,
    line: Int, selectLine: (Int) -> Unit, segments: RideSegments, forSegment: Boolean,
    onSaved: ((Boolean, CourseEntry) -> Unit)?, onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val track = selection.slice
    val editor = rememberSaveable(saver = TrimEditorState.saver(track.length)) { TrimEditorState(track.length) }
    val region = editor.range
    val from = track.positionAt(region.startM)
    val to = track.positionAt(region.endM, end = true)
    var choices by remember { mutableStateOf(emptyList<Double>()) }
    var naming by rememberSaveable { mutableStateOf(false) }
    var typing by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val close = { if (!saving) onClose() }
    BackHandler(onBack = close)
    fun choose(m: Double) {
        choices = emptyList()
        if (editor.end && m <= region.startM || !editor.end && m >= region.endM) {
            Toast.makeText(context, if (editor.end) "请在起点之后选终点" else "请在终点之前选起点", Toast.LENGTH_SHORT).show()
        } else editor.pick(m)
    }
    SettingsFrame("截取路线", close, action = {
        TextButton(enabled = editor.canUndo && !saving, onClick = editor::undo) { Text("撤销") }
        TextButton(enabled = !saving, onClick = editor::reset) { Text("全选") }
    }) {
        val map: @Composable (Modifier) -> Unit = { modifier ->
            Box(modifier) {
                MapSurface("trim", group.segments, Modifier.fillMaxSize(),
                    trim = MapTrim(from, to, editor.fit, editor.focusM?.let { track.positionAt(it, editor.end) }, editor.request),
                    onTrimPick = { indices ->
                        if (!naming && !typing && !saving && choices.isEmpty()) {
                            val matches = indices.map(track::metersAt).distinctBy { it.roundToLong() }
                            if (matches.size == 1) choose(matches.first()) else choices = matches
                        }
                    })
                TrimMapLabel(editor.end, lines, line, selectLine)
            }
        }
        val panel: @Composable (Modifier) -> Unit = { modifier ->
            TrimPanel(editor, modifier, edit = { typing = true }, save = { naming = true; error = "" })
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            if (maxWidth >= 640.dp && maxWidth > maxHeight) {
                Row(Modifier.fillMaxSize()) {
                    map(Modifier.weight(1f).fillMaxHeight())
                    panel(Modifier.width(minOf(376.dp, this@BoxWithConstraints.maxWidth * .48f)).align(Alignment.CenterVertically))
                }
            } else Column(Modifier.fillMaxSize()) {
                map(Modifier.weight(1f).fillMaxWidth())
                panel(Modifier.fillMaxWidth().heightIn(max = this@BoxWithConstraints.maxHeight * .61f))
            }
        }
    }
    if (choices.isNotEmpty()) TrimPassDialog(choices, editor.end, { choose(it) }) { choices = emptyList() }
    if (typing) TrimInputDialog(editor) { typing = false }
    if (naming) TrimSaveDialog(title, region, forSegment, saving, error,
        dismiss = { if (!saving) naming = false }) { name, asSegment ->
        if (!saving) {
            saving = true
            error = ""
            scope.launch {
                try {
                    val clipped = withContext(Dispatchers.Default) {
                        if (asSegment) selection.selected(name, from, to)
                        else selection.selectedCourse(name, from, to)
                    }
                    val entry = if (asSegment) segments.save(clipped) else withContext(Dispatchers.IO) {
                        CourseLibrary(context).save(clipped)
                    }
                    Toast.makeText(context, if (asSegment) "赛段已保存" else "已存入我的路书", Toast.LENGTH_SHORT).show()
                    if (onSaved == null) onClose() else onSaved(asSegment, entry)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (failure: Exception) {
                    error = (failure as? IllegalArgumentException)?.message ?: "未能保存，请重试。"
                } finally {
                    saving = false
                }
            }
        }
    }
}

/** One undo entry per gesture, even when the ruler reports many drag updates. */
internal class TrimEditorState(
    val length: Double, restored: RouteTrim = RouteTrim.full(length), activeEnd: Boolean = false
) {
    private data class Change(val range: RouteTrim, val end: Boolean)
    private val history = mutableStateListOf<Change>()
    private var beforeDrag: Change? = null
    var range by mutableStateOf(restored)
        private set
    var end by mutableStateOf(activeEnd)
        private set
    var fit by mutableStateOf(true)
        private set
    var focusM by mutableStateOf<Double?>(null)
        private set
    var request by mutableIntStateOf(0)
        private set
    val current get() = if (end) range.endM else range.startM
    val canUndo get() = history.isNotEmpty()

    fun activate(finish: Boolean) {
        end = finish
        fit = false
        focusM = current
        request++
    }
    private fun rememberChange(old: Change) {
        if (range == old.range) return
        if (history.size >= 40) {
            history.removeAt(0)
        }
        history.add(old)
    }
    fun drag(m: Double) {
        if (beforeDrag == null) beforeDrag = Change(range, end)
        fit = false
        range = range.move(end, m, length)
    }
    fun settle() {
        val old = beforeDrag ?: return
        beforeDrag = null
        rememberChange(old)
        activate(end)
    }
    fun pick(m: Double) {
        val old = Change(range, end)
        range = range.move(end, m, length)
        rememberChange(old)
        fit = false
        focusM = null
        if (!end && old.range == RouteTrim.full(length)) end = true
    }
    fun reset() {
        val old = Change(range, end)
        range = RouteTrim.full(length)
        rememberChange(old)
        end = false
        focusM = null
        request++
        fit = true
    }
    fun undo() {
        val prior = history.removeLastOrNull() ?: return
        range = prior.range
        end = prior.end
        focusM = null
        fit = true
    }
    companion object {
        fun saver(length: Double) = listSaver<TrimEditorState, Any>(
            save = { listOf(it.range.startM, it.range.endM, it.end) },
            restore = { TrimEditorState(length, RouteTrim(it[0] as Double, it[1] as Double), it[2] as Boolean) })
    }
}
