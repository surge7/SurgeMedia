package com.surgemusic.app.ui.render

import com.surgemusic.app.downloads.DownloadedLibrary
import com.surgemusic.app.downloads.DownloadedRelease
import com.surgemusic.app.downloads.NoopDownloadFilesCleaner
import com.surgemusic.app.ui.downloads.DownloadsViewModel
import com.surgemusic.core.downloads.DownloadItem
import com.surgemusic.core.downloads.DownloadManager
import com.surgemusic.core.downloads.DownloadRequest
import com.surgemusic.core.downloads.DownloadState
import com.surgemusic.core.downloads.FinalizeOutcome
import com.surgemusic.core.engine.EngineEvent
import com.surgemusic.core.engine.TorrentEngine
import com.surgemusic.core.engine.TorrentFileInfo
import com.surgemusic.core.model.SearchResultRow
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Fakes and fixtures behind the offscreen render harness (`AppOffscreenRenderTest`):
 * a scriptable [TorrentEngine], a real [DownloadManager] driven by engine events into the
 * states the Downloads screen renders, a fake [DownloadedLibrary] for the Downloaded tab,
 * and the fixture search rows. Everything is in-memory — the manager's staging path is a
 * placeholder nothing ever touches, no `~/.surgemusic`, no network, per the render-harness
 * ground rules — and the queue fixtures are [AutoCloseable]: the test that built one
 * closes its manager and engine when it finishes.
 */

/**
 * The staging path the fixtures hand the manager. Nothing touches it: the fake engine
 * ignores the path and the fixtures' finalize lambdas return without I/O, so no directory
 * is ever created.
 */
private const val UNUSED_STAGING_DIR = "unused-staging"

/**
 * Scriptable [TorrentEngine] test double: [parseFiles] returns a fixed multi-file list
 * (so the "Add files" action is offered on partially-selected items) and tests push
 * [EngineEvent]s into [events] with `tryEmit` (extraBufferCapacity makes that
 * non-suspending and lossless for the manager's single collector).
 */
class FakeTorrentEngine : TorrentEngine {

    /** What [parseFiles] returns for every enqueued torrent (a 6-file album, by default). */
    @Volatile
    var files: List<TorrentFileInfo> = (0..5).map { TorrentFileInfo(it, "Артист — Альбом/CD1/0$it.flac", 30_000_000) }

    override val events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 256)

    override fun parseFiles(torrentBytes: ByteArray): List<TorrentFileInfo> = files

    override fun start(id: String, torrentBytes: ByteArray, targetDir: String, wantedFiles: Set<Int>) {
        // Fake: nothing to do — the manager's pump already flipped the item to DOWNLOADING.
    }

    override fun pause(id: String) = Unit
    override fun resume(id: String) = Unit
    override fun cancel(id: String) = Unit
    override fun setWantedFiles(id: String, wantedFiles: Set<Int>) = Unit
    override fun listenPort(): Int = 0
    override fun close() {}
}

/**
 * One rendered download queue: a real [DownloadManager] over a [FakeTorrentEngine], with
 * six items driven by engine events into the states the Downloads screen renders —
 * QUEUED, DOWNLOADING (~45 % done at a real rate, so the status line shows speed, ETA and
 * peers), PAUSED, DONE (a structured [FinalizeOutcome.Done] note), FAILED (a structured
 * [FinalizeOutcome.Failed] error) and CANCELLED — so both sections (Active + History),
 * the "Pause all" header and every action kind appear in the render.
 *
 * Drive order (concurrency limit 2): the terminal items first while slots are free, then
 * the two active items (DOWNLOADING, then PAUSED — pause holds its slot), then QUEUED
 * last so the pump has no free slot for it. The result composes as Active: [downloading],
 * [paused], [queued]; History: [done], [failed], [cancelled].
 */
class QueueFixture private constructor(
    val engine: FakeTorrentEngine,
    val manager: DownloadManager,
    val downloading: DownloadItem,
    val paused: DownloadItem,
    val queued: DownloadItem,
    val done: DownloadItem,
    val failed: DownloadItem,
    val cancelled: DownloadItem,
) : AutoCloseable {
    val items: StateFlow<List<DownloadItem>> = manager.items

    /** Convenience view model for the screens, with the no-op files cleaner (tests). */
    fun viewModel() = DownloadsViewModel(manager, NoopDownloadFilesCleaner)

    /** Tears the queue's manager and engine down, as an app exit would. */
    override fun close() {
        manager.close()
        engine.close()
    }

    companion object {

        /** The exact encoded DONE note the plan's render matrix specifies. */
        val doneNote: String = FinalizeOutcome.Done(
            fileCount = 12,
            destinations = listOf("~/Music/SurgeMedia/Артист — Альбом"),
            renamed = 1,
            skipped = listOf("cue"),
        ).encode()

        /** The exact encoded FAILED error the plan's render matrix specifies. */
        val failedError: String = FinalizeOutcome.Failed(
            FinalizeOutcome.FailureCause.NO_FILES,
            listOf("01.flac: EACCES"),
        ).encode()

        /**
         * Builds and drives the queue. [longDownloadingTitle] gives the DOWNLOADING card a
         * long Russian title so the phone-width render shows title wrapping and action
         * wrapping.
         */
        fun build(longDownloadingTitle: Boolean = false): QueueFixture {
            val engine = FakeTorrentEngine()
            val totalBytes = 912_804_352L // ~870 MB album
            val downloadingTitle = if (longDownloadingTitle) {
                "Артист — Очень Длинное Название Альбома Которое Не Помещается В Одну Строку Карточки И Переносится (FLAC)"
            } else {
                "Артист — Альбом (FLAC)"
            }
            val finalize: suspend (DownloadItem, String) -> Result<String> = { item, _ ->
                if (item.request.id == "t-done") Result.success(doneNote) else Result.success("staged")
            }
            val manager = DownloadManager(
                engine = engine,
                maxConcurrent = MutableStateFlow(2),
                finalize = finalize,
            )

            fun request(id: String, topicId: Long, title: String) = DownloadRequest(
                id = id,
                topicId = topicId,
                title = title,
                forumName = "Рок-музыка",
                sizeBytes = totalBytes,
            )

            // --- terminal history (slots free) ---------------------------------------
            manager.enqueue(request("t-done", 42001, "Артист — Альбом (FLAC)"), ByteArray(0), UNUSED_STAGING_DIR)
            awaitManagerState(manager, "t-done", DownloadState.DOWNLOADING)
            drive(engine, "t-done applied", applied = { stateOf(manager, "t-done") != DownloadState.DOWNLOADING }) {
                EngineEvent.Completed("t-done")
            }
            awaitManagerState(manager, "t-done", DownloadState.DONE)

            manager.enqueue(request("t-failed", 42002, "Сборник — Хиты Сезона, MP3 320 kbps"), ByteArray(0), UNUSED_STAGING_DIR)
            awaitManagerState(manager, "t-failed", DownloadState.DOWNLOADING)
            drive(engine, "t-failed applied", applied = { stateOf(manager, "t-failed") == DownloadState.FAILED }) {
                EngineEvent.Failed("t-failed", failedError)
            }

            manager.enqueue(request("t-cancelled", 42003, "Фильм — Концерт (BDRip 1080p)"), ByteArray(0), UNUSED_STAGING_DIR)
            awaitManagerState(manager, "t-cancelled", DownloadState.DOWNLOADING)
            manager.cancel("t-cancelled")
            awaitManagerState(manager, "t-cancelled", DownloadState.CANCELLED)

            // --- active items ---------------------------------------------------------
            manager.enqueue(request("t-1", 42004, downloadingTitle), ByteArray(0), UNUSED_STAGING_DIR)
            awaitManagerState(manager, "t-1", DownloadState.DOWNLOADING)
            val done45 = totalBytes * 45 / 100
            drive(
                engine,
                "t-1 progress applied",
                applied = { manager.items.value.first { it.request.id == "t-1" }.bytesDone == done45 },
            ) {
                EngineEvent.Progress("t-1", done45, totalBytes, 1_310_720, 7)
            }

            manager.enqueue(
                request("t-2", 42005, "Артист — Второй Альбом (FLAC)"),
                ByteArray(0),
                UNUSED_STAGING_DIR,
                wantedFileIndices = setOf(0, 1, 2), // partial selection → "Add files" offered
            )
            awaitManagerState(manager, "t-2", DownloadState.DOWNLOADING)
            manager.pause("t-2")
            awaitManagerState(manager, "t-2", DownloadState.PAUSED)

            manager.enqueue(
                request("t-3", 42006, "Артист — Третий Альбом, FLAC (image+.cue)"),
                ByteArray(0),
                UNUSED_STAGING_DIR,
            )
            awaitManagerState(manager, "t-3", DownloadState.QUEUED)

            fun item(id: String): DownloadItem = manager.items.value.first { it.request.id == id }
            return QueueFixture(
                engine = engine,
                manager = manager,
                downloading = item("t-1"),
                paused = item("t-2"),
                queued = item("t-3"),
                done = item("t-done"),
                failed = item("t-failed"),
                cancelled = item("t-cancelled"),
            )
        }

        private fun stateOf(manager: DownloadManager, id: String): DownloadState? =
            manager.items.value.firstOrNull { it.request.id == id }?.state

        /**
         * Re-emits [event] until [applied] holds — SharedFlow emissions before the manager's
         * collector subscribes are dropped, so a single emit could be lost; every event here
         * is idempotent for the manager (its guards flip states exactly once).
         */
        private fun drive(engine: FakeTorrentEngine, what: String, applied: () -> Boolean, event: () -> EngineEvent) {
            awaitUntil("engine event never applied: $what") {
                if (applied()) {
                    true
                } else {
                    engine.events.tryEmit(event())
                    false
                }
            }
        }

        /** Waits until the manager's item [id] reaches [state] (async finalize/pump included). */
        private fun awaitManagerState(manager: DownloadManager, id: String, state: DownloadState) {
            awaitUntil("$id never reached $state") { stateOf(manager, id) == state }
        }
    }
}

/**
 * The shell's two queue marks for the Search screen (fixture rows 0 and 1): row 0 is
 * downloading ("In downloads"), row 1 is done ("Downloaded") — one real manager driven by
 * engine events, exactly like [QueueFixture] but with just those two items.
 */
class ShellMarksFixture private constructor(
    private val engine: FakeTorrentEngine,
    private val manager: DownloadManager,
    val downloadingTopicId: Long,
    val doneTopicId: Long,
) : AutoCloseable {
    val items: StateFlow<List<DownloadItem>> = manager.items

    /** Tears the queue's manager and engine down, as [QueueFixture.close] does. */
    override fun close() {
        manager.close()
        engine.close()
    }

    companion object {
        fun build(downloadingTopicId: Long, doneTopicId: Long): ShellMarksFixture {
            val engine = FakeTorrentEngine()
            val manager = DownloadManager(
                engine = engine,
                maxConcurrent = MutableStateFlow(1),
                finalize = { _, _ -> Result.success("staged") },
            )
            fun request(id: String, topicId: Long) = DownloadRequest(
                id = id,
                topicId = topicId,
                title = "Артист — Альбом (FLAC)",
                forumName = "Рок-музыка",
                sizeBytes = 912_804_352L,
            )
            // The DONE mark first (slot 1), then the DOWNLOADING mark takes the freed slot.
            manager.enqueue(request("m-done", doneTopicId), ByteArray(0), UNUSED_STAGING_DIR)
            awaitUntil("m-done never reached DOWNLOADING") {
                manager.items.value.firstOrNull { it.request.id == "m-done" }?.state == DownloadState.DOWNLOADING
            }
            awaitUntil("m-done completion never applied") {
                if (manager.items.value.first { it.request.id == "m-done" }.state == DownloadState.DOWNLOADING) {
                    engine.events.tryEmit(EngineEvent.Completed("m-done"))
                    false
                } else {
                    true
                }
            }
            awaitUntil("m-done never reached DONE") {
                manager.items.value.firstOrNull { it.request.id == "m-done" }?.state == DownloadState.DONE
            }
            manager.enqueue(request("m-live", downloadingTopicId), ByteArray(0), UNUSED_STAGING_DIR)
            awaitUntil("m-live never reached DOWNLOADING") {
                manager.items.value.firstOrNull { it.request.id == "m-live" }?.state == DownloadState.DOWNLOADING
            }
            return ShellMarksFixture(engine, manager, downloadingTopicId, doneTopicId)
        }
    }
}

/**
 * In-memory [DownloadedLibrary] for the Downloaded tab render: returns [releases] from
 * [list]; delete paths never run in a render.
 */
class FakeDownloadedLibrary(private val releases: List<DownloadedRelease>) : DownloadedLibrary {
    override suspend fun list(): Result<List<DownloadedRelease>> = Result.success(releases)
    override suspend fun delete(release: DownloadedRelease): Result<Int> = Result.success(0)
    override suspend fun deleteAll(): Result<Int> = Result.success(0)
}

/** The three-releases Downloaded-tab fixture the plan's library render specifies. */
object LibraryFixtures {
    fun releases(): List<DownloadedRelease> = listOf(
        DownloadedRelease(
            rootId = "music",
            title = "Pink Floyd — The Dark Side Of The Moon",
            locationLabel = "Music",
            kindLabel = "Music",
            filesCount = 14,
            totalBytes = 612_351_231,
        ),
        DownloadedRelease(
            rootId = "music",
            title = "Кино — Последний концерт",
            locationLabel = "Music",
            kindLabel = "Music",
            filesCount = 9,
            totalBytes = 402_112_004,
        ),
        DownloadedRelease(
            rootId = "video",
            title = "Norah Jones — Live (BDRip 1080p)",
            locationLabel = "Movies",
            kindLabel = "Movies",
            filesCount = 2,
            totalBytes = 4_291_225_004,
        ),
    )
}

/** Fixture search rows: FLAC / MP3 / DVD / Blu-ray video / books — the shell search render. */
object SearchFixtures {

    /** The page for the B3 render: no book row, so the BOOK format filter hides everything. */
    fun rowsWithoutBooks(): List<SearchResultRow> = rows().filterNot { it.topicId == 910006L || it.topicId == 910007L }

    /** Row 0 gets the "In downloads" mark, row 1 the "Downloaded" mark (see [ShellMarksFixture]). */
    fun rows(): List<SearchResultRow> = listOf(
        SearchResultRow(
            topicId = 910001,
            title = "(Progressive Rock) [24/192] Pink Floyd — The Dark Side Of The Moon, FLAC (tracks+.cue)",
            forumId = 7,
            forumName = "Рок-музыка",
            sizeBytes = 1_642_000_000,
            seeds = 41,
            leechs = 3,
            dateText = "12-Окт-26",
        ),
        SearchResultRow(
            topicId = 910002,
            title = "Кино — Последний концерт (FLAC)",
            forumId = 7,
            forumName = "Рок-музыка",
            sizeBytes = 812_115_004,
            seeds = 88,
            leechs = 5,
            dateText = "11-Окт-26",
        ),
        SearchResultRow(
            topicId = 910003,
            title = "(Pop) VA — Летние Хиты 2026, MP3 320 kbps",
            forumId = 12,
            forumName = "Поп-музыка",
            sizeBytes = 402_000_000,
            seeds = 120,
            leechs = 8,
            dateText = "10-Окт-26",
        ),
        SearchResultRow(
            topicId = 910004,
            title = "[2024, Концерт, DVDRip] Кино — Кинопроба",
            forumId = 31,
            forumName = "Музыка (Видео)",
            sizeBytes = 1_402_000_000,
            seeds = 19,
            leechs = 2,
            dateText = "9-Окт-26",
        ),
        SearchResultRow(
            topicId = 910005,
            title = "(Jazz) [BDRip 1080p] Norah Jones — Live In Concert",
            forumId = 31,
            forumName = "Музыка (Видео)",
            sizeBytes = 4_512_000_000,
            seeds = 33,
            leechs = 4,
            dateText = "8-Окт-26",
        ),
        SearchResultRow(
            topicId = 910006,
            title = "[2023, PDF, RUS] Толкиен — Властелин Колец",
            forumId = 44,
            forumName = "Книги",
            sizeBytes = 18_000_000,
            seeds = 210,
            leechs = 1,
            dateText = "7-Окт-26",
        ),
        SearchResultRow(
            topicId = 910007,
            title = "Сапковский — Ведьмак: Последнее Желание (ePub)",
            forumId = 44,
            forumName = "Книги",
            sizeBytes = 4_400_000,
            seeds = 64,
            leechs = 2,
            dateText = "6-Окт-26",
        ),
        SearchResultRow(
            topicId = 910008,
            title = "(Jazz) [LP] [24/96] Miles Davis — Kind Of Blue, FLAC (image+.cue)",
            forumId = 7,
            forumName = "Рок-музыка",
            sizeBytes = 2_100_000_000,
            seeds = 52,
            leechs = 6,
            dateText = "5-Окт-26",
        ),
    )
}

/**
 * Polls [condition] on the calling thread until it holds or [timeout] elapses — the view
 * models and the download manager run on their own real dispatchers (Dispatchers.Main /
 * Default), so composition-adjacent state lands asynchronously from the test thread.
 */
internal fun awaitUntil(what: String, timeout: kotlin.time.Duration = 10.seconds, condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + timeout.inWholeMilliseconds
    while (!condition()) {
        if (System.currentTimeMillis() > deadline) error("timeout: $what")
        Thread.sleep(20)
    }
}
