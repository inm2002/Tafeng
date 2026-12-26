package cn.roadmeter

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadColorsTest {
    private val themes = listOf(RoadColors(dark = false), RoadColors(dark = true))

    private fun assertReadable(label: String, text: Color, background: Color) {
        val a = text.luminance()
        val b = background.luminance()
        val contrast = (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
        assertTrue("$label contrast $contrast is below 4.5", contrast >= 4.5f)
    }

    @Test fun readingSurfacesFollowTheSelectedMode() {
        for (colors in themes) {
            val panels = mapOf("page" to colors.bg, "card" to colors.surface, "highlight" to colors.hero)
            for ((name, background) in panels) {
                val label = "$name dark=${colors.dark}"
                assertEquals(label, colors.dark, background.luminance() < colors.ink.luminance())
                assertReadable("$label primary", colors.ink, background)
                assertReadable("$label secondary", colors.muted, background)
                assertReadable("$label accent", colors.accent, background)
            }
        }
    }

    @Test fun primaryDialKeepsItsDarkFaceAboveTheDaytimeReadouts() {
        assertReadable("day grid against dial", themes.first().surface, instrument)
        assertReadable("dial reading", Color.White, instrument)
        assertReadable("dial unit", instrumentMuted, instrument)
        assertReadable("dial accent", ember, instrument)
        assertReadable("climb", ice, instrument)
    }

    @Test fun materialSurfacesAndActionsUseTheAppPalette() {
        for (colors in themes) {
            val scheme = colors.materialScheme()
            assertEquals(colors.bg, scheme.background)
            assertEquals(colors.surface, scheme.surface)
            assertEquals(colors.ink, scheme.onSurface)
            assertEquals(colors.muted, scheme.onSurfaceVariant)
            assertEquals(colors.green, scheme.primary)
            assertEquals(colors.onGreen, scheme.onPrimary)
            assertReadable("primary button", scheme.onPrimary, scheme.primary)
            assertReadable("surface variant", scheme.onSurfaceVariant, scheme.surfaceVariant)
        }
        assertReadable("start button", onFieldOrange, fieldOrange)
    }
}
