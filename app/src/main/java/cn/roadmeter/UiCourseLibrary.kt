package cn.roadmeter

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val libraryWordBreak = Regex("[\\s\\p{Z}]+")

internal fun filterLibraryEntries(entries: List<CourseEntry>, query: String, category: String?,
    selectedId: String? = null): List<CourseEntry> {
    val words = query.trim().split(libraryWordBreak).filter { it.isNotEmpty() }
    val matches = entries.filter { row ->
        (category == null || row.category == category) &&
            words.all { row.name.contains(it, ignoreCase = true) || row.category.contains(it, ignoreCase = true) }
    }
    // Promote only a matching selection. Neither tab can borrow the other's active item.
    val chosen = if (selectedId == null) -1 else matches.indexOfFirst { it.id == selectedId }
    if (chosen <= 0) return matches
    return matches.toMutableList().apply { add(0, removeAt(chosen)) }
}

@Composable private fun LibraryCategory(label: String, selected: Boolean, choose: () -> Unit) {
    Box(Modifier.clip(RoadShape.control).selectable(selected, role=Role.RadioButton, onClick=choose)
        .heightIn(min=48.dp),contentAlignment=Alignment.Center) {
        Text(label,Modifier.widthIn(min=48.dp,max=184.dp).background(if(selected)rc.tint else rc.bg,RoadShape.control)
            .padding(horizontal=12.dp,vertical=6.dp),
            color=if(selected)rc.green else rc.muted, fontWeight=if(selected)FontWeight.Bold else FontWeight.Medium,
            fontSize=14.sp,lineHeight=20.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
    }
}

@Composable internal fun LibraryFilters(query: String, category: String?, categories: List<String>, segment: Boolean,
    onSearch: (String) -> Unit, onCategory: (String?) -> Unit,
    hint: String = if (segment) "搜索赛段或分类" else "搜索路书或分类") {
    val focus = LocalFocusManager.current
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(query, onSearch, modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoadShape.control,
            leadingIcon = { RoadSymbol(RoadIcon.Search,rc.muted,Modifier.size(19.dp)) },
            placeholder = { Text(hint, maxLines=1, overflow=TextOverflow.Ellipsis) },
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = rc.green, unfocusedBorderColor = rc.line,
                focusedContainerColor = rc.surface, unfocusedContainerColor = rc.surface, cursorColor = rc.green),
            trailingIcon = if (query.isEmpty()) null else ({ IconButton(onClick = { onSearch("") }) {
                RoadSymbol(RoadIcon.Close, rc.muted, Modifier.size(18.dp), "清除搜索")
            } }), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }))
        if (categories.any { it.isNotEmpty() }) key(segment) {
            val strip = rememberLazyListState()
            LaunchedEffect(category, categories) {
                val index = category?.let { categories.indexOf(it) } ?: -1
                if (index >= 0 && strip.layoutInfo.visibleItemsInfo.none { it.index == index }) strip.scrollToItem(index)
            }
            Row(Modifier.fillMaxWidth().selectableGroup(), verticalAlignment=Alignment.CenterVertically) {
                LibraryCategory("全部", category == null) { focus.clearFocus(); onCategory(null) }
                LazyRow(Modifier.weight(1f),state=strip,verticalAlignment=Alignment.CenterVertically) {
                    items(categories,key={it}) { group ->
                        LibraryCategory(group.ifBlank { "未分类" }, group == category) {
                            focus.clearFocus()
                            onCategory(group)
                        }
                    }
                }
            }
        }
    }
}

@Composable internal fun LibraryEntryRow(entry: CourseEntry, summary: String, segment: Boolean, canRemove: Boolean,
    selectedLabel: String?, stamp:@Composable ()->Unit,
    open: () -> Unit, edit: () -> Unit, remove: () -> Unit, reverse: (() -> Unit)? = null,
    scores: (() -> Unit)? = null) {
    val kind = if (segment) "赛段" else "路书"
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = "查看$kind", onClick = open)
                .heightIn(min = 76.dp).padding(vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                stamp()
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    if (selectedLabel != null) Row(verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                        RoadSymbol(RoadIcon.Check,rc.green,Modifier.size(15.dp))
                        Text(selectedLabel,color=rc.green,fontSize=13.sp,fontWeight=FontWeight.SemiBold)
                    }
                    Text(entry.name, fontWeight = FontWeight.SemiBold, color = rc.ink, fontSize = 16.sp,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(summary, color=rc.muted, fontSize=13.sp,lineHeight=19.sp,maxLines=3,overflow=TextOverflow.Ellipsis)
                }
            }
            if (scores != null) IconButton(onClick = scores) {
                RoadSymbol(RoadIcon.History, rc.green, Modifier.background(rc.tint, RoadShape.control)
                    .padding(7.dp).size(20.dp), "历次成绩，${entry.name}")
            }
            LibraryActions(kind, entry, edit, reverse, canRemove, remove)
        }
        HorizontalDivider(color=rc.line)
    }
}

@Composable internal fun LibraryActions(kind: String, entry: CourseEntry, edit: () -> Unit,
    reverse: (() -> Unit)?, canRemove: Boolean = false, remove: (() -> Unit)? = null) {
    LibraryItemMenu("更多${kind}操作，${entry.name}") { dismiss ->
        DropdownMenuItem(text = { Text("编辑名称和分类") }, leadingIcon={RoadSymbol(RoadIcon.Edit,rc.green,Modifier.size(20.dp))},
            onClick = { dismiss(); edit() })
        if (reverse != null) DropdownMenuItem(text = { Text("另存为反向路书") },
            leadingIcon={RoadSymbol(RoadIcon.Swap,rc.green,Modifier.size(20.dp))}, onClick = { dismiss(); reverse() })
        if (remove != null) DropdownMenuItem(enabled = canRemove,
            leadingIcon={RoadSymbol(RoadIcon.Trash,if(canRemove)rc.warning else rc.muted,Modifier.size(20.dp))},
            text = { Text("移除$kind", color = if (canRemove) rc.warning else rc.muted) },
            onClick = { dismiss(); remove() })
    }
}

@Composable internal fun EditLibraryEntry(entry: CourseEntry, segment: Boolean, categories: List<String>,
    reverseCopy: Boolean = false, dismiss: () -> Unit, save: suspend (String, String) -> Unit) {
    val scope = rememberCoroutineScope()
    var name by rememberSaveable(entry.id, reverseCopy) {
        mutableStateOf(if (reverseCopy) entry.name.take(251).trimEnd { it.isHighSurrogate() } + " · 返程" else entry.name)
    }
    var category by rememberSaveable(entry.id) { mutableStateOf(entry.category) }
    var choosing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val close = { if (!busy) dismiss() }
    AlertDialog(onDismissRequest = close, shape = RoadShape.sheet,
        title = { Text(when { reverseCopy -> "另存为反向路书"; segment -> "编辑赛段"; else -> "编辑路书" }) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (reverseCopy) Text("原路书保留。返程请留意单行道和禁行标志。", color = rc.muted, fontSize = 14.sp)
            OutlinedTextField(name, { name = it.take(256); error = null }, label = { Text("名称") }, enabled = !busy,
                modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoadShape.control)
            Box {
                OutlinedTextField(category, { category = it.take(40); error = null }, label = { Text("分类") },
                    placeholder = { Text("未分类") }, supportingText = { Text(if (categories.any { it.isNotBlank() }) "输入或选择已有分类" else "留空表示未分类") },
                    singleLine = true, enabled = !busy, shape = RoadShape.control, modifier = Modifier.fillMaxWidth(),
                    trailingIcon = { if (categories.any { it.isNotBlank() }) IconButton(enabled=!busy,onClick = { choosing = true }) {
                        RoadSymbol(RoadIcon.ChevronDown, rc.muted, Modifier.size(18.dp), "选择已有分类")
                    } })
                DropdownMenu(choosing, { choosing = false }, modifier = Modifier.heightIn(max = 260.dp)) {
                    (listOf("") + categories.filter { it.isNotBlank() }).forEach { group ->
                        DropdownMenuItem(text = { Text(group.ifEmpty { "未分类" }) }, onClick = { category = group; choosing = false; error=null })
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
