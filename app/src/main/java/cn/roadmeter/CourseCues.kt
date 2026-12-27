package cn.roadmeter

import kotlin.math.*

internal data class LocatedCue(val position:Double,val segment:Int,val name:String,val id:String,val point:RoutePoint,
                              val landmark:String?=null) {
    val maneuver=CourseManeuver.parse(name)
    val isDirection get()=maneuver!=null
}

/**
 * GPX tracks can describe a switchback as one apex or several consecutive changes
 * in heading. Work in metres, not point counts. Never bridge a segment boundary.
 */
private inline fun inferredBend(
    pivot: EarthVector, retraceRoom: Boolean, sample: (Int) -> EarthVector
): String? {
    val before = sample(-8)
    val after = sample(8)
    val incoming = pivot - before
    val outgoing = after - pivot
    if (incoming.length() < 5 || outgoing.length() < 5) return null
    val turn = signedTurn(incoming, outgoing, pivot)
    val angle = abs(turn)
    if (angle < 26) return null
    if (angle >= 172) {
        // Require sustained retracing. One bad point or a sharp hairpin is not a U-turn.
        if (!retraceRoom) return null
        for (offset in 12..52 step 8) {
            if ((sample(offset) - sample(-offset)).length() > 3.0) return null
        }
        return CourseTurn.UTURN.label
    }
    val sign = if (turn > 0) 1 else -1
    val entry = signedTurn(before - sample(-32), incoming, pivot) * sign
    val exit = signedTurn(outgoing, sample(32) - after, pivot) * sign
    val gentle = if (angle in 50.0..150.0 && abs(entry) <= 18 && abs(exit) <= 18) {
        if (turn > 0) "路线向左弯" else "路线向右弯"
    } else null
    if (entry < -18 || entry > 60) return null
    // Sum changes of the same sign. A single angle from approach to exit loses the
    // direction when the road bends through 180 degrees or slightly more.
    var sweep = angle
    var last = outgoing
    var previous = after
    for (offset in 16..40 step 8) {
        val next = sample(offset)
        val heading = next - previous
        if (heading.length() < 4) return gentle
        val step = signedTurn(last, heading, pivot) * sign
        if (step !in -15.0..145.0) return gentle
        sweep += step
        last = heading
        previous = next
    }
    if (sweep !in 122.0..216.0) return gentle
    return if (turn > 0) CourseTurn.SHARP_LEFT.label else CourseTurn.SHARP_RIGHT.label
}

private inline fun <T:Any> mapCourseCues(course:BikeCourse,index:CourseIndex,
                                        place:(Int,CourseCue,EdgeMatch)->T):List<T> {
    val last=index.edges.lastOrNull() ?: return emptyList()
    // A GPX may revisit its finish gate on a shorter inner loop. Multiple finish
    // markers can denote stage finishes, so keep their ordinary visit order.
    val finish=course.cues.singleOrNull { CourseManeuver.finishLabel(it.name) != null }
    val earlierVisits=HashMap<RoutePoint,Double>()
    return course.cues.mapIndexedNotNull { n,cue ->
        val position=cue.point.earthPoint()
        val nearest=index.nearest(position) ?: return@mapIndexedNotNull null
        if(nearest.distance>65 || cue.name.isBlank())return@mapIndexedNotNull null
        if(cue===finish && last.end-nearest.along>12) {
            // Limit this tie-break to the actual endpoint, allowing for coordinate rounding.
            val gap=last.b.arcDistanceTo(position)
            if(gap<=5.0 && gap<=nearest.distance+2.0)
                return@mapIndexedNotNull place(n,cue,EdgeMatch(gap,last.end,last.segment,last.b))
        }
        // GPX routes may name the same junction on more than one visit to a circuit.
        val later=earlierVisits[cue.point]?.let { previous->index.nearest(position,from=previous+12) }
        val match=later?.takeIf { it.distance<=nearest.distance+3 } ?: nearest
        earlierVisits[cue.point]=match.along
        place(n,cue,match)
    }
}

/** Keep the original GPX waypoint and its visit, before navigation derives bends and combines prompts. */
internal data class PlacedCourseCue(val cue:CourseCue,val segment:Int,val distanceM:Double)

internal fun placedCourseCues(course:BikeCourse):List<PlacedCourseCue> {
    if(course.cues.isEmpty())return emptyList()
    return mapCourseCues(course,CourseIndex(course)) { _,cue,match ->
        PlacedCourseCue(cue,match.segment,match.along)
    }
}

private fun buildCourseCues(course:BikeCourse,index:CourseIndex):List<LocatedCue> {
    val explicit=mapCourseCues(course,index) { n,cue,match ->
        val name = CourseManeuver.navigationName(cue.name, index.edges.last().end - match.along <= 1.0)
        LocatedCue(match.along,match.segment,name,"point-$n",match.position.coordinates())
    }.sortedBy { it.position }
    val result=explicit.toMutableList()
    val namedBySegment=explicit.filter { it.isDirection }.groupBy { it.segment }
    val edges=index.edges
    // Sample approach/departure headings at two distance scales so dense GPS noise and gentle arcs stay quiet.
    var first=0
    while(first<edges.size) {
        val segment=edges[first].segment
        var after=first+1
        while(after<edges.size && edges[after].segment==segment)after++
        val named=namedBySegment[segment].orEmpty()
        var firstExplicit=0
        var nextTest=edges[first].start+32
        for(i in first+1 until after) {
            val e=edges[i]
            val pos=e.start
            if(pos<nextTest || pos+32>edges[after-1].end)continue
            nextTest=pos+3
            while(firstExplicit<named.size && named[firstExplicit].position<pos-25)firstExplicit++
            if(firstExplicit<named.size && named[firstExplicit].position<=pos+25)continue
            val room = pos - edges[first].start >= 52 && edges[after-1].end - pos >= 52
            val bend = inferredBend(e.a,room) { offset -> index.pointAt(pos + offset, first, after) } ?: continue
            result.add(LocatedCue(pos,segment,bend,"bend-$i",e.a.coordinates()))
            nextTest=pos+45
        }
        first=after
    }
    // A GPX waypoint can describe the same junction ("过桥"). Keep it on the direction card
    // instead of issuing two competing prompts. Distances are along one continuous track only.
    return result.sortedBy { it.position }.groupBy { it.segment }.toSortedMap().values.flatMap { section ->
        val turns=section.filter { it.maneuver!=null }
        val labels=mutableMapOf<String,LocatedCue>()
        var nearest=0
        for(poi in section) {
            if(poi.isDirection || turns.isEmpty())continue
            while(nearest<turns.lastIndex && abs(turns[nearest+1].position-poi.position) <
                abs(turns[nearest].position-poi.position))nearest++
            val turn=turns[nearest]
            val offset=abs(turn.position-poi.position)
            val old=labels[turn.id]
            if(offset<=18 && (old==null || offset<abs(turn.position-old.position))) labels[turn.id]=poi
        }
        val attached=labels.values.mapTo(mutableSetOf()) { it.id }
        section.filter {it.id !in attached}.map { cue -> labels[cue.id]?.let { cue.copy(landmark=it.name) } ?: cue }
    }
}

/** Immutable turn and landmark lookup. Only the navigator remembers which cue the rider passed. */
internal class CourseCues(course: BikeCourse, index: CourseIndex) {
    private val cues=buildCourseCues(course,index)
    private val turns=cues.filter {it.maneuver!=null}

    fun nextCue(hit: EdgeMatch, passedRejoinCue: String?): LocatedCue? {
        fun next(items:List<LocatedCue>):LocatedCue? {
            var lo=0
            var hi=items.size
            while(lo<hi) {
                val mid=lo+(hi-lo)/2
                if(items[mid].position<hit.along-4 || items[mid].segment<hit.segment)lo=mid+1 else hi=mid
            }
            if(passedRejoinCue!=null && items.getOrNull(lo)?.id==passedRejoinCue)lo++
            return items.getOrNull(lo)?.takeIf { it.segment==hit.segment }
        }
        val upcoming=next(cues) ?: return null
        if(upcoming.maneuver!=null)return upcoming
        return next(turns)?.takeIf {it.position-hit.along<=100.0} ?: upcoming
    }
    fun followingTurn(cue:LocatedCue,hit:EdgeMatch,accuracyM:Double):FollowingTurn? {
        if(cue.position-hit.along>100 || accuracyM>15 || hit.distance>15)return null
        fun eligible(turn:CourseTurn?)=when(turn) {
            null, CourseTurn.STRAIGHT, CourseTurn.ROUNDABOUT, CourseTurn.EXIT_ROUNDABOUT, CourseTurn.UTURN -> false
            else -> true
        }
        if(!eligible(cue.maneuver?.turn))return null
        // Do not skip an intervening instruction, cross a track break or pick between conflicting cues.
        val index=turns.binarySearchBy(cue.position) { it.position }
        if(turns.getOrNull(index)?.id!=cue.id || turns.getOrNull(index-1)?.position==cue.position)return null
        val next=turns.getOrNull(index+1) ?: return null
        val turn=next.maneuver?.turn ?: return null
        if(next.segment!=cue.segment || !eligible(turn) || turns.getOrNull(index+2)?.position==next.position)return null
        val gap=next.position-cue.position
        if(gap !in max(15.0,accuracyM*2)..70.0)return null
        return FollowingTurn(turn,gap)
    }

    fun nearestTurn(hit:EdgeMatch,radius:Double):LocatedCue? {
        if(turns.isEmpty())return null
        val insertion=turns.binarySearchBy(hit.along) {it.position}.let {if(it<0) -it-1 else it}
        return listOfNotNull(turns.getOrNull(insertion-1),turns.getOrNull(insertion))
            .filter {it.segment==hit.segment && abs(it.position-hit.along)<=radius}
            .minByOrNull {abs(it.position-hit.along)}
    }
}
