package com.surgemusic.app.ui.downloads

import com.surgemusic.app.downloads.DownloadFilesCleaner
import com.surgemusic.app.ui.render.FakeTorrentEngine
import com.surgemusic.app.ui.render.awaitUntil
import com.surgemusic.core.downloads.DownloadItem
import com.surgemusic.core.downloads.DownloadManager
import com.surgemusic.core.downloads.DownloadRequest
import com.surgemusic.core.downloads.DownloadState
import com.surgemusic.core.engine.EngineEvent
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The [DownloadsViewModel] wrapper logic (first VM-level coverage — quality pass E3):
 * the delete-files banner flow — [DownloadsMessage.DeletedFiles] on a succeeding cleaner,
 * [DownloadsMessage.DeleteFailed] on a failing one, [consumeMessage] clearing it — and
 * the [pauseAll] pass-through reaching the manager, asserted through [DownloadManager]'s
 * `items` states rather than a recording manager.
 *
 * The view model launches on `Dispatchers.Main` — a real dispatcher on this classpath,
 * with no injection seam (same as the render harness) — so completions land
 * asynchronously and the tests poll with [awaitUntil]. The manager runs over a
 * [FakeTorrentEngine]: in-memory only, nothing touches disk.
 */
class DownloadsViewModelTest {

    /** One real manager over a fake engine — the render harness's QueueFixture shape, minimal. */
    private class QueueHandle(val engine: FakeTorrentEngine, val manager: DownloadManager) : AutoCloseable {
        override fun close() {
            manager.close()
            engine.close()
        }
    }

    /** Scriptable [DownloadFilesCleaner]: the delete outcomes the test drives. */
    private class FakeCleaner(
        private val deleteFor: Result<Int> = Result.success(0),
        private val deleteAll: Result<Int> = Result.success(0),
    ) : DownloadFilesCleaner {
        override suspend fun deleteFor(item: DownloadItem): Result<Int> = deleteFor
        override suspend fun deleteAll(): Result<Int> = deleteAll
    }

    /** A fresh in-memory manager over a fresh fake engine; the test closes it. */
    private fun queueHandle(): QueueHandle {
        val engine = FakeTorrentEngine()
        return QueueHandle(
            engine = engine,
            manager = DownloadManager(
                engine = engine, // one engine shared by handle and manager — events must reach the manager
                maxConcurrent = MutableStateFlow(2),
                finalize = { _, _ -> Result.success("staged") },
            ),
        )
    }

    private fun request(id: String, topicId: Long) = DownloadRequest(
        id = id,
        topicId = topicId,
        title = "Artist — Album $topicId (FLAC)",
        forumName = "Rock",
        sizeBytes = 1_000,
    )

    private fun QueueHandle.stateOf(id: String): DownloadState? =
        manager.items.value.firstOrNull { it.request.id == id }?.state

    /**
     * Enqueues [id] and drives it to [target] (DOWNLOADING or DONE) via engine events —
     * re-emitting until applied, since SharedFlow emissions before the manager's
     * collector subscribes drop (the QueueFixture drive pattern).
     */
    private fun QueueHandle.enqueueDrivenTo(id: String, topicId: Long, target: DownloadState): DownloadItem {
        manager.enqueue(request(id, topicId), ByteArray(0), "unused-staging")
        awaitUntil("$id never reached DOWNLOADING") { stateOf(id) == DownloadState.DOWNLOADING }
        if (target == DownloadState.DONE) {
            awaitUntil("$id never reached DONE") {
                if (stateOf(id) == DownloadState.DOWNLOADING) {
                    engine.events.tryEmit(EngineEvent.Completed(id))
                    false
                } else {
                    true
                }
            }
        }
        return manager.items.value.first { it.request.id == id }
    }

    private fun QueueHandle.vm(cleaner: DownloadFilesCleaner) = DownloadsViewModel(manager, cleaner)

    // --- deleteFiles: the banner flow -----------------------------------------------------

    @Test
    fun deleteFilesWithSucceedingCleanerBannersTheCountDropsTheItemAndConsumes() {
        val handle = queueHandle()
        try {
            val done = handle.enqueueDrivenTo("t-done", 1L, DownloadState.DONE)
            val vm = handle.vm(FakeCleaner(deleteFor = Result.success(3)))
            assertNull(vm.message.value)

            vm.deleteFiles(done)

            awaitUntil("the DeletedFiles banner never appeared") { vm.message.value != null }
            val message = assertIs<DownloadsMessage.DeletedFiles>(vm.message.value)
            assertEquals(3, message.count, "the cleaner's deleted-file count reaches the banner")
            awaitUntil("the deleted item was never dropped from the history") {
                handle.manager.items.value.none { it.request.id == "t-done" }
            }

            vm.consumeMessage()
            assertNull(vm.message.value, "consumeMessage clears the banner")
        } finally {
            handle.close()
        }
    }

    @Test
    fun deleteFilesWithFailingCleanerBannersTheFailureAndKeepsTheItem() {
        val handle = queueHandle()
        try {
            val done = handle.enqueueDrivenTo("t-done", 2L, DownloadState.DONE)
            val vm = handle.vm(FakeCleaner(deleteFor = Result.failure(IOException("disk full"))))

            vm.deleteFiles(done)

            awaitUntil("the DeleteFailed banner never appeared") { vm.message.value != null }
            val message = assertIs<DownloadsMessage.DeleteFailed>(vm.message.value)
            assertEquals("disk full", message.detail, "the banner carries the raw cleaner error")
            assertTrue(
                handle.manager.items.value.any { it.request.id == "t-done" },
                "a failed delete must not remove the item from the history",
            )
        } finally {
            handle.close()
        }
    }

    @Test
    fun deleteAllFilesBannersTheCountAndClearsTheFinishedHistory() {
        val handle = queueHandle()
        try {
            handle.enqueueDrivenTo("t-done", 3L, DownloadState.DONE)
            val vm = handle.vm(FakeCleaner(deleteAll = Result.success(5)))

            vm.deleteAllFiles()

            awaitUntil("the DeletedFiles banner never appeared") { vm.message.value != null }
            val message = assertIs<DownloadsMessage.DeletedFiles>(vm.message.value)
            assertEquals(5, message.count)
            awaitUntil("the finished history was never cleared") { handle.manager.items.value.isEmpty() }
        } finally {
            handle.close()
        }
    }

    // --- pauseAll passthrough (asserted via items states, no recording manager) -----------

    @Test
    fun pauseAllReachesTheManagerAndPausesTheDownloadingItem() {
        val handle = queueHandle()
        try {
            handle.enqueueDrivenTo("t-live", 4L, DownloadState.DOWNLOADING)
            val vm = handle.vm(FakeCleaner())

            vm.pauseAll()

            awaitUntil("pauseAll never paused the DOWNLOADING item") {
                handle.stateOf("t-live") == DownloadState.PAUSED
            }
        } finally {
            handle.close()
        }
    }
}
