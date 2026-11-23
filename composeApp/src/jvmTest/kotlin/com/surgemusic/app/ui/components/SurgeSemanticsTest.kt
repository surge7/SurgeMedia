// File-level opt-in: the runComposeUiTest harness API is experimental in Compose's test DSL.
@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package com.surgemusic.app.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import com.surgemusic.app.ui.strings.EnStrings
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Semantics assertions for the Surge primitives (audit C2): screen-reader roles, the
 * segmented control's selected state, and the polite live regions that announce the
 * snackbar and the tap-to-dismiss result banner when they appear. Rendered via the
 * Compose UI test harness (`compose.uiTest`) on the desktop JVM target.
 */
class SurgeSemanticsTest {

    @Test
    fun surgeButtonExposesButtonRole() = runComposeUiTest {
        setContent { MaterialTheme { SurgeButton(text = "Download", onClick = {}) } }
        awaitIdle()
        assertEquals(
            Role.Button,
            onNodeWithText("Download").fetchSemanticsNode().config[SemanticsProperties.Role],
        )
    }

    @Test
    fun surgeTextButtonExposesButtonRole() = runComposeUiTest {
        setContent { MaterialTheme { SurgeTextButton(text = "Cancel", onClick = {}) } }
        awaitIdle()
        assertEquals(
            Role.Button,
            onNodeWithText("Cancel").fetchSemanticsNode().config[SemanticsProperties.Role],
        )
    }

    @Test
    fun segmentedControlMarksTheSelectedSegment() = runComposeUiTest {
        setContent {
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
        val selectedNode = onNodeWithText("Dark").fetchSemanticsNode()
        assertEquals(Role.RadioButton, selectedNode.config[SemanticsProperties.Role])
        assertEquals(true, selectedNode.config[SemanticsProperties.Selected])
        assertEquals(false, onNodeWithText("System").fetchSemanticsNode().config[SemanticsProperties.Selected])
    }

    @Test
    fun choiceChipExposesRadioRoleAndTheSelectedState() = runComposeUiTest {
        setContent {
            MaterialTheme {
                Row {
                    SurgeChoiceChip(text = "All", selected = true, onClick = {})
                    SurgeChoiceChip(text = "Audio", selected = false, onClick = {})
                }
            }
        }
        awaitIdle()
        val selectedChip = onNodeWithText("All").fetchSemanticsNode()
        assertEquals(Role.RadioButton, selectedChip.config[SemanticsProperties.Role])
        assertEquals(true, selectedChip.config[SemanticsProperties.Selected])
        assertEquals(false, onNodeWithText("Audio").fetchSemanticsNode().config[SemanticsProperties.Selected])
    }

    @Test
    fun snackbarAnnouncesItsMessageAndItsActionIsAButton() = runComposeUiTest {
        setContent {
            MaterialTheme {
                val hostState = remember { SnackbarHostState() }
                LaunchedEffect(Unit) { hostState.showSnackbar(message = "Saved", actionLabel = "Undo") }
                SurgeSnackbarHost(hostState = hostState)
            }
        }
        awaitIdle()
        // The surge host draws its own content, bypassing M3's snackbar — whose message is
        // a polite live region by default — so the announcement is restored on the message.
        assertEquals(
            LiveRegionMode.Polite,
            onNodeWithText("Saved").fetchSemanticsNode().config[SemanticsProperties.LiveRegion],
        )
        assertEquals(
            Role.Button,
            onNodeWithText("Undo").fetchSemanticsNode().config[SemanticsProperties.Role],
        )
    }

    @Test
    fun resultBannerAnnouncesWhenItAppearsAndNamesTheDismissGesture() = runComposeUiTest {
        setContent { MaterialTheme { SurgeResultBanner(text = "Deleted 2 files", onDismiss = {}) } }
        awaitIdle()
        val banner = onNodeWithText("Deleted 2 files").fetchSemanticsNode()
        assertEquals(Role.Button, banner.config[SemanticsProperties.Role])
        assertEquals(LiveRegionMode.Polite, banner.config[SemanticsProperties.LiveRegion])
        assertEquals(EnStrings.bannerDismissHint, banner.config[SemanticsProperties.StateDescription])
    }
}
