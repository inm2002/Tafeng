package cn.roadmeter

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@Composable internal fun rememberSegmentScores(store: Store, revision: Long, retry: Int = 0) =
    produceState<Result<Map<String, SegmentScoreSummary>>?>(null, store, revision, retry) {
        if (value?.isFailure == true) value = null
        value = try { Result.success(withContext(Dispatchers.IO) { store.segmentScoreIndex() }) }
        catch (error: android.database.SQLException) { Result.failure(error) }
    }

@Composable private fun rememberScoreLibrary(library: CourseLibrary, retry: Int) =
    produceState<CourseListing?>(null, library, retry) {
        value = try { withContext(Dispatchers.IO) { library.listing() } }
        catch (_: SecurityException) { CourseListing(emptyList(), incomplete = true) }
    }

internal data class RouteScoreState(
    val ids: Set<String> = emptySet(), val loading: Boolean = false, val failed: Boolean = false
)

@Composable internal fun rememberCompletedRoutes(
    guidance: RideCourse, store: Store, entries: List<CourseEntry>, retry: Int = 0
): RouteScoreState {
    if (entries.isEmpty()) return RouteScoreState()
    val context = LocalContext.current.applicationContext
    val revision by OfflineMaps.get(context).catalogRevision.collectAsState()
    return key(guidance, entries, revision, retry) {
        produceState(RouteScoreState(loading = true)) {
            try {
                val result = withContext(Dispatchers.IO) {
                    guidance.routeCompletions.find(entries, revision, store::history,
                        load = { guidance.library.loadForNavigation(context, it.id) },
                        replay = { ride, matchers -> store.replayRouteScores(ride, matchers) { ensureActive() } },
                        onFound = { value = RouteScoreState(it, loading = true) })
                }
                value = RouteScoreState(result.ids, failed = result.failed)
            } catch (_: android.database.SQLException) {
                value = value.copy(loading = false, failed = true)
            }
        }.value
    }
}

@Composable internal fun ScoreBrowser(guidance: RideCourse, store: Store, back: () -> Unit) {
    val revision by guidance.segments.resultsRevision.collectAsState()
    var retry by remember { mutableIntStateOf(0) }
    val segments by rememberScoreLibrary(guidance.segments.library, retry)
    val routes by rememberScoreLibrary(guidance.library, retry)
    val completed = rememberCompletedRoutes(guidance, store, routes?.entries.orEmpty(), retry)
    val index by rememberSegmentScores(store, revision, retry)
    val scores = index?.getOrNull()
    val segmentStamps = remember { CourseStampCache() }
    val routeStamps = remember { CourseStampCache() }
    val list = rememberLazyListState()
    var query by rememberSaveable { mutableStateOf("") }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var segment by rememberSaveable { mutableStateOf(false) }
    val selected = (if (segment) segments else routes)?.entries?.firstOrNull { it.id == selectedId }
    if (selected != null) {
        CourseScorePage(selected, segment) { selectedId = null }
        return
    }
    val focus = LocalFocusManager.current
    val groups = remember(segments, routes, scores, completed.ids, query) {
        rankedScoreEntries(segments?.entries.orEmpty(), routes?.entries.orEmpty(), scores.orEmpty(), completed.ids, query)
            .groupBy { if (it.segment) "已骑赛段" else "已骑路书" }
    }
    SettingsFrame("骑行成绩", back) {
        if (segments == null || routes == null || index == null) {
            Page { Label("正在读取路线…") }
            return@SettingsFrame
        }
        val incomplete = segments?.incomplete == true || routes?.incomplete == true
        val empty = groups.isEmpty() && query.isEmpty()
        SettingsFilteredList(Modifier.padding(horizontal = 16.dp), state = list,
            contentPadding = PaddingValues(bottom = 16.dp), filters = {
                if (!empty) LibraryFilters(query, null, emptyList(), segment = false,
                    onSearch = { query = it.take(100); list.requestScrollToItem(0) },
                    onCategory = {}, hint = "搜索赛段或路书")
            }) {
            if (incomplete) item { LibraryReadRetry(!empty) { retry++ } }
            if (index?.isFailure == true || completed.failed) item {
                TextButton(onClick = { retry++ }) { Text("部分成绩读取失败，重试") }
            }
            val fullyRead = !incomplete && !completed.loading && !completed.failed && index?.isSuccess == true
            if (empty && fullyRead) item {
                Column(Modifier.padding(vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Section("暂无骑行成绩")
                    Label("完整骑过赛段或路书后，成绩会显示在这里。")
                }
            } else if (!empty && groups.isEmpty() && fullyRead) item {
                Label("没有找到匹配的赛段或路书", Modifier.padding(vertical = 16.dp))
            }
            groups.forEach { (title, rows) ->
                item(key = title) {
                    Box(Modifier.padding(top = 14.dp, bottom = 4.dp)) { Section(title) }
                }
                items(rows, key = { "${it.segment}/${it.entry.id}" }) { row ->
                    val library = if (row.segment) guidance.segments.library else guidance.library
                    val cache = if (row.segment) segmentStamps else routeStamps
                    ScoreRow(row, library, cache) {
                        focus.clearFocus()
                        segment = row.segment
                        selectedId = row.entry.id
                    }
                }
            }
            if (completed.loading) item {
                Label("正在核对路书成绩…", Modifier.padding(vertical = 16.dp))
            }
        }
    }
}

@Composable private fun ScoreRow(row: ScoreEntry, library: CourseLibrary, cache: CourseStampCache, open: () -> Unit) {
    val entry = row.entry
    val summary = row.summary
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "查看历次成绩", onClick = open)
        .heightIn(min = 76.dp).padding(vertical = 11.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        LibraryStamp(library, entry.id, row.segment, cache, Modifier.size(62.dp, 54.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(entry.name, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = rc.ink,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            val caption = listOfNotNull(
                courseDistanceLabel(entry.distanceM).takeUnless { entry.legacyGeometry },
                entry.category.ifBlank { null }, summary?.let { "完成 ${it.count} 趟" }
            ).joinToString(" · ")
            if (caption.isNotBlank()) Caption(caption, 13, rc.muted)
            if (summary != null) Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                RoadSymbol(RoadIcon.Trophy, rc.award, Modifier.size(16.dp))
                Text("个人最佳 " + scoreTime(summary.bestMs), color = rc.award, fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold)
            }
        }
        RoadSymbol(RoadIcon.ChevronRight, rc.muted, Modifier.size(17.dp))
    }
    HorizontalDivider(color = rc.line)
}
