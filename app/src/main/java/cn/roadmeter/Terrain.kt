package cn.roadmeter

import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sign
import kotlin.math.sqrt

/** Reject isolated high-rate pressure spikes; the distance-based grade fit supplies the longer baseline. */
internal class RidePressureFilter {
    private var prior:Float?=null
    private var older:Float?=null
    private var stamp=0L
    private var filtered:Float?=null
    fun reset() {prior=null;older=null;filtered=null;stamp=0}
    fun add(raw:Float,now:Long,moving:Boolean):Float? {
        if(raw !in 280f..1100f || now<=stamp)return null
        val dt=now-stamp
        if(dt>4000)reset()
        val a=older;val b=prior;val old=filtered
        val input=if(dt<=350 && a!=null && b!=null)raw.coerceIn(minOf(a,b),maxOf(a,b)) else raw
        val tau=if(moving)700.0 else 1500.0
        val value=if(old==null)input else (old+(1-exp(-dt/tau))*(input-old)).toFloat()
        older=if(dt<=350)b else null;prior=raw;stamp=now;filtered=value
        return value
    }
}

private data class TerrainPoint(val distance: Double, val height: Double, val accuracy: Double,
                               val startDistance: Double = distance)

/** All fit windows contain observations at distinct horizontal distances. */
private class HeightLine(points: Collection<TerrainPoint>) {
    val centerDistance = points.sumOf { it.distance } / points.size
    val centerHeight = points.sumOf { it.height } / points.size
    val distanceSquares = points.sumOf { (it.distance - centerDistance) * (it.distance - centerDistance) }
    val slope = points.sumOf { (it.distance - centerDistance) * (it.height - centerHeight) } / distanceSquares

    fun heightAt(distance: Double) = centerHeight + slope * (distance - centerDistance)
    fun residual(point: TerrainPoint) = point.height - heightAt(point.distance)
}

/** One representative per 25 horizontal metres keeps slow, densely sampled stretches from
 * dominating the satellite height trend. Only the unfinished band retains individual fixes. */
private class SatelliteHeightTrend {
    private val completed = ArrayDeque<TerrainPoint>()
    private val distances = ArrayList<Double>()
    private val heights = ArrayList<Double>()
    private var bandIndex = -1L
    private var bandAccuracy = 0.0
    private var firstDistance = 0.0
    var initialHeight = 0.0
        private set
    var threshold = 0.0
        private set

    fun reset() {
        completed.clear()
        distances.clear()
        heights.clear()
        bandIndex = -1L
        bandAccuracy = 0.0
    }

    private fun representative(): TerrainPoint {
        val middle = distances.size / 2
        val lower = (distances.size - 1) / 2
        val sortedHeights = heights.sorted()
        return TerrainPoint((distances[lower] + distances[middle]) / 2,
            (sortedHeights[lower] + sortedHeights[middle]) / 2, bandAccuracy, distances.first())
    }

    fun add(point: TerrainPoint, history: ArrayDeque<TerrainPoint>): Double? {
        val (distance, height, accuracy) = point
        if (bandIndex < 0) firstDistance = distance
        val index = ((distance - firstDistance) / 25.0).toLong()
        if (bandIndex != index && distances.isNotEmpty()) {
            completed.addLast(representative())
            distances.clear()
            heights.clear()
            bandAccuracy = 0.0
        }
        bandIndex = index
        distances.add(distance)
        heights.add(height)
        bandAccuracy = maxOf(bandAccuracy, accuracy)
        while (completed.isNotEmpty() && distance - completed.first.distance > 200.0) completed.removeFirst()
        // The long fit suppresses satellite noise. Bound it with the observed final 35 m so
        // it cannot shave off a short, clearly resolved crest. Scatter widens this interval.
        val tail = history.descendingIterator().asSequence().takeWhile { distance - it.distance <= 35.0 }.toList()
        var lower = Double.NEGATIVE_INFINITY
        var upper = Double.POSITIVE_INFINITY
        if (tail.size >= 6 && distance - tail.last().distance >= 22.0) {
            val line = HeightLine(tail)
            val scatter = tail.maxOf { abs(line.residual(it)) }
            val end = line.heightAt(distance)
            lower = end - 1.5 * scatter
            upper = end + 1.5 * scatter
            if (completed.size < 4 && scatter <= 0.35 && abs(line.slope) <= 0.35) {
                initialHeight = line.heightAt(tail.last().distance)
                threshold = noiseThreshold(tail.maxOf { it.accuracy })
                return end
            }
        }
        if (completed.size < 4) return null

        val bands = completed.toMutableList()
        // At a band boundary a single unconfirmed reading must not steer the endpoint.
        if (heights.size >= 3) bands.add(representative())
        val line = HeightLine(bands)
        val squaredError = bands.sumOf {
            val residual = line.residual(it)
            residual * residual
        }
        // With scattered bands, stay near the centre of the fit. A coherent slope can be
        // followed to the current fix and credited back to its initial baseline.
        val scatter = sqrt(squaredError / (bands.size - 2))
        val supportedSlope = sign(line.slope) * (abs(line.slope) - 2 * scatter / sqrt(line.distanceSquares)).coerceAtLeast(0.0)
        threshold = maxOf(noiseThreshold(bands.maxOf { it.accuracy }), 2.0 * scatter)
        initialHeight = line.centerHeight + supportedSlope * (bands.first().startDistance - line.centerDistance)
        val estimate = (line.centerHeight + supportedSlope * (distance - line.centerDistance)).coerceIn(lower, upper)
        // Do not extrapolate through the crest or valley against the latest observation.
        return estimate.coerceIn(minOf(height, bands.minOf { it.height }), maxOf(height, bands.maxOf { it.height }))
    }

    private fun noiseThreshold(accuracy: Double) = (accuracy * 0.65).coerceIn(3.0, 8.0)
}

/** A distance-domain slope fit and a hysteretic ascent counter. Input is one continuous moving segment. */
internal class Terrain {
    private val points = ArrayDeque<TerrainPoint>()
    private val chart = ArrayDeque<Double>()
    private val satelliteTrend = SatelliteHeightTrend()
    private var suspectHeight: TerrainPoint? = null
    private var source: String? = null
    private var extreme: Double? = null
    private var climbing = false
    private var lastTrendDistance: Double? = null
    var grade: Double? = null
        private set
    var lastResetReason: String? = null
        private set
    var ascentDecision = "baseline"
        private set
    private var snapshot = emptyList<Double>()
    private var profileChanged = false
    val profile: List<Double> get() {
        if (profileChanged) { snapshot=chart.toList(); profileChanged=false }
        return snapshot
    }
    val hasHeight get() = points.isNotEmpty()

    fun reset() {
        points.clear(); chart.clear(); snapshot=emptyList(); profileChanged=false; source=null; extreme=null; climbing=false; grade=null
        satelliteTrend.reset()
        suspectHeight=null
        lastTrendDistance=null
        lastResetReason=null
        ascentDecision="baseline"
    }

    private fun restart(kind: String, reason: String) {
        reset()
        source = kind
        lastResetReason = reason
    }

    fun push(distance: Double,height: Double,kind: String,accuracy: Double): Double {
        lastResetReason=null
        val barometric = kind.startsWith("气压")
        if(!height.isFinite() || !distance.isFinite() || (!barometric && accuracy !in 0.0..12.0)) {
            reset(); return 0.0
        }
        if(source != null && kind != source) restart(kind, "source_changed") else source=kind
        val point = TerrainPoint(distance,height,accuracy)
        val previous=points.peekLast()
        if(previous!=null) {
            val step=distance-previous.distance
            if(step in 0.0..<0.5) { ascentDecision="stationary"; return 0.0 }
            // A pressure step or vertical fix jump can masquerade as a large ascent.
            val noise=if(barometric) 4.0 else 2.0*accuracy
            val fromTrusted = abs(height-previous.height)
            val suspect = suspectHeight
            if(step<0.0 || step>100.0) restart(kind, "distance_gap")
            else if(suspect!=null && abs(height-suspect.height) < fromTrusted/2 &&
                abs(height-suspect.height) <= 0.6*(distance-suspect.distance)+noise) {
                restart(kind, "height_jump")
            } else if(fromTrusted>0.6*step+noise) {
                // One satellite spike is not a new altitude datum. Wait for corroboration.
                if(barometric) restart(kind, "height_jump") else {
                    suspectHeight=point
                    ascentDecision="height_outlier"
                    return 0.0
                }
            }
        }
        suspectHeight=null
        val coarse = !barometric && (accuracy > 8.0 || points.any { distance - it.distance <= 240.0 && it.accuracy > 8.0 })
        val window = when { barometric -> 45.0; coarse -> 240.0; else -> 130.0 }
        val minimum = when { barometric -> 12.0; coarse -> 180.0; else -> 75.0 }
        points.addLast(point)
        while(points.size>4 && distance-points.first.distance > window) points.removeFirst()
        profileChanged=true
        chart.addLast(height)
        if(chart.size>120) chart.removeFirst()
        val span = distance - points.first.distance
        // Grade is a local slope. Give precise, mutually consistent fixes a shorter
        // response than the independent trend used to accumulate metres of ascent.
        grade = when {
            coarse -> if(span >= minimum && points.size >= 4) fit(points, maxResidual=3.0) else null
            barometric -> {
                val recent=points.filter {distance-it.distance<=24.0}
                val quick=if(recent.size>=4 && distance-recent.first().distance>=minimum)
                    fit(recent,maxResidual=.25) else null
                quick ?: if(span>=23.0 && points.size>=4) fit(points) else null
            }
            else -> localSatelliteGrade(distance, span)
        }
        val trendHeight = if(barometric) height else satelliteTrend.add(point, points)
        if(trendHeight == null) {
            val previousTrend = lastTrendDistance
            if(previousTrend != null && distance - previousTrend > 100.0) {
                extreme = null
                climbing = false
                lastTrendDistance = null
                lastResetReason = "insufficient_height_coverage"
            }
            ascentDecision="awaiting_trend"
            return 0.0
        }
        if(!barometric) {
            lastTrendDistance = distance
            if(extreme==null) extreme=satelliteTrend.initialHeight
        }
        return countAscent(trendHeight, if(barometric) 2.0 else satelliteTrend.threshold)
    }

    private fun countAscent(height: Double, threshold: Double): Double {
        val edge=extreme
        ascentDecision="below_threshold"
        if(edge==null) { extreme=height; ascentDecision="baseline"; return 0.0 }
        if(climbing) {
            if(height>edge) { extreme=height; ascentDecision="accumulating"; return height-edge }
            if(height<edge-threshold) { climbing=false; extreme=height }
        } else {
            if(height<edge) extreme=height
            if(height>=edge+threshold) { climbing=true; extreme=height; ascentDecision="accumulating"; return height-edge }
        }
        return 0.0
    }

    private fun localSatelliteGrade(distance: Double, span: Double): Double? {
        fun supported(window: Double, minSpan: Double, minCount: Int, maxAccuracy: Double, maxError: Double, maxSlopeError: Double): Double? {
            val tail = points.descendingIterator().asSequence().takeWhile { distance - it.distance <= window }.toList()
            if (tail.size < minCount || distance - tail.last().distance < minSpan || tail.any { it.accuracy > maxAccuracy }) return null
            val line = HeightLine(tail)
            val errors = tail.map { abs(line.residual(it)) }
            if (errors.max() > maxError) return null
            val slopeError = sqrt(errors.sumOf { it * it } / (tail.size - 2) / line.distanceSquares)
            return (100 * line.slope).takeIf { slopeError <= maxSlopeError && abs(it) <= 45 }
        }
        // Require several independent fixes over actual ground distance. Reported
        // vertical accuracy alone does not distinguish a clean slope from urban noise.
        if (points.size >= 5 && span >= 18.0) {
            supported(38.0,18.0,5,6.0,0.50,0.014)?.let { return it }
            supported(65.0,32.0,7,8.0,0.9,0.015)?.let { return it }
        }
        return if (span >= 75.0 && points.size >= 4) fit(points) else null
    }

    private fun fit(values:Collection<TerrainPoint>,maxResidual:Double?=null):Double? {
        val line=HeightLine(values)
        if(maxResidual!=null && values.any { abs(line.residual(it))>maxResidual })return null
        return (100*line.slope).takeIf {it.isFinite() && abs(it)<=45.0}
    }
}
