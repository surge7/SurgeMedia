// File-level opt-in: the runComposeUiTest harness API is experimental in Compose's test DSL.
@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package com.surgemusic.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotMutableState
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import com.surgemusic.core.model.SearchResultRow
import java.io.Serializable
import kotlin.test.Test

/**
 * The shell's saveable navigation state (quality pass D1): the tab and the details
 * selection are declared with [rememberSaveable] exactly as `App` declares them, so a
 * save → restore round trip through a saveable state registry — what an Android activity
 * recreation does with the instance state — brings them back.
 *
 * What this test can and cannot cover: it exercises the real registry mechanics and the
 * real [SearchResultRowSaver] on the desktop JVM (registry performSave → fresh registry
 * → consumeRestored), with a Bundle-mimicking `canBeSaved` so a value the Android Bundle
 * would reject fails here instead of at rotation. It cannot relaunch an activity — the
 * actual recreate-with-instance-state loop is Android instrumentation territory, outside
 * runComposeUiTest's reach.
 */
class AppShellStateTest {

    /**
     * Android Bundle-mimicking canBeSaved: `rememberSaveable`'s state overload registers
     * the WRAPPER `MutableState` (the flattened payload rides inside it), and the Bundle
     * registry's verdict is recursive into `.value` — so only a state whose payload is
     * Serializable (every primitive box, String, ArrayList, enum) passes. A non-serializable
     * payload (e.g. the naive autoSaver on the plain [SearchResultRow] data class) fails
     * the round trip here — exactly why the flattened [SearchResultRowSaver] exists.
     */
    private val bundleLikeCanBeSaved: (Any) -> Boolean = { value ->
        value is SnapshotMutableState<*> && (value.value == null || value.value is Serializable)
    }

    /** Navigation changes the probe should apply — one-shot, nulled by [Probe.onConsumed]. */
    private enum class Command { OpenDownloads, OpenRow, CloseRow }

    @Test
    fun navigationStateSurvivesARecreationRoundTrip() = runComposeUiTest {
        val command = mutableStateOf<Command?>(null)
        val consumed = { command.value = null }
        // The saveable registry swaps between the two compositions; reading it inside the
        // (single, shared) content lambda keeps the composition tree — and so the auto
        // positional keys rememberSaveable registers under — identical across the recreate,
        // like a real activity recreation, which composes the same tree twice.
        val registry = mutableStateOf(SaveableStateRegistry(null, bundleLikeCanBeSaved))
        val content: @Composable () -> Unit = {
            CompositionLocalProvider(LocalSaveableStateRegistry provides registry.value) {
                Probe(command.value, consumed)
            }
        }

        // Composition 1: the just-started activity — nothing restored.
        setContent(content)
        awaitIdle()

        // Navigate: switch to the Downloads tab and open a details row. Commands are
        // one-shot — the probe nulls them once applied — so the recreated composition
        // below cannot re-apply them and mask a failed restore.
        command.value = Command.OpenDownloads
        awaitIdle()
        command.value = Command.OpenRow
        awaitIdle()
        onNodeWithText("tab=Downloads").assertExists()
        onNodeWithText("row=${SampleRow.topicId}").assertExists()

        // The save the OS performs from the stopping activity's registry before recreation.
        val saved = registry.value.performSave()

        // Composition 2: recreate with a fresh registry holding the saved state — the new
        // composition starts empty and consumes the saved state through the same keys.
        registry.value = SaveableStateRegistry(saved, bundleLikeCanBeSaved)
        setContent(content)
        awaitIdle()

        onNodeWithText("tab=Downloads").assertExists()
        onNodeWithText("row=${SampleRow.topicId}").assertExists()
    }

    @Test
    fun closedDetailsRoundTripsAsAnEmptySelection() = runComposeUiTest {
        val command = mutableStateOf<Command?>(null)
        val consumed = { command.value = null }
        val registry = mutableStateOf(SaveableStateRegistry(null, bundleLikeCanBeSaved))
        val content: @Composable () -> Unit = {
            CompositionLocalProvider(LocalSaveableStateRegistry provides registry.value) {
                Probe(command.value, consumed)
            }
        }

        setContent(content)
        awaitIdle()

        // Open a row, close it again, then save: the saver's null path — saving nothing —
        // must restore as the initial empty selection, not crash the registry round trip.
        command.value = Command.OpenRow
        awaitIdle()
        onNodeWithText("row=${SampleRow.topicId}").assertExists()
        command.value = Command.CloseRow
        awaitIdle()
        onNodeWithText("row=none").assertExists()

        val saved = registry.value.performSave()

        registry.value = SaveableStateRegistry(saved, bundleLikeCanBeSaved)
        setContent(content)
        awaitIdle()

        onNodeWithText("tab=Search").assertExists()
        onNodeWithText("row=none").assertExists()
    }

    /**
     * The shell's two saveable state lines, verbatim from `App` (quality pass D1), with
     * the state echoed as text and driven by one-shot [command]s — the smallest
     * composition that exercises the real declarations and the real saver.
     */
    @Composable
    private fun Probe(command: Command?, onConsumed: () -> Unit) {
        var currentTab by rememberSaveable { mutableStateOf(AppTab.Search) }
        var selectedRow by rememberSaveable(stateSaver = SearchResultRowSaver) {
            mutableStateOf<SearchResultRow?>(null)
        }
        LaunchedEffect(command) {
            when (command) {
                Command.OpenDownloads -> currentTab = AppTab.Downloads
                Command.OpenRow -> selectedRow = SampleRow
                Command.CloseRow -> selectedRow = null
                null -> {}
            }
            if (command != null) onConsumed()
        }
        MaterialTheme {
            Text("tab=" + currentTab.name)
            Text("row=" + (selectedRow?.topicId?.toString() ?: "none"))
        }
    }

    private companion object {
        /** A realistic row: all eight fields populated, long/int/string mix. */
        val SampleRow = SearchResultRow(
            topicId = 4242L,
            title = "Some torrent",
            forumId = 7L,
            forumName = "Music",
            sizeBytes = 12_345_678L,
            seeds = 11,
            leechs = 3,
            dateText = "2026-11-22",
        )
    }
}
