package cn.roadmeter

import kotlin.math.abs
import kotlin.math.max

internal data class TrackFix<T>(
    val point: T, val timeMs: Long, val accuracyM: Double,
    val speedMps: Double?, val speedErrorMps: Double?
) {
    val reliableMovingSpeedMps: Double?
        get() = speedMps?.takeIf {
            it > 1.0 && it <= 40.0 && speedErrorMps != null && speedErrorMps in 0.0..1.0
        }
}
internal data class Motion(val meters: Double, val mps: Double?, val gap: Boolean = false)

/**
 * Sparse fixes can straddle a bend or arrive at uneven intervals. Keep the
 * ordinary position fallback until the next accepted fix confirms movement.
 * Never use a planned course or feed catch-up distance into current speed.
 */
private class SparseDistance<T>(private val meters: (T, T) -> Double) {
    private var approach: TrackFix<T>? = null
    private var entry: TrackFix<T>? = null
    private var approachM = 0.0
    private var pendingM = 0.0
    private var count = 0
    private var longestMs = 0L

    fun clear() {
        approach = null
        entry = null
        pendingM = 0.0
        count = 0
        longestMs = 0L
    }

    // Distance to the segment between the two confirmed outer fixes. A point
    // on a straight ride can move by its own error plus the larger endpoint
    // error, even if the rider stopped and restarted in between.
    private fun outsideCorridor(
        start: TrackFix<T>, end: TrackFix<T>, point: TrackFix<T>, span: Double
    ): Boolean {
        val a = meters(start.point, point.point)
        val b = meters(end.point, point.point)
        val margin = max(1.5, point.accuracyM + max(start.accuracyM, end.accuracyM))
        if (span == 0.0) return a > margin
        val along = (a * a - b * b + span * span) / (2 * span)
        return when {
            along <= 0 -> a > margin
            along >= span -> b > margin
            else -> a * a - along * along > margin * margin
        }
    }

    private fun steady(prior: TrackFix<T>, fix: TrackFix<T>): Boolean {
        val from = prior.reliableMovingSpeedMps ?: return false
        val to = fix.reliableMovingSpeedMps ?: return false
        return abs(from - to) <= .2 * max(from, to)
    }

    // The recorder has already applied its gap and jump checks. Keep at most
    // two sparse intervals, less any net movement credited by the anchor.
    fun defer(prior: TrackFix<T>, fix: TrackFix<T>, chord: Double, travel: Double, credited: Double) {
        val dt = fix.timeMs - prior.timeMs
        val error = max(1.5, prior.accuracyM + fix.accuracyM)
        if (approach == null || dt < 1800 || count >= 2 || !steady(prior, fix) ||
            travel <= chord + error || travel <= 1.5 * error) return clear()
        if (count == 0) entry = prior
        count++
        longestMs = max(longestMs, dt)
        pendingM += travel - credited
    }

    private fun confirmedDistance(
        prior: TrackFix<T>, fix: TrackFix<T>, chord: Double, travel: Double, consistent: Boolean
    ): Double {
        val start = approach ?: return 0.0
        val first = entry ?: return 0.0
        val net = meters(first.point, prior.point)
        val error = max(1.5, first.accuracyM + prior.accuracyM)
        if (consistent && longestMs <= 4000) {
            val direct = meters(start.point, fix.point)
            // One interval can span a U-turn. Multiple fixes inside the
            // accuracy circle may instead be a stop with stale speed.
            val reversed = count == 1 && direct < max(approachM, chord)
            val moved = net > 1.5 && (net > error || reversed)
            if (moved && (outsideCorridor(start, fix, first, direct) ||
                    outsideCorridor(start, fix, prior, direct))) return pendingM.coerceAtLeast(0.0)
        }
        // A late fix can lengthen one interval and shorten the next. Only
        // restore forward movement bounded by both the span and speed integral.
        if (count != 1 || net <= error) return 0.0
        val span = meters(first.point, fix.point)
        val margin = max(1.5, first.accuracyM + fix.accuracyM)
        if (span <= chord + margin) return 0.0
        val pairAgrees = abs(pendingM + travel - span) <= margin
        if (!pairAgrees && !(consistent && net > 1.5 * error)) return 0.0
        return minOf(pendingM, span - travel).coerceAtLeast(0.0)
    }

    fun resolve(prior: TrackFix<T>, fix: TrackFix<T>, chord: Double, travel: Double): Double {
        val error = max(1.5, prior.accuracyM + fix.accuracyM)
        val moving = chord > error && steady(prior, fix)
        val consistent = moving && abs(chord - travel) <= error
        val extra = if (moving && count > 0) confirmedDistance(prior, fix, chord, travel, consistent) else 0.0
        clear()
        if (consistent) {
            approach = prior
            approachM = chord
        }
        return extra
    }
}

/** Track the last accepted fix separately from the position used as the odometer anchor. */
internal class GnssMotion<T>(private val meters: (T,T) -> Double) {
    private val sparse = SparseDistance(meters)
    private var last: TrackFix<T>? = null
    private var previousSegmentFix: TrackFix<T>? = null
    private var anchor: TrackFix<T>? = null
    private var suspect: TrackFix<T>? = null
    private var beyondAccuracy = false
    private var resolvedMps: Double? = null
    private var positionalMotion = false
    var repeatedMovingFix = false
        private set

    fun reset(keepReceiver:Boolean=false) {
        sparse.clear()
        // Retain only the duplicate check across a pause, never a distance/time anchor.
        previousSegmentFix=if(keepReceiver) last ?: previousSegmentFix else null
        repeatedMovingFix = false
        last=null; anchor=null; suspect=null; beyondAccuracy=false; resolvedMps=null; positionalMotion=false
    }
    private fun seed(fix: TrackFix<T>,gap: Boolean): Motion {
        reset(); last=fix; anchor=fix
        return Motion(0.0, reported(fix),gap)
    }
    private fun reported(fix: TrackFix<T>): Double? = fix.speedMps?.takeIf {
        it in 0.0..40.0 && (fix.speedErrorMps == null || fix.speedErrorMps in 0.0..2.0)
    }

    fun update(fix: TrackFix<T>): Motion? {
        repeatedMovingFix = false
        val prior=last ?: previousSegmentFix ?: return seed(fix,false)
        val dtMs=fix.timeMs-prior.timeMs
        if(dtMs<=0) return null
        val chord=meters(prior.point,fix.point)
        // Some providers keep timestamping the same moving fix during signal loss.
        // Never integrate a loop of those reports or refresh its freshness deadline.
        // Require identical positions, but allow jitter in the stale speed field.
        if(chord==0.0 && (reported(prior) ?: 0.0)>2.0/3.6 && (reported(fix) ?: 0.0)>2.0/3.6) {
            // A receiver may repeat the last observation between sparse fixes.
            // Leave all anchors untouched. The next real fix still checks the gap.
            repeatedMovingFix=true
            return null
        }
        if(last==null) return seed(fix,false)
        if(dtMs>5000) return seed(fix,true)
        val dt=dtMs/1000.0
        val candidate=suspect
        if(candidate!=null && fix.timeMs>candidate.timeMs) {
            val local=meters(candidate.point,fix.point)
            val feasible=40.0*(fix.timeMs-candidate.timeMs)/1000+candidate.accuracyM+fix.accuracyM
            // Two fixes agree on a different location. Start a new segment rather than crediting the jump.
            if(local<=feasible && local+prior.accuracyM+fix.accuracyM<chord && local<chord/2)
                return seed(fix,true)
        }
        if(!chord.isFinite() || chord>40.0*dt+prior.accuracyM+fix.accuracyM) {
            sparse.clear()
            suspect=fix; return null
        }
        suspect=null; last=fix
        val speed=reported(fix)
        val oldSpeed=reported(prior)
        val travel = ((speed ?: 0.0) + (oldSpeed ?: 0.0)) * .5 * dt
        val resolvedDoppler=speed?.takeIf {fix.speedErrorMps!=null && it>max(2.0/3.6,fix.speedErrorMps)
            && travel<=chord+fix.accuracyM+prior.accuracyM}
        // When the provider gives a resolved Doppler speed, integrate it across this short interval.
        // The combined position uncertainties bound how far that integration can depart from the fixes.
        if(resolvedDoppler!=null && oldSpeed!=null) {
            anchor=fix; beyondAccuracy=false; resolvedMps=resolvedDoppler; positionalMotion=false
            val extra = sparse.resolve(prior, fix, chord, travel)
            return Motion(travel + extra, resolvedDoppler)
        }
        val fallback = positionalStep(prior, fix, speed, resolvedDoppler)
        sparse.defer(prior, fix, chord, travel, fallback.meters)
        return fallback
    }

    private fun positionalStep(
        prior: TrackFix<T>, fix: TrackFix<T>, speed: Double?, resolvedDoppler: Double?
    ): Motion {
        val base=anchor ?: prior
        val net=meters(base.point,fix.point)
        val uncertainty=max(1.5,base.accuracyM+fix.accuracyM)
        val span=(fix.timeMs-base.timeMs)/1000.0
        if(net>uncertainty) {
            if(beyondAccuracy) {
                // Slow one-second steps can be below GNSS precision; credit the resolved chord once.
                val estimate=net/span
                anchor=fix; beyondAccuracy=false; resolvedMps=estimate; positionalMotion=true
                return Motion(net,resolvedDoppler ?: speed?.takeIf { it>0 && fix.speedErrorMps==null } ?: estimate)
            }
            beyondAccuracy=true
        } else beyondAccuracy=false
        // The same displacement uncertainty takes longer to resolve at climbing speed.
        val uncertaintySeconds=(uncertainty/(2.0/3.6)).coerceIn(5.0,120.0)
        val stationary=net<=uncertainty && span>=uncertaintySeconds
        if(stationary) {
            resolvedMps=0.0; positionalMotion=false
            if(net<=uncertainty/2) anchor=fix
        }
        val plausibleSpeed=when {
            resolvedDoppler!=null ->resolvedDoppler
            speed==0.0 && !beyondAccuracy && !positionalMotion -> 0.0
            speed!=null && speed>0 && fix.speedErrorMps==null && (beyondAccuracy || resolvedMps!=null) -> speed
            stationary -> 0.0
            else -> resolvedMps
        }
        return Motion(0.0,plausibleSpeed)
    }
}
