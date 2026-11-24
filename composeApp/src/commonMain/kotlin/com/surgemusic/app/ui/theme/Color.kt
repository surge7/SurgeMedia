package com.surgemusic.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/**
 * Surge Media dual palette. The dark scheme keeps the electric-cyan brand accent on a deep
 * space-navy stage; the light scheme is its daytime twin — same hue family, deepened to stay
 * legible on paper-white surfaces. Kind accents: cyan = audio, violet = books,
 * amber = video/movies (the cinema hue), rose = errors.
 *
 * Text pairs must clear WCAG AA (4.5:1) and control boundaries 3:1 — ContrastTest computes
 * the ratios so the palette cannot regress.
 */

// --- Dark scheme -----------------------------------------------------------

val SurgeBackground = Color(0xFF0B0E17)
val SurgeSurface = Color(0xFF131929)
val SurgeSurfaceAlt = Color(0xFF1B2338)
val SurgeText = Color(0xFFE9EEFB)
val SurgeTextDim = Color(0xFF97A3C4)
val SurgeCyan = Color(0xFF00E5FF)
val OnSurgeCyan = Color(0xFF031318)
val SurgeViolet = Color(0xFF8E7BFF)
val OnSurgeViolet = Color(0xFF14102B)
val SurgeAmber = Color(0xFFFFC53D)
val OnSurgeAmber = Color(0xFF231A03)

val SurgeDarkColors = darkColorScheme(
    primary = SurgeCyan,
    onPrimary = OnSurgeCyan,
    primaryContainer = Color(0xFF0B3038),
    onPrimaryContainer = Color(0xFF7FF4FF),
    secondary = SurgeViolet,
    onSecondary = OnSurgeViolet,
    secondaryContainer = Color(0xFF2A2350),
    onSecondaryContainer = Color(0xFFCFC5FF),
    tertiary = SurgeAmber,
    onTertiary = OnSurgeAmber,
    tertiaryContainer = Color(0xFF443505),
    onTertiaryContainer = Color(0xFFFFE08A),
    error = Color(0xFFFF5C7A),
    onError = Color(0xFF2B0710),
    errorContainer = Color(0xFF4A1120),
    onErrorContainer = Color(0xFFFFD3DC),
    background = SurgeBackground,
    onBackground = SurgeText,
    surface = SurgeSurface,
    onSurface = SurgeText,
    surfaceVariant = SurgeSurfaceAlt,
    onSurfaceVariant = SurgeTextDim,
    outline = Color(0xFF2A3352),
    outlineVariant = Color(0xFF1E2742),
    inverseSurface = SurgeText,
    inverseOnSurface = SurgeSurface,
    inversePrimary = Color(0xFF006E88), // mirrors the light scheme's primary
    // Container roles: a navy tonal ramp stepping up from the surface, so dialogs, menus
    // and sheets read as the app's navy instead of Material's baseline purple-grey.
    surfaceDim = Color(0xFF0E1220),
    surfaceBright = Color(0xFF3A4569),
    surfaceContainerLowest = Color(0xFF090C14),
    surfaceContainerLow = Color(0xFF171E31),
    surfaceContainer = Color(0xFF1C2439),
    surfaceContainerHigh = Color(0xFF232D4A), // dialog container
    surfaceContainerHighest = Color(0xFF2B3559),
    // Neutral surface tint: elevation overlays blend toward the base surface navy instead
    // of casting the saturated brand cyan over tonally-elevated containers.
    surfaceTint = SurgeSurface,
    scrim = Color(0xFF05070D),
)

// --- Light scheme ----------------------------------------------------------

/**
 * The light scheme's deepened accent (daytime twin of [SurgeCyan], darkened for WCAG AA
 * on paper-white): declared once because two roles share it — the scheme `primary` and
 * the `surfaceTint` — so a future accent change cannot leave the tint silently stale.
 */
val SurgeCyanDeep = Color(0xFF006E88)

val SurgeLightColors = lightColorScheme(
    // Primary/tertiary are darkened past the light-scheme hue so every text pair clears
    // WCAG AA 4.5:1 on surface and background, including over the primary's own 12% wash
    // wherever the button sits (panels and screen background) — see ContrastTest.
    primary = SurgeCyanDeep,
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFC9F3FC),
    onPrimaryContainer = Color(0xFF00495A),
    secondary = Color(0xFF5D4FD6),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE4DFFF),
    onSecondaryContainer = Color(0xFF1E1550),
    tertiary = Color(0xFF9C6100),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFE9B8),
    onTertiaryContainer = Color(0xFF3A2600),
    error = Color(0xFFC0334F),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDADF),
    onErrorContainer = Color(0xFF53001A),
    background = Color(0xFFF5F7FC),
    onBackground = Color(0xFF12182A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF12182A),
    surfaceVariant = Color(0xFFE7EBF6),
    onSurfaceVariant = Color(0xFF55618A),
    outline = Color(0xFFC3CCE4),
    outlineVariant = Color(0xFFDDE3F2),
    inverseSurface = Color(0xFF12182A),
    inverseOnSurface = Color(0xFFF5F7FC),
    inversePrimary = SurgeCyan,
    // Container roles: a navy-family tonal ramp stepping down from the surface, so dialogs,
    // menus and sheets read as the app's paper-navy instead of Material's baseline purple-grey.
    surfaceDim = Color(0xFFDCE2F0),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF5F7FC),
    surfaceContainer = Color(0xFFF0F3FA),
    surfaceContainerHigh = Color(0xFFEAEEF7), // dialog container
    surfaceContainerHighest = Color(0xFFE7EBF6),
    // Baseline default (primary) kept, now spelled out: the deepened accent tints tonal
    // elevation without going grey.
    surfaceTint = SurgeCyanDeep,
    scrim = Color(0xFF05070D),
)

// --- Control boundary --------------------------------------------------------

/**
 * Borders for controls whose outline is their sole visible boundary — the text field at
 * rest, the unchecked checkbox, the progress track, the unchecked switch, the slider's
 * unfilled track. Decorative panel borders stay on the schemes' faint `outline`. Both
 * tokens clear WCAG 3:1 against their scheme's surface and background; locked by
 * ContrastTest.
 */
val SurgeControlBorderDark = Color(0xFF5A6A96)
val SurgeControlBorderLight = Color(0xFF7C88AC)

/**
 * Stronger control-boundary border for the active scheme: dark-navy backgrounds get
 * [SurgeControlBorderDark], light ones [SurgeControlBorderLight].
 */
val ColorScheme.surgeControlBorder: Color
    get() = if (background.luminance() < 0.5f) SurgeControlBorderDark else SurgeControlBorderLight
