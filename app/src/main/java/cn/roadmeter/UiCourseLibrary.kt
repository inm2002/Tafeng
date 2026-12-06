package cn.roadmeter

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun filterLibraryEntries(entries: List<CourseEntry>, query: String, category: String?): List<CourseEntry> {
    val words = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return entries.filter { row ->
        (category == null || row.category == category) &&
            words.all { row.name.contains(it, ignoreCase = true) || row.category.contains(it, ignoreCase = true) }
    }
}

@Composable internal fun LibraryFilters(query: String, category: String?, categories: List<String>, segment: Boolean,
    onSearch: (String) -> Unit, onCategory: (String?) -> Unit) {
    val focus = LocalFocusManager.current
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(query, onSearch, modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoadShape.control,
            placeholder = { Text(if (segment) "搜索赛段" else "搜索路书") },
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = rc.green, unfocusedBorderColor = rc.line,
                focusedContainerColor = rc.surface, unfocusedContainerColor = rc.surface, cursorColor = rc.green),
            trailingIcon = if (query.isEmpty()) null else ({ IconButton(onClick = { onSearch("") }) {
                RoadSymbol(RoadIcon.Close, rc.muted, Modifier.size(18.dp), "清除搜索")
            } }), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }))
        if (categories.any { it.isNotEmpty() }) BoxWithConstraints(Modifier.fillMaxWidth()) {
            val compact = maxWidth < 260.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) {
                    TextButton(onClick = { focus.clearFocus(); menu = true }, shape = RoadShape.control,
                        modifier = Modifier.heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = 10.dp)) {
                        Text(category?.ifBlank { "未分类" } ?: "全部分类", maxLines = 2, overflow = TextOverflow.Ellipsis,
                            color = if (category == null) rc.ink else rc.green, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f, fill = false))
                        Spacer(Modifier.width(6.dp))
                        RoadSymbol(RoadIcon.ChevronDown, rc.green, Modifier.size(16.dp))
                    }
                    DropdownMenu(menu, { menu = false }, modifier = Modifier.heightIn(max = 320.dp)) {
                        (listOf<String?>(null) + categories).forEach { group ->
                            DropdownMenuItem(text = { Text(group?.ifBlank { "未分类" } ?: "全部分类") },
                                trailingIcon = { if (category == group) RoadSymbol(RoadIcon.Check, rc.green, Modifier.size(16.dp)) },
                                onClick = { onCategory(group); menu = false })
                        }
                    }
                }
                if (category != null) {
                    val clear = { focus.clearFocus(); onCategory(null) }
                    if (compact) IconButton(onClick = clear) {
                        RoadSymbol(RoadIcon.Close, rc.muted, Modifier.size(18.dp), "清除分类")
                    } else TextButton(onClick = clear, shape = RoadShape.control,
                        modifier = Modifier.heightIn(min = 48.dp)) { Text("清除分类", color = rc.muted) }
                }
            }
        }
    }
}

@Composable internal fun LibraryEntryRow(entry: CourseEntry, summary: String, segment: Boolean, canRemove: Boolean,
    stamp:@Composable ()->Unit,
    open: () -> Unit, edit: () -> Unit, remove: () -> Unit) {
    val kind = if (segment) "赛段" else "路书"
    Surface(shape = RoadShape.inset, color = rc.surface) {
        Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = "查看$kind", onClick = open)
                .heightIn(min = 72.dp).padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                stamp()
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(entry.name, fontWeight = FontWeight.SemiBold, color = rc.ink, fontSize = 16.sp,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Label(summary)
                }
            }
            LibraryItemMenu("更多${kind}操作") { dismiss ->
                DropdownMenuItem(text = { Text("编辑名称和分类") }, onClick = { dismiss(); edit() })
                DropdownMenuItem(enabled = canRemove, text = { Text("移除$kind", color = if (canRemove) rc.warning else rc.muted) },
                    onClick = { dismiss(); remove() })
            }
        }
    }
}

@Composable internal fun EditLibraryEntry(entry: CourseEntry, segment: Boolean, categories: List<String>,
    dismiss: () -> Unit, save: suspend (String, String) -> Unit) {
    val scope = rememberCoroutineScope()
    var name by rememberSaveable(entry.id) { mutableStateOf(entry.name) }
    var category by rememberSaveable(entry.id) { mutableStateOf(entry.category) }
    var choosing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val close = { if (!busy) dismiss() }
    AlertDialog(onDismissRequest = close, shape = RoadShape.sheet,
        title = { Text(if (segment) "编辑赛段" else "编辑路书") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(name, { name = it.take(256); error = null }, label = { Text("名称") }, enabled = !busy,
                modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoadShape.control)
            Box {
                OutlinedTextField(category, { category = it.take(40); error = null }, label = { Text("分类") },
                    placeholder = { Text("未分类") }, supportingText = { Text("输入分类名称，或从已有分类中选择") },
                    singleLine = true, enabled = !busy, shape = RoadShape.control, modifier = Modifier.fillMaxWidth(),
                    trailingIcon = { if (categories.any { it.isNotBlank() }) IconButton(onClick = { choosing = true }) {
                        RoadSymbol(RoadIcon.ChevronDown, rc.muted, Modifier.size(18.dp), "选择已有分类")
                    } })
                DropdownMenu(choosing, { choosing = false }, modifier = Modifier.heightIn(max = 260.dp)) {
                    (listOf("") + categories.filter { it.isNotBlank() }).forEach { group ->
                        DropdownMenuItem(text = { Text(group.ifEmpty { "未分类" }) }, onClick = { category = group; choosing = false })
                    }
                }
            }
            error?.let { Text(it, color = rc.warning) }
        } }, confirmButton = { TextButton(enabled = !busy && name.isNotBlank(), onClick = {
            busy = true
            scope.launch {
                try { save(name.trim(), category.trim()) }
                catch (cancel: CancellationException) { throw cancel }
                catch (failure: Exception) { error = failure.localizedMessage?.takeIf { it.any { c -> c in '一'..'龥' } } ?: "保存失败，请重试。" }
                finally { busy = false }
            }
        }) { Text(if (busy) "正在保存…" else "保存") } },
        dismissButton = { TextButton(enabled = !busy, onClick = close) { Text("取消") } })
}
