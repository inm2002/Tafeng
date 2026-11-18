package cn.roadmeter

import java.util.ArrayDeque
import kotlin.math.abs

/** A distance-domain slope fit and a hysteretic ascent counter. Input is one continuous moving segment. */
internal class Terrain {
    private data class Point(val distance: Double,val height: Double)
    private val points = ArrayDeque<Point>()
    private val chart = ArrayDeque<Double>()
    private var source: String? = null
    private var extreme: Double? = null
    private var climbing = false
    var grade: Double? = null
        private set
    private var snapshot = emptyList<Double>()
    private var profileChanged = false
    val profile: List<Double> get() {
        if (profileChanged) { snapshot=chart.toList(); profileChanged=false }
        return snapshot
    }
    fun reset() {
        points.clear(); chart.clear(); snapshot=emptyList(); profileChanged=false; source=null; extreme=null; climbing=false; grade=null
    }
    fun push(distance: Double,height: Double,kind: String,accuracy: Double): Double {
        val barometric = kind.startsWith("气压")
        if(!height.isFinite() || !distance.isFinite() || (!barometric && accuracy !in 0.0..8.0)) {
            reset(); return 0.0
        }
        if(kind != source) { reset(); source=kind }
        val previous=points.peekLast()
        if(previous!=null) {
            val step=distance-previous.distance
            if(step<0.5) return 0.0
            // A pressure step or vertical fix jump can masquerade as a large ascent.
            val noise=if(barometric) 4.0 else 2.0*accuracy
            if(abs(height-previous.height)>0.6*step+noise) { reset(); source=kind }
        }
        val window = if(barometric) 45.0 else 130.0
        val minimum = if(barometric) 23.0 else 75.0
        points.addLast(Point(distance,height))
        while(points.size>4 && distance-points.first.distance > window) points.removeFirst()
        profileChanged=true
        chart.addLast(height)
        if(chart.size>120) chart.removeFirst()
        val span = distance - points.first.distance
        // Least squares lowers single-fix noise and supports non-uniform spacing at junctions.
        if(span >= minimum && points.size>=4 && (barometric || accuracy <= 8.0)) {
            val x0 = points.map { it.distance }.average()
            val y0 = points.map { it.height }.average()
            val xx = points.sumOf { (it.distance-x0)*(it.distance-x0) }
            val xy = points.sumOf { (it.distance-x0)*(it.height-y0) }
            val estimate = if(xx>0.0) 100.0*xy/xx else Double.NaN
            grade = estimate.takeIf { it.isFinite() && abs(it)<=45.0 }
        } else grade = null
        val threshold = if(barometric) 2.0 else (1.8*accuracy).coerceIn(5.0,16.0)
        val edge=extreme
        if(edge==null) { extreme=height; return 0.0 }
        if(climbing) {
            if(height>edge) { extreme=height; return height-edge }
            if(height<edge-threshold) { climbing=false; extreme=height }
        } else {
            if(height<edge) extreme=height
            if(height>=edge+threshold) { climbing=true; extreme=height; return height-edge }
        }
        return 0.0
    }
}