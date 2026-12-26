package cn.roadmeter

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

internal enum class HistoryPhaseKind(val title: String) {
    OUTSIDE("赛段外骑行"), WARMUP("热身"), SEGMENT("匹配赛段"), TARGET("目标赛段")
}

internal data class HistoryPhase(val kind: HistoryPhaseKind, val start: Long, val end: Long, val distanceM: Double? = null)

/** Partition wall time once. A completed target takes priority where several matches overlap. */
internal fun ridePhaseTimeline(ride: Ride, matches: List<SegmentResult>, target: String?, warmup: Long?): List<HistoryPhase> {
    val start = ride.startMs
    val end = ride.endMs ?: (start + ride.elapsedSec * 1000)
    if (end <= start || (matches.none {it.eligible} && warmup == null)) return emptyList()
    val changes = sortedMapOf<Long, IntArray>()
    fun boundary(time: Long) = changes.getOrPut(time.coerceIn(start, end)) { IntArray(HistoryPhaseKind.entries.size) }
    fun interval(kind: HistoryPhaseKind, from: Long, to: Long) {
        if (to <= from) return
        boundary(from)[kind.ordinal]++
        boundary(to)[kind.ordinal]--
    }
    boundary(start); boundary(end)
    warmup?.let { interval(HistoryPhaseKind.WARMUP, start, it) }
    for (match in matches) {
        if(!match.eligible)continue
        interval(if (target == match.id) HistoryPhaseKind.TARGET else HistoryPhaseKind.SEGMENT, match.start, match.end)
    }
    val active = IntArray(HistoryPhaseKind.entries.size)
    val result = mutableListOf<HistoryPhase>()
    var cursor = start
    for ((time, delta) in changes) {
        if (time > cursor) {
            val kind = HistoryPhaseKind.entries.lastOrNull { active[it.ordinal] > 0 } ?: HistoryPhaseKind.OUTSIDE
            val last = result.lastOrNull()
            if (last?.kind == kind) result[result.lastIndex] = last.copy(end = time)
            else result += HistoryPhase(kind, cursor, time)
        }
        for (i in active.indices) active[i] += delta[i]
        cursor = time
    }
    return result
}

/** Continuous odometer observations can be split at an interpolated gate without crediting a pause or missing fix. */
internal class HistoryDistanceTrace(private val samples: List<Sample>, pauses: List<ReplayPause>) {
    private val meters = DoubleArray(samples.size)
    private val coverage = DoubleArray(samples.size)

    init {
        var pauseIndex = 0
        for (i in 1 until samples.size) {
            val a = samples[i - 1]
            val b = samples[i]
            val dt = b.timeMs - a.timeMs
            val delta = b.distanceM - a.distanceM
            meters[i] = meters[i - 1]
            coverage[i] = coverage[i - 1]
            while (pauseIndex < pauses.size && (pauses[pauseIndex].resumeMs ?: Long.MAX_VALUE) <= a.timeMs) pauseIndex++
            val paused = pauses.getOrNull(pauseIndex)?.startMs?.let { it < b.timeMs } == true
            if (!paused && a.segment == b.segment && dt in 1..5000 && delta.isFinite() && delta >= 0 &&
                (delta > 0 || a.speedKmh != null || b.speedKmh != null || (a.lat != null && b.lat != null))) {
                meters[i] += delta
                coverage[i] += dt.toDouble()
            }
        }
    }

    private fun at(time: Long, values: DoubleArray): Double {
        if (samples.isEmpty() || time <= samples.first().timeMs) return 0.0
        if (time >= samples.last().timeMs) return values.last()
        val hit = samples.binarySearchBy(time) { it.timeMs }
        if (hit >= 0) return values[hit]
        val right = -hit - 1
        val left = right - 1
        val fraction = (time - samples[left].timeMs).toDouble() / (samples[right].timeMs - samples[left].timeMs)
        return values[left] + (values[right] - values[left]) * fraction
    }

    fun metersAt(time: Long) = at(time, meters)
    fun metersAtIndex(index: Int) = meters[index]
    fun between(start: Long, end: Long): Double? =
        if (end > start && at(end, coverage) > at(start, coverage)) metersAt(end) - metersAt(start) else null
}

internal data class HistorySegments(val attempts: List<SegmentResult>, val phases: List<HistoryPhase>,
    val distances: HistoryDistanceTrace)

@Composable internal fun rememberHistorySegments(data: TrainingReview, edits: Int): HistorySegments? {
    val ride = data.ride
    val engine = Engine.get(LocalContext.current)
    val revision by engine.course.segments.resultsRevision.collectAsState()
    return key(ride.id) {
        produceState<HistorySegments?>(null, revision, edits) {
            value = withContext(Dispatchers.IO) {
                val store = engine.store
                val matches = store.segmentResults(ride.id)
                val target = store.challenge(ride.id)
                val warmup = store.manualWarmupEnd(ride.id) ?: matches.filter { it.eligible && it.id == target }.minOfOrNull { it.start }
                val distances = HistoryDistanceTrace(data.samples, data.pauses)
                val phases = ridePhaseTimeline(ride, matches, target, warmup).map {
                    it.copy(distanceM = distances.between(it.start, it.end))
                }
                HistorySegments(matches, phases, distances)
            }
        }.value
    }
}

@Composable internal fun RidePhases(ride: Ride, phases: List<HistoryPhase>, open: (HistoryPhase) -> Unit) {
    if (phases.isEmpty()) return
    var expanded by rememberSaveable(ride.id) { mutableStateOf(false) }
    val colors = mapOf(HistoryPhaseKind.OUTSIDE to rc.line, HistoryPhaseKind.WARMUP to rc.warning,
        HistoryPhaseKind.SEGMENT to rc.green, HistoryPhaseKind.TARGET to rc.ink)
    val groups = remember(phases) { phases.groupBy { it.kind } }
    Spacer(Modifier.height(12.dp))
    Panel {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("骑行阶段", Modifier.weight(1f), fontWeight = FontWeight.SemiBold, color = rc.ink, fontSize = 16.sp)
            TextButton(onClick = { expanded = !expanded }, shape = RoadShape.control) {
                Text(if (expanded) "收起时段" else "查看时段")
                Spacer(Modifier.width(3.dp))
                RoadSymbol(if (expanded) RoadIcon.ChevronUp else RoadIcon.ChevronDown, rc.green, Modifier.size(16.dp))
            }
        }
        val span = (phases.last().end - phases.first().start).toFloat()
        Row(Modifier.fillMaxWidth().height(7.dp).clip(RoadShape.small)) {
            phases.forEach { phase ->
                Spacer(Modifier.fillMaxHeight().weight((phase.end - phase.start) / span)
                    .background(colors.getValue(phase.kind)))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Caption("阶段", 12, rc.muted, Modifier.weight(1.25f))
            Caption("记录距离", 12, rc.muted, Modifier.weight(1f))
            Caption("用时", 12, rc.muted, Modifier.weight(.8f))
        }
        groups.forEach { (kind, parts) ->
            val distance = parts.mapNotNull { it.distanceM }.takeIf { it.isNotEmpty() }?.sum()
            val duration = parts.sumOf { it.end - it.start }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.weight(1.25f), verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(8.dp).clip(RoadShape.small).background(colors.getValue(kind)))
                    Text(kind.title, fontSize = 13.sp, color = rc.ink)
                }
                Text(distance?.let(::courseDistanceLabel) ?: "—", Modifier.weight(1f), fontSize=14.sp, color=rc.ink)
                ReportNumber(clockText(duration / 1000), 15, rc.ink, Modifier.weight(.8f))
            }
        }
        if (expanded) {
            HorizontalDivider(color = rc.line)
            phases.forEach { phase ->
                Row(Modifier.fillMaxWidth().clip(RoadShape.small).clickable(role = Role.Button) { open(phase) }
                    .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(phase.kind.title, Modifier.weight(1f), fontSize = 13.sp, color = rc.ink)
                    Caption(dateText(phase.start, "HH:mm:ss") + " – " + dateText(phase.end, "HH:mm:ss"), 12, rc.muted)
                    RoadSymbol(RoadIcon.ChevronRight, rc.muted, Modifier.size(18.dp))
                }
            }
        }
    }
}

/** A matched attempt owns its timestamps, including the finish sample. Charts start at the attempt origin. */
internal fun segmentReview(parent: TrainingReview, result: SegmentResult,
    distances: HistoryDistanceTrace = HistoryDistanceTrace(parent.samples, parent.pauses)): TrainingReview {
    val window = passWindow(parent.ride, parent.samples, parent.pauses, result, distances)
    return trainingReview(window.ride, window.samples, emptyList(), parent.ftp, parent.physicsProfile).copy(pauses = window.pauses)
}


internal data class HistoryAttempt(val result: SegmentResult, val pass: Int?, val distanceKm: Double?, val route:Boolean=false) {
    val title get() = if (pass == null) result.name else "${result.name} · 第 ${pass} 趟"
    val key get() = "${result.start}/${result.id}"
}

/** Per activity, only completed passes of the same directed segment share a sequence. */
internal fun completedPassNumbers(results: List<SegmentResult>): Map<SegmentResult,Int> = buildMap {
    for (sameSegment in results.filter { it.eligible }.groupBy { it.id }.values) {
        if (sameSegment.size > 1) sameSegment.sortedBy { it.start }.forEachIndexed { index, result ->
            put(result,index+1)
        }
    }
}

internal fun historyAttempts(history: HistorySegments): List<HistoryAttempt> {
    val numbers = completedPassNumbers(history.attempts)
    return history.attempts.sortedWith(compareBy({ it.start }, { it.end }, { it.id })).map { result ->
        HistoryAttempt(result, numbers[result],
            history.distances.between(result.start, result.end)?.div(1000.0))
    }
}

internal data class HistoryAttemptSelection(val entries: List<HistoryAttempt>, val selected: HistoryAttempt) {
    val countLabel: String
        get() {
            val count = entries.distinctBy { it.result.id }.size
            val completed = entries.count { it.result.eligible }
            if(completed < entries.size) return "$count 个赛段 · 完成 $completed 趟 · 未完成 ${entries.size-completed} 趟"
            return if (count == entries.size) "$count 个赛段" else "$count 个赛段 · ${entries.size} 趟"
        }
}

internal enum class SegmentAvailability { Checking, Available, TooShort, ReadFailed }

/** Ordinary tracks qualify in the first few points. Resolve pause joins only for ambiguous short runs. */
internal fun canExtractHistorySegment(route: List<List<RoutePoint>>, pauses: List<ReplayPause>,
                                      prepared: () -> BikeCourse): Boolean {
    if (reachesSegmentMinimum(route)) return true
    return route.size > 1 && pauses.any { it.recordedStop && it.resumeMs != null } &&
        prepared().segmentSections().any { reachesSegmentMinimum(it.segments, joined=true) }
}

@Composable internal fun SegmentHistory(data: TrainingReview, history: HistorySegments?, header: @Composable () -> Unit,
                                        availability: SegmentAvailability, startSegment: () -> Unit) {
    val entries = remember(history) { history?.let(::historyAttempts).orEmpty() }
    var choice by rememberSaveable(data.ride.id) { mutableStateOf<String?>(null) }
    var scoresFor by rememberSaveable(data.ride.id) { mutableStateOf<String?>(null) }
    val selected = entries.firstOrNull { it.key == choice } ?: entries.firstOrNull { it.result.eligible } ?: entries.firstOrNull()
    val states = rememberSaveableStateHolder()
    val report = key(data, history?.distances, selected) {
        produceState<TrainingReview?>(null) {
            if (selected != null && history != null) {
                value = withContext(Dispatchers.Default) { segmentReview(data, selected.result, history.distances) }
            }
        }.value
    }
    if (report != null && selected != null) {
        val attempts = remember(entries, selected) { HistoryAttemptSelection(entries, selected) }
        val canShowScores = !data.ride.isSimulated && !selected.route
        if (canShowScores && scoresFor == selected.key) {
            CourseScorePage(CourseEntry(selected.result.id, selected.result.name, 0.0), segment = true) { scoresFor = null }
        } else states.SaveableStateProvider(selected.key) {
            HistoryReport(report, header, attempts, selectAttempt = { choice = it.key },
                onScores = if (canShowScores) ({ scoresFor = selected.key }) else null)
        }
    } else Column(Modifier.fillMaxSize()) {
        header()
        Page {
            if (history == null || selected != null) Label("正在读取赛段数据…")
            else Panel {
                RoadSymbol(RoadIcon.Flag, rc.green, Modifier.size(24.dp))
                Section("没有匹配的赛段")
                when (availability) {
                    SegmentAvailability.Checking -> Label("正在检查轨迹…")
                    SegmentAvailability.Available -> Action("截取赛段", startSegment, Modifier.fillMaxWidth())
                    SegmentAvailability.TooShort -> Label("截取赛段需要至少 60 米的连续轨迹。")
                    SegmentAvailability.ReadFailed -> Label("暂时无法读取轨迹，请重新打开这次骑行。")
                }
            }
        }
    }
}

internal fun LazyListScope.historyAttemptRows(attempts: HistoryAttemptSelection, select: (HistoryAttempt) -> Unit) {
    if (attempts.entries.size < 2) return
    item(key = "attemptsHeader", contentType = "header") {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("赛段记录", Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 17.sp, color = rc.ink)
            Caption(attempts.countLabel, 12, rc.muted)
        }
    }
    items(attempts.entries, key = { "attempt/${it.key}" }, contentType = { "attempt" }) { entry ->
        val selected = entry.key == attempts.selected.key
        Surface(shape = RoadShape.card, color = if (selected) rc.tint else rc.surface) {
            Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = { select(entry) })
                .padding(horizontal = 16.dp, vertical = 10.dp).heightIn(min = 40.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(entry.title, color = rc.ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Caption(attemptTime(entry.result), 12, rc.muted)
                    entry.result.interruption?.let {Caption("未完成 · "+it,12,rc.warning)}
                }
                Caption(scoreTime(entry.result.end - entry.result.start), 14, rc.ink)
                if (selected) RoadSymbol(RoadIcon.Check, rc.green, Modifier.size(18.dp))
                else Spacer(Modifier.width(18.dp))
            }
        }
    }
}

internal fun attemptTime(result: SegmentResult): String =
    dateText(result.start, "HH:mm:ss") + " – " + dateText(result.end, "HH:mm:ss")
