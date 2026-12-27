package cn.roadmeter

import kotlin.math.*

internal enum class CourseState { WAITING, JOINING, ON_ROUTE, OFF_ROUTE, ARRIVED }
internal enum class DeviationPhase { OFF_ROUTE, CONFIRMING, REJOINED }
internal data class CourseProgress(
    val state:CourseState=CourseState.WAITING, val remainingM:Double?=null, val offRouteM:Double?=null,
    val nextCueName:String?=null, val nextCueM:Double?=null, val nextCueId:String?=null, val rejoinPoint:RoutePoint?=null,val cuePoint:RoutePoint?=null,
    val rejoinedUntilMs:Long=0, val confirmingRejoin:Boolean=false, val deviationFixMs:Long?=null,
    val landmark:String?=null, val rejoinApproach:Boolean=false,
    // ON_ROUTE is debounced. The last matched distance is not necessarily a current fix.
    val matchPending:Boolean=false, val followingTurn:FollowingTurn?=null
) {
    val maneuver=CourseManeuver.parse(nextCueName)
    fun deviationNotice(guiding:Boolean, turnVisible:Boolean, now:Long):DeviationPhase? = when {
        !guiding || matchPending -> null
        rejoinApproach && turnVisible -> null
        state==CourseState.OFF_ROUTE -> if(confirmingRejoin) DeviationPhase.CONFIRMING else DeviationPhase.OFF_ROUTE
        state==CourseState.ON_ROUTE && !turnVisible && now<rejoinedUntilMs -> DeviationPhase.REJOINED
        else -> null
    }
}

/** Gap is measured along the route from the first junction, never from the bike. */
internal data class FollowingTurn(val turn:CourseTurn, val gapM:Double) {
    val meters get() = (gapM / 5).roundToInt() * 5
    val hint get() = "随后 $meters 米"+turn.label
}

/** Show a second maneuver only if the rider would have at most eight seconds to react. */
internal fun CourseProgress.upcomingTurn(speedKmh:Double?):FollowingTurn? {
    val next=followingTurn ?: return null
    if(state!=CourseState.ON_ROUTE || matchPending || rejoinApproach || confirmingRejoin || rejoinedUntilMs!=0L ||
        (nextCueM ?: return null) !in 0.0..100.0 || speedKmh==null || !speedKmh.isFinite())return null
    return next.takeIf { it.gapM<=speedKmh / 3.6 * 8 + 0.5 }
}

/** Keep the last accepted position for matching, never its instructions or return notice. */
private fun CourseProgress.withoutMatch(
    distance:Double?=offRouteM, rejoin:RoutePoint?=null, confirming:Boolean=false, deviationTime:Long?=null
) = CourseProgress(state, remainingM, distance, rejoinPoint=rejoin, confirmingRejoin=confirming,
    deviationFixMs=deviationTime, matchPending=state==CourseState.ON_ROUTE)

/** Stronger evidence than a single lateral offset: sustained forward travel along the same
 * stretch, with good fixes and no jump across the course. Close parallel cycleways stay quiet. */
private class ParallelDeparture {
    private var firstAlong=0.0
    private var since=0L
    private var lastTime=0L
    private var lastAlong=0.0
    private var previous:EarthVector?=null
    private var offset=EarthVector(0.0,0.0,0.0)
    private var segment=-1
    private var fixes=0
    private var approachAlong:Double?=null
    private var aligned=false
    private var leaving=false

    fun clear() { previous=null;approachAlong=null;aligned=false;leaving=false;fixes=0 }
    fun observe(hit:EdgeMatch, point:EarthVector, time:Long):Boolean {
        val last=previous
        val elapsed=time-lastTime
        val lateral=point-hit.position
        if(last!=null && (elapsed !in 1..3000 || hit.segment!=segment || hit.along<lastAlong-4 ||
            (point-last).length()>6+.018*elapsed))clear()
        when {
            hit.distance<=10 -> {
                if(approachAlong==null)approachAlong=hit.along
                if(hit.along-approachAlong!!>=24)aligned=true
                leaving=false;fixes=0
            }
            hit.distance<28 -> {
                approachAlong=null
                if(aligned && previous!=null && hit.distance>offset.length()+1)leaving=true
                fixes=0
            }
            aligned && leaving && lateral.dot(offset)>0 -> {
                if(fixes==0) {since=time;firstAlong=hit.along}
                fixes++
            }
            else -> clear()
        }
        lastTime=time
        lastAlong=hit.along
        segment=hit.segment
        previous=point
        offset=lateral
        return fixes>=5 && time-since>=8000 && hit.along-firstAlong>=45
    }
}

/** The usual two-second arrival window misses a rider who continues past the destination.
 * Require a precise approach, a crossing, then a separate fix continuing beyond the line. */
private class CourseFinishPass(private val gate: SegmentGate) {
    private data class Fix(val point: EarthVector, val time: Long, val offset: Double)
    private var approach: Fix? = null
    private var crossing: Fix? = null
    val hasApproach get() = approach != null

    fun clear() { approach = null; crossing = null }

    fun observe(point: EarthVector, time: Long, accuracy: Double): Boolean {
        val offset = gate.signed(point)
        if (accuracy > 8 || gate.lateral(point) > 8 || offset !in -45.0..70.0) {
            clear()
            return false
        }
        // Always advance the last pre-line fix, including just before the destination.
        // With two-second updates an older fix may already be four seconds behind.
        if (offset < -.02) {
            approach = Fix(point, time, offset)
            crossing = null
            return false
        }
        val start = approach ?: return false
        val crossed = crossing
        val previous = crossed ?: start
        val elapsed = time - previous.time
        val step = (point - previous.point).length()
        if (elapsed !in 1..3000 || step > 4 + .020 * elapsed) {
            clear()
            return false
        }
        if (crossed == null) {
            if (gate.crossing(start.point, point, 8.0, .85) != null) {
                crossing = Fix(point, time, offset)
            }
            return false
        }
        return elapsed >= 500 && time - start.time >= 1500 && offset >= 10 &&
            offset - crossed.offset >= max(4.0, step * .80)
    }
}

/** Build the spatial and cue indexes off the UI thread before accepting fixes. */
internal class CourseNavigator(course:BikeCourse) {
    private val index=CourseIndex(course)
    private val length = index.length
    private val cues = CourseCues(course, index)
    private val finishPass = index.edges.lastOrNull()?.let { last ->
        // Estimate the arrival heading on this continuous leg only. A final GPS jitter
        // or a gap between track segments must not create a virtual finish line.
        index.pointOnSegment(length - 12, last.segment)?.let { last.b - it }
            ?.takeIf { it.length() >= 10 }?.let { CourseFinishPass(SegmentGate(last.b, it)) }
    }
    var progress=CourseProgress()
        private set
    private var anchor:EdgeMatch?=null
    // Two legs separated by a track gap have the same mileage at the break.
    val matchedSegment get() = anchor?.segment?.takeIf { progress.state == CourseState.ON_ROUTE && !progress.matchPending }
    private var lastInput:Long?=null
    private var lastGood:Long?=null
    private var lastOn:Long?=null
    private var forwardSpeedMps = 0.0
    private var farSince:Long?=null
    private val parallel=ParallelDeparture()
    private var nearSince:Long?=null
    private var awaitingRejoin=false
    private var nearPoint:EarthVector?=null
    private var nearAccuracy=0.0
    private var wrongWayNearRoute=false
    private var passedRejoinCue: LocatedCue? = null
    private data class ApproachFix(val point:EarthVector,val accuracy:Double,val time:Long)
    private var approachFix:ApproachFix?=null
    private var approachHeading:EarthVector?=null
    private var headingTime=0L
    private var finishSince:Long?=null
    private var relocateSince:Long?=null
    private var relocateAt=0.0
    private var finishArmed=false
    private var approachedFromOutside=false
    private var entryPoint:EarthVector?=null
    private var entryAccuracy=0.0

    fun reset() {
        anchor=null
        lastOn=null
        awaitingRejoin=false
        passedRejoinCue=null
        approachedFromOutside=false
        finishArmed=false
        progress=CourseProgress()
        resume()
    }
    fun resume() {
        lastInput = null
        lastGood = null
        finishPass?.clear()
        clearMotionEvidence()
        if (progress.state != CourseState.ARRIVED) progress = CourseProgress()
    }

    // Preserve the last accepted anchor and its timestamp. Reacquisition uses
    // them to bound the search, but must not reuse short-lived motion evidence.
    private fun clearMotionEvidence() {
        forwardSpeedMps = 0.0
        entryPoint = null
        resetApproach()
        parallel.clear()
        farSince = null
        clearRejoinWindow()
        finishSince = null
        relocateSince = null
    }

    private fun clearRejoinWindow() {
        nearPoint=null
        nearSince=null
        wrongWayNearRoute=false
    }

    /** A fix inside the corridor starts an observation window. The next displacement must
     * follow a directed edge, advance onto its geometry, and stay close to that same road. */
    private fun rejoinMatch(point:EarthVector,accuracy:Double,time:Long,prior:EdgeMatch,reach:Double):Pair<EdgeMatch,EarthVector>? {
        val from=nearPoint
        val since=nearSince
        fun restart() { nearPoint=point;nearAccuracy=accuracy;nearSince=time }
        if(from==null || since==null || time-since>8000) {restart();wrongWayNearRoute=false;return null}
        val move=point-from
        val distance=move.length()
        if(time-since<1500 || distance<max(4.5,max(accuracy,nearAccuracy)*1.18))return null
        if(distance>6+.021*(time-since)) {restart();return null}
        val tolerance=(accuracy*1.35).coerceIn(7.0,17.0)
        fun follows(vector:EarthVector)=vector.dot(move)>=.9*vector.length()*distance
        val aligned:(CourseEdge,EdgeMatch)->Boolean={edge,hit ->
            follows(edge.delta) &&
                // A projection clamped to a junction ahead cannot prove the rider is on its exit.
                (hit.along!=edge.start || (point-hit.position).dot(move)>=-1.0*distance) &&
                (hit.position-from).dot(move)>=distance*distance*.55 &&
                // A two-metre kink in a sampled GPX is not a second road across an intersection.
                (edge.length>=8 || listOfNotNull(
                    index.pointOnSegment(hit.along-8,hit.segment)?.let {hit.position-it},
                    index.pointOnSegment(hit.along+8,hit.segment)?.let {it-hit.position}
                ).any {it.length()>4 && follows(it)})
        }
        val global=index.nearest(point,within=tolerance,anchor=prior.along,accept=aligned)
        if(global==null) {restart();wrongWayNearRoute=true;return null}
        wrongWayNearRoute=false
        val local=index.nearest(point,prior.along-reach,prior.along+reach,prior.along,
            within=min(tolerance,global.distance+3),accept=aligned)
        return (local ?: global) to move
    }

    /** If the rider came straight onto the exit of the original turn, its old approach
     * instruction no longer applies. Include a cue just behind this fix in case the next fix jitters. */
    private fun passedTurn(hit:EdgeMatch,heading:EarthVector):LocatedCue? {
        val next=cues.nearestTurn(hit,12.0) ?: return null
        val at=next.point.earthPoint()
        val before=index.pointOnSegment(next.position-12,next.segment) ?: return null
        val after=index.pointOnSegment(next.position+12,next.segment) ?: return null
        val incoming=at-before
        val outgoing=after-at
        val followsExit=outgoing.dot(heading)/(outgoing.length()*heading.length())
        val followsEntry=incoming.dot(heading)/(incoming.length()*heading.length())
        return next.takeIf { followsExit>.9 && followsExit-followsEntry>.1 }
    }

    private fun resetApproach() {
        approachFix=null
        approachHeading=null
    }
    private fun observeApproach(point:EarthVector,accuracy:Double,time:Long):EarthVector? {
        if(accuracy>9.0) {resetApproach();return null}
        val old=approachFix
        if(old==null || time-old.time>4000) {
            approachFix=ApproachFix(point,accuracy,time)
            approachHeading=null
        } else {
            val move=point-old.point
            if(move.length()>=max(7.0,1.5*max(old.accuracy,accuracy))) {
                approachHeading=move.takeIf {it.length()<=4+.020*(time-old.time)}
                headingTime=time
                approachFix=ApproachFix(point,accuracy,time)
            }
        }
        return approachHeading?.takeIf {time-headingTime<=1800}
    }

    /** A rider approaching a known junction from a side street can need a different turn.
     * Offer it while still off route; only travel on an outgoing edge confirms the rejoin. */
    private fun approachTurn(hit:EdgeMatch,point:EarthVector,heading:EarthVector,accuracy:Double):Pair<LocatedCue,Double>? {
        val cue=cues.nearestTurn(hit,20.0) ?: return null
        // Roundabout/exit geometry can contain several different decision points.
        when(cue.maneuver?.turn) {
            CourseTurn.LEFT,CourseTurn.RIGHT,CourseTurn.SHARP_LEFT,CourseTurn.SHARP_RIGHT,
            CourseTurn.LEFT_BEND,CourseTurn.RIGHT_BEND,CourseTurn.FORK_LEFT,CourseTurn.FORK_RIGHT -> Unit
            else -> return null
        }
        val center=cue.point.earthPoint()
        val toJunction=center-point
        val distance=toJunction.length()
        if(distance !in 1.0..18.0)return null
        val toward=toJunction.dot(heading)/(distance*heading.length())
        if(toward<.92 || distance*sqrt(max(0.0,1-toward*toward))>accuracy.coerceIn(3.0,6.0))return null
        val before=index.pointOnSegment(cue.position-12,cue.segment) ?: return null
        val after=index.pointOnSegment(cue.position+12,cue.segment) ?: return null
        val incoming=center-before
        if(incoming.dot(heading)>.8*incoming.length()*heading.length())return null
        val otherVisit=index.nearest(center,within=max(7.0,accuracy)) {_,candidate ->
            candidate.segment!=cue.segment || abs(candidate.along-cue.position)>25.0
        }
        if(otherVisit!=null)return null
        val angle=signedTurn(heading,after-center,center)
        if(abs(angle) !in 32.0..145.0)return null
        val action=if(angle>0.0) CourseTurn.LEFT else CourseTurn.RIGHT
        return cue.copy(name=action.spoken,id="rejoin-${cue.id}-${action.clip}",landmark=null) to distance
    }

    /** Choose a branch only after observed movement distinguishes separate visits to the same place. */
    private fun firstMatch(point:EarthVector,closest:EdgeMatch,accuracy:Double,near:Double):EdgeMatch? {
        val start=index.edges.first().a
        val startRadius=minOf(12.0,max(6.0,accuracy),length*.12)
        if((point-start).length()<=startRadius) {
            index.nearest(point,0.0,min(40.0,length*.25))?.let { return it }
        }
        val radius=min(near,closest.distance+accuracy.coerceIn(2.0,8.0))
        // Nearby vertices on the same line do not represent different branches.
        val separation=max(12.0,2*radius+1)
        fun otherBranch(reference:EdgeMatch,heading:((CourseEdge)->Boolean)?=null)=index.nearest(point,within=radius) { edge,hit ->
            abs(hit.along-reference.along)>separation && heading?.invoke(edge)!=false
        }
        if(!approachedFromOutside && closest.distance<=accuracy.coerceIn(6.0,12.0) && otherBranch(closest)==null)
            return closest

        val aligned=entryAlignment(point,accuracy) ?: return null
        val candidate=index.nearest(point,within=radius) {edge,_->aligned(edge)}
        return candidate?.takeIf { otherBranch(it,aligned)==null }
    }

    private fun entryAlignment(point:EarthVector,accuracy:Double):((CourseEdge)->Boolean)? {
        val previous=entryPoint
        if(previous==null) {
            entryPoint=point
            entryAccuracy=accuracy
            return null
        }
        val movement=point-previous
        val distance=movement.length()
        if(distance<max(min(12.0,length*.2),entryAccuracy+accuracy))return null
        // At a crossing, discard the approach vector and let the next fixes show the exit direction.
        entryPoint=point
        entryAccuracy=accuracy
        return { edge -> edge.delta.dot(movement)>=.75*edge.delta.length()*distance }
    }

    /** At a hairpin, two visits can fit one GPS fix. Only consider a second
     * projection if the nearest one conflicts with the rider's movement. */
    private fun continuousMatch(point: EarthVector, prior: EdgeMatch, hit: EdgeMatch, accuracy: Double, elapsedMs: Long, speedKmh: Double?): EdgeMatch {
        val tolerance = accuracy.coerceIn(3.0, 8.0)
        val step = (point - prior.position).length()
        val expected = forwardSpeedMps * elapsedMs / 1000.0
        val forward = max(step, expected) * 1.25 + tolerance * 1.5
        val advance = hit.along - prior.along
        if (hit.distance > tolerance * 2) return hit
        val barelyMoved = step <= tolerance && expected > 2 * tolerance
        // On an exact retrace the forward tie-break can select the return leg
        // for a small backward drift. Prefer the same visit while stationary.
        if (barelyMoved && advance > 2 * tolerance) {
            val nearby = index.nearest(point, prior.along - tolerance, prior.along + tolerance,
                within = hit.distance + PROJECTION_TIE_M)
            if (nearby != null && nearby.segment == prior.segment && nearby.coincidesWith(hit)) return nearby
        }
        // Sparse fixes can land on opposite sides of two tight bends. A near-zero
        // advance may then be a projection onto an earlier visit. Only reconsider
        // if pace separates the visits and neither the fix nor speed indicates a stop.
        val stalled = expected > 4 * tolerance && advance in -1.0..(expected / 2) &&
            step > max(1.0, prior.distance + PROJECTION_TIE_M) &&
            (speedKmh == null || speedKmh > 2.0)
        if (!stalled && advance in -1.0..forward) return hit
        val from = when {
            stalled -> prior.along + expected - tolerance * 2
            advance < -forward -> prior.along - tolerance * 2
            else -> prior.along
        }
        // A much closer projection on another pass must not shrink the GPS
        // corridor for the current leg. Require a tighter fit for a stalled fix.
        val radius = if (stalled) tolerance else tolerance * 1.5
        val alternative = index.nearest(point, from, prior.along + forward, prior.along, radius) { edge, other ->
            // A second vertex on a straight road is not a separate visit.
            other.segment == prior.segment &&
                abs(other.along - hit.along) > (other.position - hit.position).length() + 2.0 &&
                (!stalled || index.isLocalProjection(point, edge, other))
        } ?: return hit
        // A speed estimate can lag behind a stop. Exact retraces provide no
        // spatial evidence for changing visits, even if the pace would fit.
        val ambiguous = stalled || (barelyMoved && alternative.along - prior.along > 2 * tolerance)
        return if (ambiguous && alternative.coincidesWith(hit)) hit else alternative
    }

    /** Out and back legs can share every coordinate. If the rider passed a turnaround
     * during signal loss, wait for real movement before choosing a visit within reach. */
    private fun reacquire(point:EarthVector,accuracy:Double,prior:EdgeMatch,reach:Double,hit:EdgeMatch):EdgeMatch? {
        val radius=hit.distance+accuracy.coerceIn(2.0,6.0)
        val from=prior.along-reach
        val to=prior.along+reach
        val separation=max(12.0,2*radius+1)
        val another=index.nearest(point,from,to,within=radius) { _,other ->
            abs(other.along-hit.along)>separation
        }
        if(another==null)return hit
        val aligned=entryAlignment(point,accuracy) ?: return null
        return index.nearest(point,from,to,prior.along,radius) { edge,_ -> aligned(edge) } ?: hit
    }
    fun update(lat:Double,lon:Double,accuracyM:Double,timeMs:Long,speedKmh:Double?=null):CourseProgress {
        if(progress.state==CourseState.ARRIVED || lastInput?.let { timeMs<=it }==true)return progress
        lastInput=timeMs
        if(lat !in -90.0..90.0 || lon !in -180.0..180.0 || accuracyM !in 0.0..40.0) {
            finishPass?.clear()
            clearMotionEvidence()
            progress=if(lastGood?.let { timeMs-it>5_000 }==true) CourseProgress()
                else progress.withoutMatch()
            return progress
        }
        val gapMs=lastGood?.let { timeMs-it } ?: 0L
        if(gapMs>5_000L) {
            clearMotionEvidence()
            if(progress.state==CourseState.OFF_ROUTE) progress=CourseProgress()
        }
        lastGood=timeMs
        val point=RoutePoint(lat,lon).earthPoint()
        val approach=if(awaitingRejoin)observeApproach(point,accuracyM,timeMs) else null
        val near=if(awaitingRejoin) (accuracyM*1.3).coerceIn(18.0,22.0)
            else max(18.0,accuracyM*1.3)
        val far=max(40.0,accuracyM*2)
        val prior=anchor
        if(awaitingRejoin && progress.state!=CourseState.OFF_ROUTE)
            progress=CourseProgress(CourseState.OFF_ROUTE,prior?.let {length-it.along})
        // RideCourse signals loss with resume(). Cover long delivery stalls too,
        // while still accepting sparse fixes on an uninterrupted ride.
        val recovering=progress.state==CourseState.WAITING || gapMs>=20_000L
        val floor=if(recovering)120.0 else 40.0
        val elapsed = lastOn?.let { timeMs - it } ?: 0L
        val reach = (40 + elapsed * .025).coerceIn(floor, 1000.0)
        val continuous = !recovering && !awaitingRejoin && elapsed in 1..5000L
        val local = prior?.let {
            val hit = index.nearest(point, it.along - reach, it.along + reach, it.along)
            if (continuous && hit != null) continuousMatch(point, it, hit, accuracyM, elapsed, speedKmh) else hit
        }
        val closest=if(prior!=null && local!=null && local.distance<=min(8.0,accuracyM))local
            else index.nearest(point) ?: return progress
        var hit=if(prior==null) {
            if(closest.distance>near) {
                approachedFromOutside=true
                entryPoint=null
            }
            val initial=if(closest.distance<=near) firstMatch(point,closest,accuracyM,near) else null
            if(initial==null) {
                progress=CourseProgress(CourseState.JOINING,offRouteM=closest.distance)
                return progress
            }
            initial
        } else if(local!=null && local.distance<=near && local.distance<=closest.distance+min(12.0,near/2))local else closest
        if(recovering && !awaitingRejoin && prior!=null && hit===local && hit.distance<=near) {
            hit=reacquire(point,accuracyM,prior,reach,hit) ?: run {
                progress=CourseProgress()
                return progress
            }
        }
        // Just past a loop's finish the first edge can be closer than the endpoint.
        // Only continue an existing approach on the final leg. Keep the normal hit
        // for all other navigation, including relocation if the crossing fails.
        val finishHit = if (finishPass?.hasApproach == true && prior != null && local != null &&
            length - prior.along <= 50 && prior.segment == index.edges.last().segment &&
            local.along == length && abs(hit.along - prior.along) > reach) local else hit
        if (finishArmed && !awaitingRejoin && prior != null && lastOn != null &&
            finishHit.segment == index.edges.last().segment && length - finishHit.along <= 50 &&
            abs(finishHit.along - prior.along) <= reach) {
            if (finishPass?.observe(point, timeMs, accuracyM) == true) {
                progress = CourseProgress(CourseState.ARRIVED, 0.0, finishHit.distance)
                return progress
            }
        } else finishPass?.clear()
        val tracksParallel=if(accuracyM<=6 && closest.distance<far && (prior==null ||
            (local!=null && closest.segment==prior.segment && abs(local.along-closest.along)<=8 &&
                abs(closest.along-prior.along)<=reach))) {
            parallel.observe(closest,point,timeMs)
        } else {parallel.clear();false}
        if(hit.distance>near) {
            forwardSpeedMps = 0.0
            clearRejoinWindow();finishSince=null;relocateSince=null
            if(closest.distance>=far) {
                val since=farSince ?: timeMs
                farSince=since
                if(timeMs-since>=3000)progress=CourseProgress(CourseState.OFF_ROUTE,
                    anchor?.let { length-it.along },closest.distance)
            } else {
                farSince=null
                if(tracksParallel)progress=CourseProgress(CourseState.OFF_ROUTE,prior?.let {length-it.along},closest.distance)
            }
            if(progress.state==CourseState.OFF_ROUTE)awaitingRejoin=true
            val rejoin=if(!awaitingRejoin)null else when {
                local!=null && local.distance<=closest.distance+max(8.0,accuracyM) -> local
                prior==null || abs(closest.along-prior.along)<=reach+120 -> closest
                else -> null
            }
            progress=progress.withoutMatch(distance=closest.distance,rejoin=rejoin?.position?.coordinates(),
                deviationTime=timeMs.takeIf { progress.state==CourseState.OFF_ROUTE && (closest.distance>=far || tracksParallel) })
            return progress
        }
        farSince=null
        var rejoinHeading:EarthVector?=null
        if(awaitingRejoin && prior!=null) {
            val directed=rejoinMatch(point,accuracyM,timeMs,prior,reach)
            if(directed==null) {
                finishSince=null
                val turn=approach?.let {approachTurn(hit,point,it,accuracyM)}
                progress=progress.copy(offRouteM=closest.distance,rejoinPoint=null,confirmingRejoin=!wrongWayNearRoute,
                    deviationFixMs=null,rejoinApproach=turn!=null,nextCueId=turn?.first?.id,nextCueName=turn?.first?.name,
                    cuePoint=turn?.first?.point,nextCueM=turn?.second,landmark=null)
                return progress
            }
            hit=directed.first
            rejoinHeading=directed.second
        }
        val relocating = prior != null && lastOn != null && abs(hit.along - prior.along) > reach
        if (relocating) {
            forwardSpeedMps = 0.0
            // Do not jump to a distant crossing or finish line on one apparently accurate GPS spike.
            val since=relocateSince?.takeIf { abs(relocateAt-hit.along)<=100 } ?: timeMs
            relocateSince=since
            relocateAt=hit.along
            // Crossing a nearby return leg can keep it in range for several seconds.
            // Allow more time to confirm relocation at the edge of the GPS corridor.
            val confirmationMs = if (hit.distance > (accuracyM * 1.35).coerceIn(7.0, 17.0)) 6000L else 3000L
            if (timeMs - since < confirmationMs) {
                finishSince=null
                progress=progress.withoutMatch(rejoin=progress.rejoinPoint,confirming=progress.state==CourseState.OFF_ROUTE)
                return progress
            }
        }
        relocateSince=null
        if(rejoinHeading!=null) {
            passedRejoinCue=passedTurn(hit,rejoinHeading)
            awaitingRejoin=false
            resetApproach()
        } else {
            // Ignore jitter at the exit. Once a fix is accepted well before the
            // same turn again (e.g. after a pause), the approach is valid again.
            passedRejoinCue = passedRejoinCue?.takeUnless {
                it.segment == hit.segment && it.position - hit.along > max(20.0, 2 * accuracyM)
            }
        }
        clearRejoinWindow()
        // Estimate forward pace only across continuous fixes on the same leg.
        forwardSpeedMps = if (continuous && !relocating && prior?.segment == hit.segment && elapsed >= 500L) {
            val speed = ((hit.along - prior.along) * 1000 / elapsed).coerceIn(0.0, 25.0)
            if (forwardSpeedMps == 0.0) speed else .8 * forwardSpeedMps + .2 * speed
        } else 0.0
        anchor=hit
        lastOn=timeMs
        val remaining=(length-hit.along).coerceAtLeast(0.0)
        if(remaining>=min(50.0,length*.55))finishArmed=true
        val arrivalRadius=minOf(max(12.0,accuracyM),22.0,length*.22)
        val last=index.edges.last()
        val nearFinish=finishArmed && hit.segment==last.segment && remaining<=arrivalRadius &&
            point.arcDistanceTo(last.b)<=arrivalRadius
        if(nearFinish) {
            val since=finishSince ?: timeMs
            finishSince=since
            if(timeMs-since>=2000) {
                progress=CourseProgress(CourseState.ARRIVED,0.0,hit.distance)
                return progress
            }
        } else finishSince=null
        val cue = cues.nextCue(hit, passedRejoinCue?.id)
        val rejoinedUntil=when {
            progress.state==CourseState.OFF_ROUTE -> timeMs+2_600
            progress.rejoinedUntilMs>timeMs -> progress.rejoinedUntilMs
            else -> 0L
        }
        progress=CourseProgress(CourseState.ON_ROUTE,remaining,hit.distance,cue?.name,
            cue?.let { max(0.0,it.position-hit.along) },cue?.id,cuePoint=cue?.point,rejoinedUntilMs=rejoinedUntil,landmark=cue?.landmark,
            followingTurn=cue?.let { cues.followingTurn(it, hit, accuracyM) })
        return progress
    }
}
