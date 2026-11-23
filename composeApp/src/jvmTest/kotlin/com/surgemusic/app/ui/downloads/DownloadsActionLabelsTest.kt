// File-level opt-in: the runComposeUiTest harness API is experimental in Compose's test DSL.
@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package com.surgemusic.app.ui.downloads

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SemanticsNodeInteractionCollection
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.surgemusic.app.downloads.NoopDownloadFilesCleaner
import com.surgemusic.app.ui.strings.LocalStrings
import com.surgemusic.app.ui.strings.RuStrings
import com.surgemusic.app.ui.theme.SurgeLightColors
import com.surgemusic.app.ui.theme.SurgePhoneTypography
import com.surgemusic.app.ui.theme.SurgeShapes
import com.surgemusic.core.downloads.DownloadManager
import com.surgemusic.core.downloads.DownloadRequest
import com.surgemusic.core.downloads.DownloadState
import com.surgemusic.core.engine.EngineEvent
import com.surgemusic.core.engine.TorrentEngine
import com.surgemusic.core.engine.TorrentFileInfo
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * Action labels never break inside a word (seen on screen in the quality pass's render
 * harness): at phone width in Russian the Downloads header used to squeeze its third
 * button into the width left over and render "Удалит / ь все / файлы". The header and the
 * card action rows must wrap as WHOLE buttons — every action label is exactly one text
 * line, laid out visibly inside the screen — and the header keeps its order: Pause all,
 * Clear history, then Delete all files last.
 *
 * The queue is a real [DownloadManager] over a scriptable engine, built before the
 * composition: something DOWNLOADING (Pause all is offered while anything is downloading)
 * at a real rate (so its status line shows a speed), PAUSED, and terminal history (so
 * Remove / Delete files exist). Every torrent reports three files with one wanted, so Add
 * files is offered on the DOWNLOADING, PAUSED and DONE cards and those action rows wrap.
 *
 * The scene is sized to the frame (392×1400 at density 1): a frame taller than its scene
 * is centred and clipped, and clipped nodes report zero bounds — which would make the
 * bounds and order assertions pass vacuously.
 */
class DownloadsActionLabelsTest {

    @Test
    fun actionLabelsAreSingleLinesAtPhoneWidthInRussian() {
        val manager = buildQueue()
        try {
            runDesktopComposeUiTest(width = WIDTH, height = HEIGHT) {
                val viewModel = DownloadsViewModel(manager, NoopDownloadFilesCleaner)
                val strings = RuStrings

                setContent {
                    MaterialTheme(
                        colorScheme = SurgeLightColors,
                        typography = SurgePhoneTypography,
                        shapes = SurgeShapes,
                    ) {
                        // Surface provisions LocalContentColor the way the shell's Scaffold does.
                        Surface {
                            CompositionLocalProvider(LocalStrings provides strings) {
                                Box(Modifier.requiredSize(WIDTH.dp, HEIGHT.dp).testTag(FRAME)) {
                                    DownloadsScreen(viewModel = viewModel, modifier = Modifier.fillMaxSize())
                                }
                            }
                        }
                    }
                }
                waitForIdle()
                val frame = onNodeWithTag(FRAME).fetchSemanticsNode().boundsInRoot
                assertTrue(frame.width > 0f && frame.height > 0f, "the frame is not laid out: $frame")

                // The header: three whole buttons, in reading order.
                val pauseAll = onNodeWithText(strings.pauseAll, useUnmergedTree = true).singleLineInside(frame)
                val clearHistory = onNodeWithText(strings.clearHistory, useUnmergedTree = true).singleLineInside(frame)
                val deleteAllFiles = onNodeWithText(strings.deleteAllFiles, useUnmergedTree = true).singleLineInside(frame)
                assertAfter(pauseAll, clearHistory, strings.pauseAll, strings.clearHistory)
                assertAfter(clearHistory, deleteAllFiles, strings.clearHistory, strings.deleteAllFiles)

                // Every card action present in this queue, each exactly as often as the queue
                // offers it — see [expectedCounts].
                for ((label, expected) in expectedCounts(strings)) {
                    val nodes = onAllNodesWithText(label, useUnmergedTree = true)
                    assertEquals(
                        expected,
                        nodes.fetchSemanticsNodes().size,
                        "unexpected number of '$label' actions in this queue",
                    )
                    nodes.singleLineInside(frame)
                }

                // And the card rows really wrap — otherwise the separator-moves-with-its-
                // button half of the fix would not be exercised: on the PAUSED card Cancel
                // sits on a later line of the action row than Resume.
                val resume = onNodeWithText(strings.resume, useUnmergedTree = true).singleLineInside(frame)
                val wrappedCancel = onAllNodesWithText(strings.cancel, useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .map { it.boundsInRoot }
                    .any { cancel ->
                        // The next line or two of the same action row: just below Resume,
                        // horizontally inside the same card.
                        cancel.top >= resume.bottom - TOLERANCE &&
                            cancel.top < resume.bottom + ADJACENT_LINES &&
                            cancel.right >= resume.left
                    }
                assertTrue(
                    wrappedCancel,
                    "expected Cancel to wrap onto a later line of the paused card's action row; Resume at $resume",
                )
            }
        } finally {
            manager.close()
        }
    }

    /**
     * How often each card action label appears in [buildQueue]'s queue. The queue has two
     * DOWNLOADING items, one PAUSED, one QUEUED and three terminal items (DONE, FAILED,
     * CANCELLED). Pause: the DOWNLOADING cards. Resume: the PAUSED card. Add files: the
     * addable states DOWNLOADING, PAUSED, DONE. Cancel: every active item (DOWNLOADING ×2,
     * PAUSED, QUEUED). Remove: every terminal card. Delete files: the DONE card.
     */
    private fun expectedCounts(strings: RuStrings): List<Pair<String, Int>> = listOf(
        strings.pause to 2,
        strings.resume to 1,
        strings.addFiles to 4,
        strings.cancel to 4,
        strings.remove to 3,
        strings.deleteFiles to 1,
    )

    /** One text line per label, visibly laid out inside [frame]; returns the label's bounds. */
    private fun SemanticsNodeInteraction.singleLineInside(frame: Rect): Rect {
        val results = mutableListOf<TextLayoutResult>()
        performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        val layout = results.single()
        val label = layout.layoutInput.text.text
        assertTrue(layout.lineCount == 1, "action label broke across ${layout.lineCount} lines: '$label'")
        val bounds = fetchSemanticsNode().boundsInRoot
        assertTrue(
            bounds.width > 0f && bounds.height > 0f,
            "action label '$label' is not visibly laid out (clipped outside the scene?): $bounds",
        )
        assertTrue(
            bounds.left >= frame.left - TOLERANCE && bounds.right <= frame.right + TOLERANCE &&
                bounds.top >= frame.top - TOLERANCE && bounds.bottom <= frame.bottom + TOLERANCE,
            "action label '$label' lies outside the screen: $bounds vs $frame",
        )
        return bounds
    }

    private fun SemanticsNodeInteractionCollection.singleLineInside(frame: Rect) {
        fetchSemanticsNodes().indices.forEach { index -> get(index).singleLineInside(frame) }
    }

    /** [second] reads after [first]: further right on the same line, or on a later line. */
    private fun assertAfter(first: Rect, second: Rect, firstName: String, secondName: String) {
        val sameLine = abs(first.center.y - second.center.y) < first.height / 2
        val after = if (sameLine) second.left >= first.right - TOLERANCE else second.top >= first.bottom - TOLERANCE
        assertTrue(after, "'$secondName' must come after '$firstName' (reading order): $second vs $first")
    }

    /**
     * A real manager over a scriptable engine, driven into the states this test renders:
     * DOWNLOADING at a real rate, PAUSED, DONE, FAILED, CANCELLED, plus one QUEUED behind
     * the concurrency limit. Every torrent is three files with only the first wanted, so
     * Add files is offered. The staging path is never touched (the fake engine ignores it;
     * finalize succeeds without I/O).
     */
    private fun buildQueue(): DownloadManager = runBlocking {
        val engine = ScriptedEngine()
        val manager = DownloadManager(
            engine = engine,
            maxConcurrent = MutableStateFlow(3),
            finalize = { _, _ -> Result.success("staged") },
        )
        // The manager subscribes to engine events from its own scope — wait for it.
        withTimeout(TIMEOUT) { engine.events.subscriptionCount.first { it >= 1 } }

        fun request(id: String, title: String) = DownloadRequest(
            id = id,
            topicId = id.hashCode().toLong(),
            title = title,
            forumName = "Рок-музыка",
            sizeBytes = TOTAL_BYTES,
        )
        suspend fun enqueue(id: String, title: String) {
            manager.enqueue(request(id, title), ByteArray(0), "/unused-staging/$id", wantedFileIndices = setOf(0))
            awaitState(manager, id, DownloadState.DOWNLOADING)
        }

        // Two active items hold two of the three slots.
        enqueue("t-down", "Артист — Очень Длинное Название Альбома Которое Не Помещается В Одну Строку (FLAC)")
        engine.events.tryEmit(EngineEvent.Progress("t-down", 391_000_000L, TOTAL_BYTES, 1_250_000L, 7))

        enqueue("t-paused", "Артист — Второй альбом (FLAC)")
        manager.pause("t-paused")
        awaitState(manager, "t-paused", DownloadState.PAUSED)

        // Terminal history (each frees its slot again).
        enqueue("t-done", "Артист — Третий альбом (FLAC)")
        engine.events.tryEmit(EngineEvent.Completed("t-done"))
        awaitState(manager, "t-done", DownloadState.DONE)

        enqueue("t-failed", "Сборник — Хиты Сезона, MP3 320 kbps")
        engine.events.tryEmit(EngineEvent.Failed("t-failed", "torrent error 28: boom"))
        awaitState(manager, "t-failed", DownloadState.FAILED)

        enqueue("t-cancelled", "Фильм — Концерт (BDRip 1080p)")
        manager.cancel("t-cancelled")
        awaitState(manager, "t-cancelled", DownloadState.CANCELLED)

        // A third active item takes the last slot, so the next one waits as QUEUED.
        enqueue("t-down-2", "Артист — Четвёртый альбом (FLAC)")
        manager.enqueue(request("t-queued", "Артист — Пятый альбом (FLAC)"), ByteArray(0), "/unused-staging/t-queued", setOf(0))
        awaitState(manager, "t-queued", DownloadState.QUEUED)
        manager
    }

    private suspend fun awaitState(manager: DownloadManager, id: String, state: DownloadState) {
        withTimeout(TIMEOUT) {
            manager.items.first { list -> list.any { it.request.id == id && it.state == state } }
        }
    }

    /** Scriptable [TorrentEngine]: tests push [EngineEvent]s; every other call is a no-op. */
    private class ScriptedEngine : TorrentEngine {
        override val events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 256)
        override fun parseFiles(torrentBytes: ByteArray): List<TorrentFileInfo> = FILES
        override fun start(id: String, torrentBytes: ByteArray, targetDir: String, wantedFiles: Set<Int>) = Unit
        override fun pause(id: String) = Unit
        override fun resume(id: String) = Unit
        override fun cancel(id: String) = Unit
        override fun setWantedFiles(id: String, wantedFiles: Set<Int>) = Unit
        override fun listenPort(): Int = 0
        override fun close() = Unit
    }

    private companion object {
        /** Scene and frame size in px — density is 1 in the offscreen scene, so px == dp. */
        const val WIDTH = 392
        const val HEIGHT = 1400
        const val FRAME = "frame"
        const val TOLERANCE = 0.5f

        /** How far below Resume a wrapped Cancel may sit and still be the same action row. */
        const val ADJACENT_LINES = 60f
        const val TOTAL_BYTES = 870_000_000L
        val TIMEOUT = 5.seconds

        /** A three-file album: with only file 0 wanted, "Add files" is offered. */
        val FILES = (0..2).map { TorrentFileInfo(index = it, path = "0$it.flac", sizeBytes = TOTAL_BYTES / 3) }
    }
}
