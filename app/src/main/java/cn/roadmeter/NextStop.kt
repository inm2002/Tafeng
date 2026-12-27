package cn.roadmeter

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal const val NEXT_STOP_MIN_AHEAD_M = 15.0

/** A trip-local reminder. The same coordinate can be visited twice and a gap has no route length. */
internal data class NextStop(
    val routeKey: String, val lengthM: Double, val atM: Double, val segment: Int,
    val name: String, val offsetM: Double? = null, val announced: Boolean = false
) {
    fun validFor(key: String, course: BikeCourse) = routeKey == key && key.isNotBlank() &&
        lengthM.isFinite() && abs(course.distanceM - lengthM) < .01 && segment in course.segments.indices &&
        atM.isFinite() && atM > 0 && atM <= lengthM && (offsetM == null || offsetM in 0.0..SUPPLY_RADIUS_M) &&
        name.isNotBlank() && name.length <= 80

    val offsetLabel get() = offsetM?.let(::supplyOffsetLabel)

    fun alert(aheadM: Double, now: Long): NextStopNotice {
        val meters = if (aheadM >= 25) (aheadM / 10).roundToInt() * 10 else aheadM.roundToInt()
        val distance = "前方 $meters 米"
        val label = name.trim().replace(Regex("[\\p{Cntrl}\\s]+"), " ").take(24)
        // Stay within the brief announcement window even with long imported place names.
        val spokenName = label.takeIf { it.length <= 8 } ?: "下一站"
        val speech = listOfNotNull(distance, spokenName, offsetLabel).joinToString("，") + "。"
        return NextStopNotice(distance, label, offsetLabel, speech, now + routeNoticeDurationMs)
    }
}

internal data class NextStopNotice(
    val distance: String, val name: String, val detail: String?, val speech: String, val untilMs: Long
) {
    // System notifications have one title. In the narrow map HUD each line has its own job.
    val title = "$distance · $name"
    val subtitle = listOfNotNull(name, detail).joinToString(" · ")
}

/** The editor and live navigation share the course's measured distance. No gaps are interpolated. */
internal class StopMileage(course: BikeCourse) {
    val slice = SegmentSelection(course).slice
    private val ends = course.segments.runningFold(0) { count, line -> count + line.size }.drop(1)
    val lastIndex = (ends.last() - 1).toDouble()

    fun segmentAt(index: Double): Int = ends.indexOfFirst { index < it }.takeIf { it >= 0 } ?: ends.lastIndex

    /** Accept decimal kilometres to metre precision, including the rounded label of the final point. */
    fun indexFor(text: String): Double? {
        val input = text.trim().replace(',', '.').replace('，', '.').let { if (it.startsWith('.')) "0$it" else it }
        if (!kilometres.matches(input)) return null
        val meters = (input.toDoubleOrNull()?.times(1000) ?: return null).roundToLong()
        val end = slice.length.roundToLong()
        if (meters <= 0 || meters > end) return null
        return if (meters == end) lastIndex else slice.positionAt(meters.toDouble(), end = true)
    }

    private companion object { val kilometres = Regex("""[0-9]{1,7}(?:\.[0-9]{1,3})?""") }
}

/** Updated only on accepted fixes while recording. Reading the notice from another screen does not re-arm it. */
internal class NextStopTracker(private val persist: (NextStop?) -> Unit = {}) {
    private val targetValue = MutableStateFlow<NextStop?>(null)
    val target = targetValue.asStateFlow()
    private val noticeValue = MutableStateFlow<NextStopNotice?>(null)
    val notice = noticeValue.asStateFlow()
    private var pendingVoice = false
    private val approach = RouteApproach()

    fun select(stop: NextStop?) {
        interrupt()
        targetValue.value = stop
        persist(stop)
    }

    fun bind(key: String, course: BikeCourse) {
        interrupt()
        if (targetValue.value?.validFor(key, course) == false) select(null)
    }

    /** Pause, lost fix and external guidance interrupt transient UI/audio only. */
    fun interrupt() {
        approach.reset()
        clearNotice()
    }

    private fun clearNotice() {
        pendingVoice = false
        noticeValue.value = null
    }

    // Stage the candidate on a fix. Only the service knows whether navigation or a
    // segment message won this slot, including when spoken guidance is muted.
    fun markDelivered(now: Long) {
        val stop = targetValue.value ?: return
        if (stop.announced || noticeValue.value?.let { now < it.untilMs } != true) return
        val sent = stop.copy(announced = true)
        targetValue.value = sent
        persist(sent)
    }

    fun takeVoice(now: Long): String? {
        if (!pendingVoice) return null
        pendingVoice = false
        markDelivered(now)
        return noticeValue.value?.takeIf { now < it.untilMs }?.speech
    }

    fun update(progress: CourseProgress, segment: Int?, accuracyM: Double, fixMs: Long, now: Long,
               speedKmh: Double?, guidanceBusy: Boolean) {
        val stop = targetValue.value ?: return
        if (progress.state == CourseState.ARRIVED) {
            select(null)
            return
        }
        val remaining = progress.remainingM
        if (segment == null || progress.state != CourseState.ON_ROUTE || progress.matchPending ||
            remaining == null || !remaining.isFinite() || remaining !in 0.0..(stop.lengthM + 1) ||
            accuracyM !in 0.0..25.0 || now - fixMs !in 0..5_000L || (progress.offRouteM ?: 0.0) > 20) {
            interrupt()
            return
        }
        val along = stop.lengthM - remaining
        val distance = stop.atM - along
        if (segment > stop.segment || segment == stop.segment && distance <= 0) {
            select(null)
            return
        }
        if (segment != stop.segment) {
            interrupt()
            return
        }

        val motion = approach.advance(along, fixMs, speedKmh)
        if (motion == RouteApproach.Motion.Interrupted || guidanceBusy || progress.turnDueSoon(speedKmh) ||
            progress.confirmingRejoin || progress.rejoinApproach ||
            progress.rejoinedUntilMs > now) {
            clearNotice()
            return
        }
        if (stop.announced) {
            if (noticeValue.value?.let { now >= it.untilMs } == true) clearNotice()
            return
        }
        if (distance !in 5.0..300.0 || motion != RouteApproach.Motion.Forward) return
        noticeValue.value = stop.alert(distance, now)
        pendingVoice = true
    }
}
