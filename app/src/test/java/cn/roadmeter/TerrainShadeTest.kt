package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class TerrainShadeTest {
    private fun pixel(height:Int):Int {
        val value=32768+height
        return 0xff000000.toInt() or ((value shr 8) shl 16) or ((value and 255) shl 8)
    }
    @Test fun levelGroundAndVoidsRemainTransparent() {
        val heights=IntArray(9){pixel(90)}
        heights[0]=0
        assertTrue(hillshade(heights,3,30.0).all { it ushr 24 == 0 })
    }
    @Test fun opposingSlopesHaveDistinctIllumination() {
        val east=IntArray(9){pixel(20 * (it%3))}
        val west=IntArray(9){pixel(20 * (2-it%3))}
        val lit=hillshade(east,3,30.0)[4]
        val shaded=hillshade(west,3,30.0)[4]
        assertTrue(lit ushr 24 > 0 && shaded ushr 24 > 0)
        assertTrue((lit and 0xffffff) != (shaded and 0xffffff))
    }
}
