package cn.roadmeter

import kotlin.math.max

internal data class TrackFix<T>(
    val point: T, val timeMs: Long, val accuracyM: Double,
    val speedMps: Double?, val speedErrorMps: Double?
)
internal data class Motion(val meters: Double, val mps: Double?, val gap: Boolean = false)

/** Track the last accepted fix separately from the position used as the odometer anchor. */
internal class GnssMotion<T>(private val meters: (T,T) -> Double) {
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
            suspect=fix; return null
        }
        suspect=null; last=fix
        val speed=reported(fix)
        val oldSpeed=reported(prior)
        val resolvedDoppler=speed?.takeIf {fix.speedErrorMps!=null && it>max(2.0/3.6,fix.speedErrorMps)
            && (it+(oldSpeed ?: 0.0))*.5*dt<=chord+fix.accuracyM+prior.accuracyM}
        // When the provider gives a resolved Doppler speed, integrate it across this short interval.
        // The combined position uncertainties bound how far that integration can depart from the fixes.
        if(resolvedDoppler!=null && oldSpeed!=null) {
            val travel=(oldSpeed+resolvedDoppler)*0.5*dt
            if(travel<=chord+fix.accuracyM+prior.accuracyM) {
                anchor=fix; beyondAccuracy=false; resolvedMps=resolvedDoppler; positionalMotion=false
                return Motion(travel,resolvedDoppler)
            }
        }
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
