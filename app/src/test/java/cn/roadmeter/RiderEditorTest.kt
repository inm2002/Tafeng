package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class RiderEditorTest {
    @Test fun decimalSeparatorsKeepTheFractionWithoutRounding() {
        assertEquals("67.55",normalizedRiderInput("67,55"))
        assertEquals("67.55",normalizedRiderInput("67，55"))
        assertEquals("0.004",normalizedRiderInput(" 0．004 "))
        for(input in listOf("1.2.3","-10","70 kg","123456789"))assertNull(normalizedRiderInput(input))
    }

    @Test fun totalNeedsTwoValidWeights() {
        assertEquals(76.35,riderDraftMass("67.55","8.8")!!,1e-6)
        assertEquals(28.0,riderDraftMass("25","3")!!,1e-6)
        assertNull(riderDraftMass("","10"))
        assertNull(riderDraftMass("80","90"))
        assertNull(riderDraftMass("NaN","10"))
    }
}
