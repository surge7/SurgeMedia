// File-level opt-in: the runComposeUiTest harness API is experimental in Compose's test DSL.
@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package com.surgemusic.app.ui.render

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.surgemusic.app.App
import com.surgemusic.app.AppLanguage
import com.surgemusic.app.ThemeMode
import com.surgemusic.app.session.InMemorySessionRepository
import com.surgemusic.app.session.Session
import com.surgemusic.app.session.SessionRepository
import com.surgemusic.app.settings.AppSettings
import com.surgemusic.app.settings.DesktopSettingsStore
import com.surgemusic.app.ui.components.SurgeConfirmDialog
import com.surgemusic.app.ui.details.DownloadFlowViewModel
import com.surgemusic.app.ui.downloads.DownloadsScreen
import com.surgemusic.app.ui.downloads.DownloadsViewModel
import com.surgemusic.app.ui.downloads.TorrentFilesDialog
import com.surgemusic.app.ui.library.LibraryScreen
import com.surgemusic.app.ui.library.LibraryViewModel
import com.surgemusic.app.ui.search.SearchScreen
import com.surgemusic.app.ui.search.SearchUiState
import com.surgemusic.app.ui.search.SearchViewModel
import com.surgemusic.app.ui.settings.SettingsScreen
import com.surgemusic.app.ui.settings.SettingsViewModel
import com.surgemusic.core.downloads.DownloadItem
import com.surgemusic.core.engine.TorrentFileInfo
import com.surgemusic.core.model.MediaKind
import com.surgemusic.core.model.SearchResultPage
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Offscreen render matrix (task FD): every plan screen composed with fakes inside a sized
 * frame, captured to `composeApp/build/reports/ui-renders/<name>.png` via the desktop
 * UI-test scene, and — for the two plan findings — asserted:
 * - C5: every dialog render's container center pixel equals the active scheme's
 *   `surfaceContainerHigh` ([assertDialogCenterPixel]);
 * - C7: in the phone-width Russian Downloads render, every download-card action sits
 *   inside its card and the frame ([assertDownloadActionsInsideCards]).
 *
 * Doubles as a render smoke test: composing every screen with fake data must not throw.
 * All fakes are in-memory or on JVM temp dirs (`DesktopSettingsStore(tempDir)` — never the
 * real `~/.surgemusic`; no tracker contact anywhere).
 */
class AppOffscreenRenderTest {

    // --- shell -------------------------------------------------------------------

    /** `App` at 1280×800, Search tab, logged in, 8 fixture rows, rows 0/1 queue-marked. */
    @Test
    fun shellSearchDesktop() {
        // Fixtures are built (and their async states awaited) OUTSIDE composition: awaiting
        // a Main-dispatched view model inside the content lambda deadlocks the scene.
        val light = ShellFixture.build(dark = false, russian = false)
        renderFrame(
            name = "shell-search-desktop-L-EN",
            width = 1280,
            height = 800,
            content = { RenderedApp(light) },
        )
        val dark = ShellFixture.build(dark = true, russian = true)
        renderFrame(
            name = "shell-search-desktop-D-RU",
            width = 1280,
            height = 800,
            dark = true,
            russian = true,
            content = { RenderedApp(dark) },
        )
    }

    /** SearchScreen with a format filter that matches nothing — the B3 filtered-out state. */
    @Test
    fun searchFilteredHidden() {
        val vm = readySearchViewModel(SearchFixtures.rowsWithoutBooks())
        vm.setFilterFormat(MediaKind.BOOK) // no book row on the page → every result hidden
        renderFrame(
            name = "search-filtered-hidden-L-RU",
            width = 1280,
            height = 800,
            russian = true,
            content = { SearchScreen(viewModel = vm, loggedIn = true) },
        )
    }

    // --- downloads ---------------------------------------------------------------

    /**
     * Downloads at 392×1400 (phone width), phone type scale, Russian light — six cards in
     * QUEUED / DOWNLOADING / PAUSED / DONE / FAILED / CANCELLED, both sections and the
     * "Pause all" header present. Carries the C7 assertion: no action clipped by a card.
     */
    @Test
    fun downloadsPhone() {
        val queue = QueueFixture.build(newStagingDir(), longDownloadingTitle = true)
        val titles = queue.items.value.map { it.request.title }
        renderFrame(
            name = "downloads-phone-L-RU",
            width = 392,
            height = 1400,
            phoneType = true,
            russian = true,
            content = { DownloadsScreen(viewModel = queue.viewModel()) },
            verify = {
                assertDownloadActionsInsideCards(
                    width = 392,
                    titles = titles,
                    labels = listOf(Ru.pause, Ru.resume, Ru.cancel, Ru.addFiles, Ru.remove, Ru.deleteFiles),
                )
            },
        )
    }

    /** The same six-card queue at 1280×800, English dark, desktop typography. */
    @Test
    fun downloadsDesktop() {
        val queue = QueueFixture.build(newStagingDir())
        renderFrame(
            name = "downloads-desktop-D-EN",
            width = 1280,
            height = 800,
            dark = true,
            content = { DownloadsScreen(viewModel = queue.viewModel()) },
        )
    }

    // --- dialogs (C5) ------------------------------------------------------------

    /** `SurgeConfirmDialog` — the delete-files confirmation, light and dark. */
    @Test
    fun confirmDeleteDialog() {
        renderFrame(
            name = "dialog-confirm-delete-L",
            width = 1280,
            height = 800,
            content = { SurgeConfirmDialog(text = En.confirmDeleteItemFiles, onConfirm = {}, onDismiss = {}) },
            verify = { assertDialogCenterPixel("dialog-confirm-delete-L", LightSurfaceContainerHigh, En.deleteFiles) },
        )
        renderFrame(
            name = "dialog-confirm-delete-D",
            width = 1280,
            height = 800,
            dark = true,
            content = { SurgeConfirmDialog(text = En.confirmDeleteItemFiles, onConfirm = {}, onDismiss = {}) },
            verify = { assertDialogCenterPixel("dialog-confirm-delete-D", DarkSurfaceContainerHigh, En.deleteFiles) },
        )
    }

    /** Clear-history dialog, reached by tapping "Clear history" in `DownloadsScreen`. */
    @Test
    fun clearHistoryDialog() {
        val lightQueue = QueueFixture.build(newStagingDir())
        renderFrame(
            name = "dialog-clear-history-L",
            width = 1280,
            height = 800,
            interact = { onNodeWithText(En.clearHistory).performClick() },
            content = { DownloadsScreen(viewModel = lightQueue.viewModel()) },
            verify = { assertDialogCenterPixel("dialog-clear-history-L", LightSurfaceContainerHigh, En.confirmClearHistory) },
        )
        val darkQueue = QueueFixture.build(newStagingDir())
        renderFrame(
            name = "dialog-clear-history-D",
            width = 1280,
            height = 800,
            dark = true,
            interact = { onNodeWithText(En.clearHistory).performClick() },
            content = { DownloadsScreen(viewModel = darkQueue.viewModel()) },
            verify = { assertDialogCenterPixel("dialog-clear-history-D", DarkSurfaceContainerHigh, En.confirmClearHistory) },
        )
    }

    /** Log-out confirmation, reached from a logged-in `SettingsScreen`. */
    @Test
    fun logOutDialog() {
        val light = SettingsFixture.build(loggedIn = true)
        renderFrame(
            name = "dialog-logout-L",
            width = 1280,
            height = 800,
            interact = { onNodeWithText(En.logOut).performClick() },
            content = { SettingsScreen(viewModel = light.viewModel) },
            verify = { assertDialogCenterPixel("dialog-logout-L", LightSurfaceContainerHigh, En.confirmLogOut) },
        )
        val dark = SettingsFixture.build(dark = true, russian = true, loggedIn = true)
        renderFrame(
            name = "dialog-logout-D",
            width = 1280,
            height = 800,
            dark = true,
            russian = true,
            interact = { onNodeWithText(Ru.logOut).performClick() },
            content = { SettingsScreen(viewModel = dark.viewModel) },
            verify = { assertDialogCenterPixel("dialog-logout-D", DarkSurfaceContainerHigh, Ru.confirmLogOut) },
        )
    }

    /** `TorrentFilesDialog` with a three-folder tree, light and dark. */
    @Test
    fun torrentFilesDialog() {
        renderFrame(
            name = "dialog-torrent-files-L",
            width = 1280,
            height = 800,
            content = { TorrentFilesDialog(files = ChooserFiles, onConfirm = {}, onDismiss = {}) },
            verify = { assertDialogCenterPixel("dialog-torrent-files-L", LightSurfaceContainerHigh, En.chooseFilesTitle) },
        )
        renderFrame(
            name = "dialog-torrent-files-D",
            width = 1280,
            height = 800,
            dark = true,
            content = { TorrentFilesDialog(files = ChooserFiles, onConfirm = {}, onDismiss = {}) },
            verify = { assertDialogCenterPixel("dialog-torrent-files-D", DarkSurfaceContainerHigh, En.chooseFilesTitle) },
        )
    }

    // --- settings ----------------------------------------------------------------

    /** Settings: desktop logged out (EN light), desktop logged in (RU dark), phone (RU light). */
    @Test
    fun settingsRenders() {
        val loggedOut = SettingsFixture.build(loggedIn = false)
        renderFrame(
            name = "settings-desktop-L-EN-loggedout",
            width = 1280,
            height = 800,
            content = { SettingsScreen(viewModel = loggedOut.viewModel) },
        )
        val loggedInDark = SettingsFixture.build(dark = true, russian = true, loggedIn = true)
        renderFrame(
            name = "settings-desktop-D-RU-loggedin",
            width = 1280,
            height = 800,
            dark = true,
            russian = true,
            content = { SettingsScreen(viewModel = loggedInDark.viewModel) },
        )
        val phone = SettingsFixture.build(russian = true, loggedIn = true)
        renderFrame(
            name = "settings-phone-L-RU-loggedin",
            width = 392,
            height = 1400,
            phoneType = true,
            russian = true,
            content = { SettingsScreen(viewModel = phone.viewModel) },
        )
    }

    // --- library & details ---------------------------------------------------------

    /** Downloaded tab with three releases, light English. */
    @Test
    fun libraryRenders() {
        val vm = LibraryViewModel(FakeDownloadedLibrary(LibraryFixtures.releases()))
        renderFrame(
            name = "library-L-EN",
            width = 1280,
            height = 800,
            interact = { awaitUntil("library releases never loaded") { vm.releases.value.size == 3 } },
            content = { LibraryScreen(viewModel = vm) },
        )
    }

    /** Details: the desktop list-detail tier with a selected row, and the phone overlay. */
    @Test
    fun detailsRenders() {
        val desktop = ShellFixture.build(dark = false, russian = false)
        renderFrame(
            name = "details-desktop-L-EN",
            width = 1280,
            height = 800,
            interact = { onNodeWithText(SearchFixtures.rows()[0].title).performClick() },
            content = { RenderedApp(desktop) },
        )
        val phone = ShellFixture.build(dark = false, russian = true)
        renderFrame(
            name = "details-phone-L-RU",
            width = 392,
            height = 1400,
            phoneType = true,
            russian = true,
            interact = { onNodeWithText(SearchFixtures.rows()[0].title).performClick() },
            content = { RenderedApp(phone) },
        )
    }

    // --- fixtures ------------------------------------------------------------------

    /** A torrent-shaped three-folder tree for the chooser dialog render. */
    private val ChooserFiles: List<TorrentFileInfo> = listOf(
        TorrentFileInfo(0, "CD1/01 - Speak To Me.flac", 24_000_000),
        TorrentFileInfo(1, "CD1/02 - Breathe.flac", 26_500_000),
        TorrentFileInfo(2, "CD1/03 - Time.flac", 29_000_000),
        TorrentFileInfo(3, "CD2/01 - Live At Pompeii.flac", 31_000_000),
        TorrentFileInfo(4, "CD2/02 - Encore.flac", 27_500_000),
        TorrentFileInfo(5, "Scans/cover.jpg", 3_200_000),
        TorrentFileInfo(6, "Scans/booklet.pdf", 8_100_000),
    )

    /** Search view model pre-loaded with [rows], awaited Ready before the render composes. */
    private fun readySearchViewModel(rows: List<com.surgemusic.core.model.SearchResultRow>): SearchViewModel {
        val vm = SearchViewModel(
            searchFn = { _, _ -> Result.success(SearchResultPage(rows, start = 0)) },
        )
        vm.onQueryChange("flac")
        vm.search()
        awaitUntil("search never became Ready") { vm.uiState.value is SearchUiState.Ready }
        awaitUntil("fixture rows never classified") { vm.results.value.size == rows.size }
        return vm
    }
}

/**
 * Settings fixture: a `DesktopSettingsStore` on a temp home dir (never the real
 * `~/.surgemusic`) forced to the render's theme/language, an optional saved session, and
 * a validation probe that always succeeds (nothing networked). Manual import stays
 * collapsed — its default state.
 */
private class SettingsFixture(val viewModel: SettingsViewModel) {
    companion object {
        fun build(dark: Boolean = false, russian: Boolean = false, loggedIn: Boolean): SettingsFixture =
            SettingsFixture(
                SettingsViewModel(
                    sessionRepository = InMemorySessionRepository(
                        if (loggedIn) Session("cookie=fixture", "fixture-agent", 1_700_000_000_000) else null,
                    ),
                    settings = tempStore(dark, russian),
                    validateSession = { Result.success(Unit) },
                ),
            )

        /** Desktop settings store on a temp home — the "settings store on temp dirs" seam. */
        fun tempStore(dark: Boolean, russian: Boolean): AppSettings {
            val home: Path = Files.createTempDirectory("surgemusic-render-home")
            val store = DesktopSettingsStore(home)
            store.setThemeMode(if (dark) ThemeMode.DARK else ThemeMode.LIGHT)
            store.setLanguage(if (russian) AppLanguage.RUSSIAN else AppLanguage.ENGLISH)
            return store
        }
    }
}

/**
 * `App`-shell fixture: the five view models + session for one shell render (shell search
 * or details). Search loads the fixture page with rows 0/1 queue-marked from a real,
 * engine-driven queue ("In downloads" / "Downloaded"); downloads holds the six-state
 * queue; the download flow is never armed in a render.
 */
private class ShellFixture(
    val search: SearchViewModel,
    val downloads: DownloadsViewModel,
    val library: LibraryViewModel,
    val settings: SettingsViewModel,
    val flow: DownloadFlowViewModel,
    val session: SessionRepository,
) {
    companion object {
        fun build(dark: Boolean, russian: Boolean): ShellFixture {
            val marks = ShellMarksFixture.build(
                stagingDir = newStagingDir(),
                downloadingTopicId = SearchFixtures.rows()[0].topicId,
                doneTopicId = SearchFixtures.rows()[1].topicId,
            )
            val vm = SearchViewModel(
                searchFn = { _, _ -> Result.success(SearchResultPage(SearchFixtures.rows(), start = 0)) },
                downloads = marks.items,
            )
            vm.onQueryChange("flac")
            vm.search()
            awaitUntil("shell search never became Ready") { vm.uiState.value is SearchUiState.Ready }
            awaitUntil("shell fixture rows never classified") { vm.results.value.size == SearchFixtures.rows().size }
            val session = Session("cookie=fixture", "fixture-agent", 1_700_000_000_000)
            return ShellFixture(
                search = vm,
                downloads = QueueFixture.build(newStagingDir()).viewModel(),
                library = LibraryViewModel(FakeDownloadedLibrary(LibraryFixtures.releases())),
                settings = SettingsViewModel(
                    sessionRepository = InMemorySessionRepository(session),
                    settings = SettingsFixture.tempStore(dark, russian),
                    validateSession = { Result.success(Unit) },
                ),
                flow = DownloadFlowViewModel(
                    prepareFn = { Result.failure(IllegalStateException("render: download flow never armed")) },
                    startFn = { _, _, _ -> Result.success(Unit) },
                ),
                session = InMemorySessionRepository(session),
            )
        }
    }
}

/** Composes the real shell with the fixture's VMs (desktop no-op platform slots). */
@Composable
private fun RenderedApp(fixture: ShellFixture) {
    App(
        searchViewModel = fixture.search,
        downloadsViewModel = fixture.downloads,
        libraryViewModel = fixture.library,
        settingsViewModel = fixture.settings,
        downloadFlowViewModel = fixture.flow,
        sessionRepository = fixture.session,
        loginOverlay = {},
        localeTick = MutableStateFlow(0),
    )
}
