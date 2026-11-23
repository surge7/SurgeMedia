// File-level opt-in: the runComposeUiTest harness API is experimental in Compose's test DSL.
@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package com.surgemusic.app.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Interactive-target locks for audit C4: no Surge primitive may target less than the
 * platform minimum — 48dp-class on touch (Android), the WCAG 2.5.8 24px floor on the
 * pointer-driven desktop these JVM tests run on. [SurgeTextButton] used to target only
 * its 13sp text line (~17dp), so the desktop floor is the regression that matters here;
 * the touch values live behind `isTouchPlatform()` in androidMain and are reasoned from
 * the shared constants (not device-verified).
 */
class SurgeTargetSizeTest {

    @Test
    fun surgeTextButtonMeetsTheDesktopTargetFloor() = runComposeUiTest {
        var densityScale = 1f
        setContent {
            densityScale = LocalDensity.current.density
            MaterialTheme { SurgeTextButton(text = "Retry", onClick = {}) }
        }
        awaitIdle()
        val heightDp = onNodeWithText("Retry").fetchSemanticsNode().size.height / densityScale
        assertTrue(heightDp >= 24f, "SurgeTextButton target must clear the 24dp WCAG floor (was $heightDp dp)")
    }

    @Test
    fun surgeButtonKeepsItsMinimumHeight() = runComposeUiTest {
        var densityScale = 1f
        setContent {
            densityScale = LocalDensity.current.density
            MaterialTheme { SurgeButton(text = "Download", onClick = {}) }
        }
        awaitIdle()
        val heightDp = onNodeWithText("Download").fetchSemanticsNode().size.height / densityScale
        assertTrue(heightDp >= 36f, "SurgeButton target must keep its 36dp desktop minimum (was $heightDp dp)")
    }

    @Test
    fun choiceChipMeetsTheDesktopTargetFloor() = runComposeUiTest {
        var densityScale = 1f
        setContent {
            densityScale = LocalDensity.current.density
            MaterialTheme { SurgeChoiceChip(text = "Lossless", selected = false, onClick = {}) }
        }
        awaitIdle()
        val heightDp = onNodeWithText("Lossless").fetchSemanticsNode().size.height / densityScale
        assertTrue(heightDp >= 24f, "SurgeChoiceChip target must clear the 24dp WCAG floor (was $heightDp dp)")
    }

    @Test
    fun segmentedControlMeetsTheDesktopTargetFloor() = runComposeUiTest {
        var densityScale = 1f
        setContent {
            densityScale = LocalDensity.current.density
            MaterialTheme {
                SurgeSegmentedControl(
                    options = listOf("System", "Dark"),
                    selected = "Dark",
                    onSelect = {},
                    label = { it },
                )
            }
        }
        awaitIdle()
        val heightDp = onNodeWithText("Dark").fetchSemanticsNode().size.height / densityScale
        assertTrue(heightDp >= 24f, "SurgeSegmentedControl target must clear the 24dp WCAG floor (was $heightDp dp)")
    }
}
