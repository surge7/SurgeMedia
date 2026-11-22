package com.surgemusic.app.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.surgemusic.app.isTouchPlatform

/**
 * Surge type scale — compact, macOS-friendly sizes with near-zero tracking. Body text is
 * the platform sans; only [SurgeTypography.labelSmall] (status chips, technical captions)
 * keeps the mono family as a design accent.
 *
 * Audit C6: the compact scale is a *desktop* scale — 13sp body is below Material's 14sp
 * handset floor. Touch platforms therefore get [SurgePhoneTypography], which steps every
 * role up 1–2sp so the body clears the floor while weights, tracking and the mono accent
 * stay identical; pointer-driven desktops keep the dense scale. Sizes are `sp`, so the
 * user's Android font-scale multiplies both scales equally.
 */
val SurgeTypography = Typography(
    headlineMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 24.sp),
    titleLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 17.sp, letterSpacing = 0.01.em),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 15.sp, letterSpacing = 0.01.em),
    titleSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 13.sp),
    bodyLarge = TextStyle(fontWeight = FontWeight.Normal, fontSize = 14.sp),
    bodyMedium = TextStyle(fontWeight = FontWeight.Normal, fontSize = 13.sp),
    bodySmall = TextStyle(fontWeight = FontWeight.Normal, fontSize = 12.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.Medium, fontSize = 13.sp, letterSpacing = 0.01.em),
    labelMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 12.sp),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        letterSpacing = 0.02.em,
    ),
)

/**
 * Phone variant of [SurgeTypography]: every role bumped 1–2sp so `bodyMedium` — the workhorse
 * body style — reaches Material's 14sp handset floor (bodyLarge 15, bodySmall 13) and no
 * role collapses into the one above it (weight still separates titleSmall 14 from bodyMedium 14).
 */
val SurgePhoneTypography = Typography(
    headlineMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 26.sp),
    titleLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 18.sp, letterSpacing = 0.01.em),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, letterSpacing = 0.01.em),
    titleSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 14.sp),
    bodyLarge = TextStyle(fontWeight = FontWeight.Normal, fontSize = 15.sp),
    bodyMedium = TextStyle(fontWeight = FontWeight.Normal, fontSize = 14.sp),
    bodySmall = TextStyle(fontWeight = FontWeight.Normal, fontSize = 13.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.Medium, fontSize = 14.sp, letterSpacing = 0.01.em),
    labelMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 13.sp),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        letterSpacing = 0.02.em,
    ),
)

/** The active scale: the phone bump on touch platforms, the compact desktop scale elsewhere. */
val surgeTypeScale: Typography
    get() = if (isTouchPlatform()) SurgePhoneTypography else SurgeTypography
