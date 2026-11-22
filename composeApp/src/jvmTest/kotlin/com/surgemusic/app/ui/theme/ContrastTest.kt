package com.surgemusic.app.ui.theme

import androidx.compose.ui.graphics.Color
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * WCAG 2.x contrast lock on the Surge palette (quality-pass finding C1): every text pair
 * from the audit table must stay at 4.5:1 and the control-boundary tokens at 3:1, so a
 * palette edit cannot silently regress accessibility. Ratios are computed exactly as in
 * the audit — WCAG relative luminance, and the default [SurgeButton] pair over a 12%
 * primary wash composited in gamma space, matching `primary.copy(alpha = 0.12f)` rendering.
 */
class ContrastTest {

    // --- WCAG 2.x math ----------------------------------------------------------

    /** Relative luminance per WCAG 2.x; channels come from [Color]'s sRGB floats. */
    private fun luminance(color: Color): Double {
        fun channel(c: Float): Double {
            val v = c.toDouble()
            return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
    }

    /** Contrast ratio between [a] and [b], ordered so the lighter luminance leads. */
    private fun ratio(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    /** Gamma-space alpha composite — what `color.copy(alpha).background()` draws over [base]. */
    private fun wash(foreground: Color, base: Color, alpha: Float = 0.12f): Color = Color(
        red = foreground.red * alpha + base.red * (1 - alpha),
        green = foreground.green * alpha + base.green * (1 - alpha),
        blue = foreground.blue * alpha + base.blue * (1 - alpha),
        alpha = 1f,
    )

    private fun assertAtLeast(actual: Double, minimum: Double, pair: String) {
        // Format the number separately: pair labels contain literal '%' (e.g. "12% wash").
        assertTrue(actual >= minimum, "$pair must be at least $minimum:1 (was " + "%.2f".format(actual) + ":1)")
    }

    // --- Light scheme (C1) --------------------------------------------------------

    @Test
    fun lightPrimaryTextPairsMeetAA() {
        val light = SurgeLightColors
        assertAtLeast(ratio(light.primary, light.surface), 4.5, "Light primary on surface")
        assertAtLeast(ratio(light.primary, light.background), 4.5, "Light primary on background")
        // Default SurgeButton draws its label over a 12% primary wash; buttons sit both on
        // surface panels and directly on the screen background, so cover both canvases.
        assertAtLeast(
            ratio(light.primary, wash(light.primary, light.surface)),
            4.5,
            "Light primary on its 12% wash over surface (default SurgeButton)",
        )
        assertAtLeast(
            ratio(light.primary, wash(light.primary, light.background)),
            4.5,
            "Light primary on its 12% wash over background (default SurgeButton)",
        )
        assertAtLeast(
            ratio(light.onPrimary, light.primary),
            4.5,
            "Light onPrimary on primary (emphasis SurgeButton)",
        )
    }

    @Test
    fun lightTertiaryTextPairsMeetAA() {
        val light = SurgeLightColors
        assertAtLeast(ratio(light.tertiary, light.surface), 4.5, "Light tertiary on surface (video/Done chips)")
        assertAtLeast(ratio(light.tertiary, light.background), 4.5, "Light tertiary on background")
    }

    @Test
    fun controlBoundariesMeetThreeToOne() {
        val light = SurgeLightColors
        val dark = SurgeDarkColors
        assertAtLeast(ratio(SurgeControlBorderLight, light.surface), 3.0, "Light control boundary on surface")
        assertAtLeast(ratio(SurgeControlBorderLight, light.background), 3.0, "Light control boundary on background")
        assertAtLeast(ratio(SurgeControlBorderDark, dark.surface), 3.0, "Dark control boundary on surface")
        assertAtLeast(ratio(SurgeControlBorderDark, dark.background), 3.0, "Dark control boundary on background")
    }

    @Test
    fun controlBorderTokenFollowsSchemeDarkness() {
        assertEquals(SurgeControlBorderDark, SurgeDarkColors.surgeControlBorder)
        assertEquals(SurgeControlBorderLight, SurgeLightColors.surgeControlBorder)
    }

    // --- Dark scheme regression guard (untouched by C1, must keep passing) -------

    @Test
    fun darkTextPairsMeetAA() {
        val dark = SurgeDarkColors
        assertAtLeast(ratio(dark.primary, dark.surface), 4.5, "Dark primary on surface")
        assertAtLeast(ratio(dark.primary, dark.background), 4.5, "Dark primary on background")
        assertAtLeast(ratio(dark.primary, wash(dark.primary, dark.surface)), 4.5, "Dark primary on its 12% wash")
        assertAtLeast(ratio(dark.secondary, dark.surface), 4.5, "Dark secondary on surface")
        assertAtLeast(ratio(dark.tertiary, dark.surface), 4.5, "Dark tertiary on surface")
        assertAtLeast(ratio(dark.onSurface, dark.surface), 4.5, "Dark onSurface on surface")
        assertAtLeast(ratio(dark.onSurfaceVariant, dark.surface), 4.5, "Dark onSurfaceVariant on surface")
        assertAtLeast(ratio(dark.onPrimary, dark.primary), 4.5, "Dark onPrimary on primary")
        assertAtLeast(ratio(dark.onSecondary, dark.secondary), 4.5, "Dark onSecondary on secondary")
        assertAtLeast(ratio(dark.onTertiary, dark.tertiary), 4.5, "Dark onTertiary on tertiary")
        assertAtLeast(ratio(dark.error, dark.surface), 4.5, "Dark error on surface")
    }
}
