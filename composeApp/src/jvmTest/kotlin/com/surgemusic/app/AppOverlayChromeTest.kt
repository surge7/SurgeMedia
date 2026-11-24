// File-level opt-in: the runComposeUiTest harness API is experimental in Compose's test DSL.
@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package com.surgemusic.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.surgemusic.app.downloads.DownloadedLibrary
import com.surgemusic.app.downloads.DownloadedRelease
import com.surgemusic.app.session.InMemorySessionRepository
import com.surgemusic.app.session.Session
import com.surgemusic.app.settings.AppSettings
import com.surgemusic.app.ui.details.DownloadFlowViewModel
import com.surgemusic.app.ui.downloads.DownloadsViewModel
import com.surgemusic.app.ui.library.LibraryViewModel
import com.surgemusic.app.ui.search.SearchViewModel
import com.surgemusic.app.ui.settings.SettingsViewModel
import com.surgemusic.app.ui.strings.EnStrings
import com.surgemusic.core.downloads.DownloadManager
import com.surgemusic.core.engine.EngineEvent
import com.surgemusic.core.engine.TorrentEngine
import com.surgemusic.core.engine.TorrentFileInfo
import com.surgemusic.core.model.SearchResultPage
import com.surgemusic.core.model.SearchResultRow
import kotlin.test.Test
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow

/**
 * The compact-tier details overlay versus the nav chrome (fix round 1, findings 1+2): the
 * bottom bar gates on the overlay being visible *or still fading* (`overlayPresence.current
 * || target`), so it reappears only after the exit fade actually finished — not mid-fade,
 * which re-laid the still-visible overlay into the shorter bar-less area — and a second
 * close inside the fade window must not blank the overlay. Runs the real `App` on fakes
 * (idle engine/library/settings, a logged-in session, a one-row search) in the compact tier
 * (<700dp) with the test frame clock stepped by hand.
 */
class AppOverlayChromeTest {

    /** TorrentEngine that never emits and never starts anything — the queue stays empty. */
    private class IdleTorrentEngine : TorrentEngine {
        override val events: SharedFlow<EngineEvent> = MutableSharedFlow()
        override fun start(id: String, torrentBytes: ByteArray, targetDir: String, wantedFiles: Set<Int>) {}
        override fun parseFiles(torrentBytes: ByteArray): List<TorrentFileInfo> = emptyList()
        override fun pause(id: String) {}
        override fun resume(id: String) {}
        override fun cancel(id: String) {}
        override fun setWantedFiles(id: String, wantedFiles: Set<Int>) {}
        override fun listenPort(): Int = 0
        override fun close() {}
    }

    /** DownloadedLibrary with no files on disk. */
    private object EmptyDownloadedLibrary : DownloadedLibrary {
        override suspend fun list(): Result<List<DownloadedRelease>> = Result.success(emptyList())
        override suspend fun delete(release: DownloadedRelease): Result<Int> = Result.success(0)
        override suspend fun deleteAll(): Result<Int> = Result.success(0)
    }

    /** In-memory settings pinned to English/dark so the string assertions are deterministic. */
    private class FakeSettings : AppSettings {
        override val wifiOnly = MutableStateFlow(false)
        override val mirror = MutableStateFlow("")
        override val concurrentDownloads = MutableStateFlow(2)
        override val themeMode = MutableStateFlow(ThemeMode.DARK)
        override val language = MutableStateFlow(AppLanguage.ENGLISH)
        override val musicFolder = MutableStateFlow("")
        override val videoFolder = MutableStateFlow("")
        override val musicFolderDefaultLabel = "Music"
        override val videoFolderDefaultLabel = "Videos"
        override fun setWifiOnly(enabled: Boolean) { wifiOnly.value = enabled }
        override fun setMirror(url: String) { mirror.value = url }
        override fun setConcurrentDownloads(count: Int) { concurrentDownloads.value = count }
        override fun setThemeMode(mode: ThemeMode) { themeMode.value = mode }
        override fun setLanguage(language: AppLanguage) { this.language.value = language }
        override fun setMusicFolder(path: String) { musicFolder.value = path }
        override fun setVideoFolder(path: String) { videoFolder.value = path }
    }

    @Test
    fun navChromeStaysHiddenUntilTheOverlayExitSettlesAndTheOverlayStaysPainted() = runComposeUiTest {
        val sessionRepository = InMemorySessionRepository(
            initial = Session(cookieHeader = "c", userAgent = "ua", savedAtEpochMs = 0L),
        )
        setContent {
            // Fixed compact-tier width (<700dp): bottom bar + full-screen details overlay.
            Box(modifier = Modifier.width(400.dp).height(800.dp)) {
                App(
                    searchViewModel = SearchViewModel(
                        // The query differs from the row title so text finders stay
                        // unambiguous (field and result row would both carry the title).
                        query = SearchQuery,
                        searchFn = { _, _ -> Result.success(SearchResultPage(rows = listOf(Row), start = 0)) },
                    ),
                    downloadsViewModel = DownloadsViewModel(
                        manager = DownloadManager(
                            engine = IdleTorrentEngine(),
                            finalize = { _, _ -> Result.success("staged") },
                        ),
                    ),
                    libraryViewModel = LibraryViewModel(library = EmptyDownloadedLibrary),
                    settingsViewModel = SettingsViewModel(
                        sessionRepository = sessionRepository,
                        settings = FakeSettings(),
                        validateSession = { Result.success(Unit) },
                    ),
                    downloadFlowViewModel = DownloadFlowViewModel(
                        prepareFn = { Result.failure(IllegalStateException("unused")) },
                        startFn = { _, _, _ -> Result.failure(IllegalStateException("unused")) },
                    ),
                    sessionRepository = sessionRepository,
                    loginOverlay = { },
                    localeTick = MutableStateFlow(0),
                )
            }
        }
        awaitIdle()

        // At rest on Search with no details: the compact bottom bar is composed.
        onNodeWithContentDescription(EnStrings.tabDownloads, useUnmergedTree = true).assertExists()

        // Run the search via the field's IME action ("Search" would be ambiguous with the
        // tab label) and poll for the one result row: the view model searches on its own
        // Main-scope coroutine, which races real time — under a loaded suite the result
        // could land after an immediate assertExists (the only failure this test ever
        // showed, once in a full-suite run). Everything below runs under the frozen test
        // clock and is deterministic.
        onNode(hasSetTextAction()).performImeAction()
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithText(RowTitle, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithText(RowTitle).assertExists()

        // Step the overlay's open/close frames by hand.
        mainClock.autoAdvance = false

        // Open: the bar must hide from the overlay's very first frame (target flips at
        // once, not only after the fade-in settles) — it used to hide instantly too, but
        // now through the same state that keeps it hidden for the whole fade.
        onNodeWithText(RowTitle).performClick()
        mainClock.advanceTimeBy(16)
        onNodeWithContentDescription(EnStrings.tabDownloads, useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText(EnStrings.detailsTitle).assertExists()
        mainClock.advanceTimeBy(400)
        onNodeWithContentDescription(EnStrings.tabDownloads, useUnmergedTree = true).assertDoesNotExist()

        // Close: mid-exit the bar must still be hidden, and the overlay must still paint
        // the row that was just closed (the held row — not blank).
        onNodeWithContentDescription(EnStrings.back, useUnmergedTree = true).performClick()
        mainClock.advanceTimeBy(60)
        onNodeWithContentDescription(EnStrings.tabDownloads, useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText(EnStrings.detailsTitle).assertExists()

        // A second close inside the fade window (DetailsScreen is still composed and
        // hit-testable) must not blank the overlay either.
        onNodeWithContentDescription(EnStrings.back, useUnmergedTree = true).performClick()
        mainClock.advanceTimeBy(60)
        onNodeWithText(EnStrings.detailsTitle).assertExists()

        // Fade-out finished: overlay gone, bar back.
        mainClock.advanceTimeBy(500)
        onNodeWithText(EnStrings.detailsTitle).assertDoesNotExist()
        onNodeWithContentDescription(EnStrings.tabDownloads, useUnmergedTree = true).assertExists()
    }

    private companion object {
        /** The searched row — title unique to the result list and the details overlay. */
        val Row = SearchResultRow(
            topicId = 4242L,
            title = RowTitle,
            forumId = 7L,
            forumName = "Music",
            sizeBytes = 12_345_678L,
            seeds = 11,
            leechs = 3,
            dateText = "2-Nov-26",
        )

        const val RowTitle = "Exit Fade Row"

        const val SearchQuery = "ambient set"
    }
}
