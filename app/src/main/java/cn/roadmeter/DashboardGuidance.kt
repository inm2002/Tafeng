package cn.roadmeter

import android.content.SharedPreferences
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** The instruments and map must agree about which instruction is visible and when it expires. */
internal class DashboardGuidance(
    val course: BikeCourse?,
    val terrain: TerrainProfile?,
    val courseKey: String?,
    val progress: CourseProgress?,
    val climbProgress: CourseProgress,
    val guidePoint: RoutePoint?,
    val turn: TurnHint?,
    val deviation: DeviationPhase?,
    val segment: SegmentNotice?,
    val segmentStatus: String,
    val urgent: Boolean,
    val dismiss: () -> Unit
) {
    val hasNotice get() = deviation != null || turn != null || segment != null
}

@Composable
internal fun rememberDashboardGuidance(
    course: RideCourse,
    live: Live,
    preferences: SharedPreferences
): DashboardGuidance {
    val display = rememberNavigationDisplay(preferences)
    val selectedCourse by course.selected.collectAsState()
    val terrain by course.terrain.collectAsState()
    val progress by course.progress.collectAsState()
    val segmentStatus by course.segments.status.collectAsState()
    val prompt by course.turnPrompt.collectAsState()
    val guiding = selectedCourse != null && live.state == "recording"
    val tracking = guiding && progress.state == CourseState.ON_ROUTE &&
        !progress.matchPending && live.navigationFixReady
    val canShowCues = guiding && progress.hasTurnGuidance && live.navigationFixReady
    val cueDistance = progress.nextCueM
    val upcoming = canShowCues && cueDistance != null && cueDistance <= navigationApproachMeters(live)
    val activePrompt = prompt?.takeIf {
        canShowCues && it.cueId == progress.nextCueId && display.turns.shows(it.stage)
    }
    val now = SystemClock.elapsedRealtime()
    var showTurn by remember(activePrompt) { mutableStateOf(activePrompt != null && now < activePrompt.untilMs) }
    LaunchedEffect(activePrompt) {
        if (activePrompt != null) delay(activePrompt.untilMs - SystemClock.elapsedRealtime())
        showTurn = false
    }
    val hint = if (showTurn && activePrompt != null && cueDistance != null) {
        val meters = if (cueDistance > 30) (cueDistance / 10).roundToInt() * 10 else cueDistance.roundToInt().coerceAtLeast(0)
        TurnHint(activePrompt, meters)
    } else null

    val offRoute = guiding && progress.state == CourseState.OFF_ROUTE
    val returnDeadline = progress.rejoinedUntilMs
    var returnExpired by remember(returnDeadline) { mutableStateOf(now >= returnDeadline) }
    LaunchedEffect(returnDeadline) {
        delay(returnDeadline - SystemClock.elapsedRealtime())
        returnExpired = true
    }
    val courseId = selectedCourse?.entry?.id
    var briefExpired by remember(courseId, offRoute, display.deviation) { mutableStateOf(false) }
    LaunchedEffect(courseId, offRoute, display.deviation) {
        if (offRoute && display.deviation == DeviationPopup.BRIEF) {
            delay(8_000)
            briefExpired = true
        }
    }
    val deviation = progress.deviationNotice(guiding, hint != null, now)
        .takeUnless { display.deviation == DeviationPopup.OFF || (offRoute && briefExpired) ||
            (it == DeviationPhase.REJOINED && returnExpired) }
    val urgent = (offRoute && deviation == null && hint == null) || (upcoming &&
        (progress.maneuver == null || display.turns == TurnPopup.OFF))

    val notices by course.segments.notices.collectAsState()
    var seen by rememberSaveable(live.rideId) { mutableLongStateOf(0L) }
    var segment by remember(live.rideId) { mutableStateOf<SegmentNotice?>(null) }
    val hideSegment = !display.segment || live.state != "recording" || hint != null || deviation != null
    LaunchedEffect(notices, hideSegment, segment) {
        if (hideSegment) {
            segment = null
            return@LaunchedEffect
        }
        if (segment == null || segment !in notices) {
            segment = notices.firstOrNull { it.serial > seen && it.fresh(SystemClock.elapsedRealtime()) }
            segment?.let { seen = it.serial }
        }
    }
    LaunchedEffect(segment) {
        if (segment != null) {
            delay(3_500)
            segment = null
        }
    }
    val noClimb = remember { CourseProgress() }
    return DashboardGuidance(
        course = selectedCourse?.course,
        terrain = terrain?.forCourse(selectedCourse?.course),
        courseKey = selectedCourse?.key,
        progress = progress.takeIf { selectedCourse != null },
        climbProgress = if (tracking) progress else noClimb,
        guidePoint = progress.cuePoint.takeIf { upcoming && progress.nextCueId != null },
        turn = hint,
        deviation = deviation,
        segment = segment.takeUnless { hideSegment },
        segmentStatus = segmentStatus,
        urgent = urgent,
        dismiss = { showTurn = false; segment = null }
    )
}
