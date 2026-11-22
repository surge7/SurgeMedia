package com.surgemusic.app.ui.details

import com.surgemusic.core.downloads.PreparedTorrent
import com.surgemusic.core.engine.TorrentFileInfo
import com.surgemusic.core.model.SearchResultRow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

/**
 * The [DownloadFlowViewModel] behaviours that motivated pulling the download flow out of
 * `App` (quality pass D2): a late prepare/start result is ignored once the selection
 * changed, the sticky retry re-runs the captured attempt (and is dropped after the
 * selection changed), and a multi-file torrent parks in the chooser instead of starting
 * directly. Runs against fakes on a shared test dispatcher, like the other view models
 * run against fakes on injected seams.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DownloadFlowViewModelTest {

    /**
     * One scheduler shared by runTest and the holder (injected as [DownloadFlowViewModel]'s
     * main dispatcher — the compose-desktop test classpath ships a competing
     * Dispatchers.Main factory, so Dispatchers.setMain is unreliable here), so
     * [advanceUntilIdle] drives both the holder's operations and the event collector.
     */
    private val dispatcher = StandardTestDispatcher()

    /** Collected [DownloadFlowEvent]s plus the collector job — cancel it before the test ends. */
    private class EventRecorder(val events: MutableList<DownloadFlowEvent>, val collector: Job)

    /**
     * Subscribes to [flow]'s events from the start, so no emission is missed. The collector
     * is a plain test-scope child (runTest waits for children, so the test must cancel it
     * before returning).
     */
    private fun TestScope.recordEvents(flow: DownloadFlowViewModel): EventRecorder {
        val received = mutableListOf<DownloadFlowEvent>()
        val collector = launch {
            flow.events.collect { received += it }
        }
        return EventRecorder(received, collector)
    }

    @Test
    fun singleFileTorrentStartsDirectly() = runTest(dispatcher) {
        val started = mutableListOf<Pair<Long, Set<Int>>>()
        val flow = DownloadFlowViewModel(
            prepareFn = { Result.success(prepared(0)) },
            startFn = { row, _, wanted -> started += row.topicId to wanted; Result.success(Unit) },
            mainDispatcher = dispatcher,
        )
        val recorder = recordEvents(flow)

        flow.showTopic(1L)
        flow.prepare(row(1L))
        advanceUntilIdle()
        recorder.collector.cancel()

        assertEquals(listOf(1L to setOf(0)), started)
        assertFalse(flow.downloading.value)
        assertTrue(flow.added.value)
        assertNull(flow.error.value)
        assertNull(flow.pendingSelection.value)
        assertEquals(listOf<DownloadFlowEvent>(DownloadFlowEvent.Added), recorder.events)
    }

    @Test
    fun multiFileTorrentParksInChooserUntilSelection() = runTest(dispatcher) {
        val started = mutableListOf<Pair<Long, Set<Int>>>()
        val flow = DownloadFlowViewModel(
            prepareFn = { Result.success(prepared(0, 1, 2)) },
            startFn = { row, _, wanted -> started += row.topicId to wanted; Result.success(Unit) },
            mainDispatcher = dispatcher,
        )
        val recorder = recordEvents(flow)

        flow.showTopic(4L)
        flow.prepare(row(4L))
        advanceUntilIdle()

        // Chooser is up (pane back to idle); nothing enqueued yet.
        assertEquals(4L, flow.pendingSelection.value?.row?.topicId)
        assertTrue(started.isEmpty())
        assertFalse(flow.downloading.value)
        assertEquals(emptyList<DownloadFlowEvent>(), recorder.events)

        // Dismiss: the parked torrent is dropped, nothing starts.
        flow.dismissSelection()
        assertNull(flow.pendingSelection.value)
        assertTrue(started.isEmpty())

        // Re-prepare, confirm a partial selection: start runs with exactly the wanted set.
        flow.prepare(row(4L))
        advanceUntilIdle()
        flow.confirmSelection(setOf(1, 2))
        advanceUntilIdle()
        recorder.collector.cancel()

        assertEquals(listOf(4L to setOf(1, 2)), started)
        assertTrue(flow.added.value)
        assertEquals(listOf<DownloadFlowEvent>(DownloadFlowEvent.Added), recorder.events)
    }

    @Test
    fun latePrepareResultIsDroppedAfterSelectionChanged() = runTest(dispatcher) {
        val gate = CompletableDeferred<Result<PreparedTorrent>>()
        val flow = DownloadFlowViewModel(
            prepareFn = { gate.await() },
            startFn = { _, _, _ -> Result.success(Unit) },
            mainDispatcher = dispatcher,
        )
        val recorder = recordEvents(flow)

        flow.showTopic(1L)
        flow.prepare(row(1L))
        advanceUntilIdle()
        assertTrue(flow.downloading.value) // in flight

        // The user moves on while the prepare is in flight; the pane resets.
        flow.showTopic(2L)
        assertFalse(flow.downloading.value)

        // The stale prepare completes — multi-file, so an unguarded completion would open
        // the chooser over the NEW row. The guard drops it instead.
        gate.complete(Result.success(prepared(0, 1)))
        advanceUntilIdle()
        recorder.collector.cancel()

        assertNull(flow.pendingSelection.value)
        assertFalse(flow.downloading.value)
        assertFalse(flow.added.value)
        assertNull(flow.error.value)
        assertEquals(emptyList<DownloadFlowEvent>(), recorder.events)
    }

    @Test
    fun lateStartResultIsDroppedAfterSelectionChanged() = runTest(dispatcher) {
        val gate = CompletableDeferred<Result<Unit>>()
        val flow = DownloadFlowViewModel(
            prepareFn = { Result.success(prepared(0)) },
            startFn = { _, _, _ -> gate.await() },
            mainDispatcher = dispatcher,
        )
        val recorder = recordEvents(flow)

        flow.showTopic(1L)
        flow.prepare(row(1L))
        advanceUntilIdle()
        assertTrue(flow.downloading.value)

        flow.showTopic(2L)
        gate.complete(Result.success(Unit))
        advanceUntilIdle()
        recorder.collector.cancel()

        // The stale success must not mark the new row as added or fire the snackbar event.
        assertFalse(flow.added.value)
        assertFalse(flow.downloading.value)
        assertEquals(emptyList<DownloadFlowEvent>(), recorder.events)
    }

    @Test
    fun retryRerunsTheCapturedAttempt() = runTest(dispatcher) {
        val preparedRows = mutableListOf<Long>()
        val started = mutableListOf<Pair<Long, Set<Int>>>()
        var failPrepare = true
        val flow = DownloadFlowViewModel(
            prepareFn = { row ->
                preparedRows += row.topicId
                if (failPrepare) Result.failure(IllegalStateException("tracker timeout"))
                else Result.success(prepared(0))
            },
            startFn = { row, _, wanted -> started += row.topicId to wanted; Result.success(Unit) },
            mainDispatcher = dispatcher,
        )
        val recorder = recordEvents(flow)

        flow.showTopic(1L)
        flow.prepare(row(1L))
        advanceUntilIdle()

        // The failure surfaces inline on the pane and as a retryable snackbar event.
        assertEquals("tracker timeout", flow.error.value)
        assertFalse(flow.downloading.value)
        val failed = recorder.events.filterIsInstance<DownloadFlowEvent.Failed>().single()
        assertEquals("tracker timeout", failed.detail)

        // Retry keeps the originally captured row and re-runs the same attempt.
        failPrepare = false
        flow.retry(failed.attempt)
        advanceUntilIdle()
        recorder.collector.cancel()

        assertEquals(listOf(1L, 1L), preparedRows)
        assertEquals(listOf(1L to setOf(0)), started)
        assertNull(flow.error.value)
        assertTrue(flow.added.value)
        assertEquals(
            listOf<DownloadFlowEvent>(
                DownloadFlowEvent.Failed("tracker timeout", failed.attempt),
                DownloadFlowEvent.Added,
            ),
            recorder.events,
        )
    }

    @Test
    fun retryAfterFailedStartReusesTheCapturedPreparedTorrent() = runTest(dispatcher) {
        val preparedRows = mutableListOf<Long>()
        val startedSelections = mutableListOf<Set<Int>>()
        var failStart = true
        val flow = DownloadFlowViewModel(
            prepareFn = { row -> preparedRows += row.topicId; Result.success(prepared(0, 1)) },
            startFn = { _, _, wanted ->
                startedSelections += wanted
                if (failStart) Result.failure(IllegalStateException("dl.php socket timeout"))
                else Result.success(Unit)
            },
            mainDispatcher = dispatcher,
        )
        val recorder = recordEvents(flow)

        flow.showTopic(1L)
        flow.prepare(row(1L))
        advanceUntilIdle()
        flow.confirmSelection(setOf(1))
        advanceUntilIdle()
        val failed = recorder.events.filterIsInstance<DownloadFlowEvent.Failed>().single()
        assertEquals("dl.php socket timeout", failed.detail)
        assertEquals(
            listOf<DownloadFlowEvent>(DownloadFlowEvent.Failed("dl.php socket timeout", failed.attempt)),
            recorder.events,
        )
        assertFalse(flow.added.value)

        failStart = false
        flow.retry(failed.attempt)
        advanceUntilIdle()
        recorder.collector.cancel()

        // The retry re-enqueued the captured prepared torrent + selection — no re-prepare,
        // no chooser round-trip.
        assertEquals(listOf(1L), preparedRows)
        assertEquals(listOf(setOf(1), setOf(1)), startedSelections)
        assertTrue(flow.added.value)
        assertNull(flow.pendingSelection.value)
        assertEquals(
            listOf<DownloadFlowEvent>(
                DownloadFlowEvent.Failed("dl.php socket timeout", failed.attempt),
                DownloadFlowEvent.Added,
            ),
            recorder.events,
        )
    }

    @Test
    fun retryIsDroppedAfterSelectionChanged() = runTest(dispatcher) {
        val preparedRows = mutableListOf<Long>()
        val flow = DownloadFlowViewModel(
            prepareFn = { row ->
                preparedRows += row.topicId
                Result.failure(IllegalStateException("boom"))
            },
            startFn = { _, _, _ -> Result.success(Unit) },
            mainDispatcher = dispatcher,
        )
        val recorder = recordEvents(flow)

        flow.showTopic(1L)
        flow.prepare(row(1L))
        advanceUntilIdle()
        assertEquals(listOf(1L), preparedRows)
        val failed = recorder.events.filterIsInstance<DownloadFlowEvent.Failed>().single()
        assertEquals("boom", failed.detail)
        assertEquals(listOf<DownloadFlowEvent>(DownloadFlowEvent.Failed("boom", failed.attempt)), recorder.events)

        // The selection moved on before the user tapped Retry: the captured attempt is
        // stale, retrying must not touch the new row.
        flow.showTopic(2L)
        flow.retry(failed.attempt)
        advanceUntilIdle()
        recorder.collector.cancel()

        assertEquals(listOf(1L), preparedRows)
        assertEquals(listOf<DownloadFlowEvent>(DownloadFlowEvent.Failed("boom", failed.attempt)), recorder.events)
    }

    @Test
    fun recreationResyncOfTheArmedTopicKeepsTheParkedChooser() = runTest(dispatcher) {
        // Quality pass D1: since the holder moved to the DI container, the shell re-syncs
        // it with a LaunchedEffect on the (recreated-and-restored) selection — and after a
        // configuration change that re-sync re-arms the SAME topic. The sync must be a
        // no-op then: a reset would clobber the parked chooser the container lift exists
        // to preserve. Switching to another topic still resets, as before.
        val flow = DownloadFlowViewModel(
            prepareFn = { Result.success(prepared(0, 1)) },
            startFn = { _, _, _ -> Result.success(Unit) },
            mainDispatcher = dispatcher,
        )
        val recorder = recordEvents(flow)

        flow.showTopic(1L)
        flow.prepare(row(1L))
        advanceUntilIdle()
        assertEquals(1L, flow.pendingSelection.value?.row?.topicId)

        // The recreation path: the shell re-syncs the restored selection — same topic.
        flow.showTopic(1L)
        // The parked chooser survives the re-sync — the point of the container lift.
        assertEquals(1L, flow.pendingSelection.value?.row?.topicId)

        // ...and a different topic still resets the whole flow, chooser included.
        flow.showTopic(2L)
        assertNull(flow.pendingSelection.value)
        recorder.collector.cancel()
    }

    @Test
    fun retryTapOnStaleFailedEventAfterNewerBeginIsNoOp() = runTest(dispatcher) {
        // Regression (fix round 1): an old Failed snackbar can stay actionable while a
        // newer attempt is armed (the shell acts on one snackbar at a time). Its Retry tap
        // must not re-run the newer captured attempt — for the same torrent that would
        // double-enqueue (Added → spinner → Added), across rows it would run a foreign
        // row's attempt.
        val preparedRows = mutableListOf<Long>()
        val started = mutableListOf<Pair<Long, Set<Int>>>()
        var failPrepare = true
        val flow = DownloadFlowViewModel(
            prepareFn = { row ->
                preparedRows += row.topicId
                if (failPrepare) Result.failure(IllegalStateException("tracker timeout"))
                else Result.success(prepared(0))
            },
            startFn = { row, _, wanted -> started += row.topicId to wanted; Result.success(Unit) },
            mainDispatcher = dispatcher,
        )
        val recorder = recordEvents(flow)

        // The row fails; its Failed snackbar is up.
        flow.showTopic(1L)
        flow.prepare(row(1L))
        advanceUntilIdle()
        val stale = recorder.events.filterIsInstance<DownloadFlowEvent.Failed>().single()
        assertEquals("tracker timeout", stale.detail)

        // The user re-downloads: prepare succeeds this time and the auto-start enqueues —
        // the captured attempt has moved on.
        failPrepare = false
        flow.prepare(row(1L))
        advanceUntilIdle()
        assertEquals(listOf(1L to setOf(0)), started)
        assertTrue(flow.added.value)

        // The stale snackbar's Retry tap must not re-run anything.
        flow.retry(stale.attempt)
        advanceUntilIdle()
        recorder.collector.cancel()

        assertEquals(listOf(1L, 1L), preparedRows)
        assertEquals(listOf(1L to setOf(0)), started)
        assertEquals(
            listOf<DownloadFlowEvent>(
                DownloadFlowEvent.Failed("tracker timeout", stale.attempt),
                DownloadFlowEvent.Added,
            ),
            recorder.events,
        )
        assertTrue(flow.added.value) // no spinner flip
        assertFalse(flow.downloading.value)
        assertNull(flow.error.value)
    }

    private fun row(topicId: Long) = SearchResultRow(
        topicId = topicId,
        title = "Title $topicId",
        forumId = 1,
        forumName = "forum",
        sizeBytes = 100,
        seeds = 1,
        leechs = 1,
        dateText = "yesterday",
    )

    private fun prepared(vararg indices: Int) =
        PreparedTorrent(ByteArray(0), indices.map { TorrentFileInfo(it, "file-$it", 10) })
}
