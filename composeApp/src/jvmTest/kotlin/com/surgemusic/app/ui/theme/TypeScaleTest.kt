package com.surgemusic.app.ui.theme

import androidx.compose.ui.text.TextStyle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Type-scale locks for audit C6: the phone scale steps every role up from the desktop
 * scale and clears Material's 14sp handset body floor, the desktop scale keeps its
 * compact sizes, and the active selector resolves per platform (the JVM tests run on the
 * desktop target, where `isTouchPlatform()` is false). Font sizes are `sp`, so Android's
 * user font-scale multiplies both scales equally — these locks are about the scale
 * itself, not the rendered size.
 */
class TypeScaleTest {

    /** `fontSize` in sp — every role in both scales is set explicitly in sp. */
    private fun sp(style: TextStyle): Float = style.fontSize.value

    private val desktopRoles = mapOf(
        "headlineMedium" to SurgeTypography.headlineMedium,
        "titleLarge" to SurgeTypography.titleLarge,
        "titleMedium" to SurgeTypography.titleMedium,
        "titleSmall" to SurgeTypography.titleSmall,
        "bodyLarge" to SurgeTypography.bodyLarge,
        "bodyMedium" to SurgeTypography.bodyMedium,
        "bodySmall" to SurgeTypography.bodySmall,
        "labelLarge" to SurgeTypography.labelLarge,
        "labelMedium" to SurgeTypography.labelMedium,
        "labelSmall" to SurgeTypography.labelSmall,
    )

    private val phoneRoles = mapOf(
        "headlineMedium" to SurgePhoneTypography.headlineMedium,
        "titleLarge" to SurgePhoneTypography.titleLarge,
        "titleMedium" to SurgePhoneTypography.titleMedium,
        "titleSmall" to SurgePhoneTypography.titleSmall,
        "bodyLarge" to SurgePhoneTypography.bodyLarge,
        "bodyMedium" to SurgePhoneTypography.bodyMedium,
        "bodySmall" to SurgePhoneTypography.bodySmall,
        "labelLarge" to SurgePhoneTypography.labelLarge,
        "labelMedium" to SurgePhoneTypography.labelMedium,
        "labelSmall" to SurgePhoneTypography.labelSmall,
    )

    @Test
    fun phoneScaleStepsEveryRoleUp() {
        desktopRoles.forEach { (role, desktop) ->
            val phone = phoneRoles.getValue(role)
            assertTrue(
                sp(phone) > sp(desktop),
                "$role must step up on phone (desktop ${sp(desktop)}sp, phone ${sp(phone)}sp)",
            )
        }
    }

    @Test
    fun phoneBodyClearsTheMaterialHandsetFloor() {
        assertTrue(sp(SurgePhoneTypography.bodyMedium) >= 14f, "phone bodyMedium must reach Material's 14sp floor")
        assertTrue(sp(SurgePhoneTypography.bodyLarge) >= 14f, "phone bodyLarge must reach Material's 14sp floor")
        assertTrue(sp(SurgePhoneTypography.bodySmall) >= 13f, "phone bodySmall must clear 13sp")
        assertTrue(sp(SurgePhoneTypography.labelSmall) >= 12f, "phone labelSmall (mono captions) must clear 12sp")
    }

    @Test
    fun phoneScaleKeepsTheHierarchy() {
        val phone = SurgePhoneTypography
        assertTrue(sp(phone.headlineMedium) > sp(phone.titleLarge), "headlineMedium > titleLarge")
        assertTrue(sp(phone.titleLarge) > sp(phone.titleMedium), "titleLarge > titleMedium")
        assertTrue(sp(phone.titleMedium) > sp(phone.titleSmall), "titleMedium > titleSmall")
        assertTrue(sp(phone.titleSmall) >= sp(phone.bodyMedium), "titleSmall stays at/above bodyMedium")
        assertTrue(sp(phone.bodyLarge) > sp(phone.bodyMedium), "bodyLarge > bodyMedium")
        assertTrue(sp(phone.bodyMedium) > sp(phone.bodySmall), "bodyMedium > bodySmall")
    }

    @Test
    fun desktopScaleStaysCompact() {
        assertEquals(13f, sp(SurgeTypography.bodyMedium), "desktop bodyMedium stays 13sp")
        assertEquals(14f, sp(SurgeTypography.bodyLarge), "desktop bodyLarge stays 14sp")
        assertEquals(11f, sp(SurgeTypography.labelSmall), "desktop labelSmall stays 11sp")
    }

    @Test
    fun activeScaleFollowsThePlatform() {
        // The JVM tests compile against desktopMain, where isTouchPlatform() is false —
        // the desktop compact scale must be the active one here.
        assertEquals(SurgeTypography, surgeTypeScale)
    }
}
