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
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.BeforeClass

/**
 * Offscreen render matrix (task FD): every plan screen composed with fakes inside a sized
 * frame, captured to `composeApp/build/reports/ui-renders/<name>.png` via the desktop
 * UI-test scene, and — for the two plan findings — asserted:
 * - C5: every dialog render's container is filled with the C5 palette's dialog colour —
 *   the literals `0xFFEAEEF7` / `0xFF232D4A`, checked on text-independent fill pixels
 *   ([assertDialogContainerColor]);
 * - C7: in the phone-width Russian Downloads render, every action label — the cards' and
 *   the header's — is a single text line and appears exactly as often as the queue offers
 *   it ([assertDownloadActionLabels]).
 *
 * Doubles as a render smoke test: composing every screen with fake data must not throw.
 * Nothing here reaches the real `~/.surgemusic` or the network: each test gets one JVM
 * temp root, every settings-store home is created under it, and [tearDown] closes what the
 * test opened and deletes the root — on failure too. The suite also starts from an empty
 * render directory ([clearRenders]).
 */
class AppOffscreenRenderTest {

    /** This test's temp root — one per test, created by [setUp] and deleted by [tearDown]. */
    private lateinit var tempRoot: Path

    /** What this test opened; [tearDown] closes it, last-opened first. */
    private val opened = mutableListOf<AutoCloseable>()

    @BeforeTest
    fun setUp() {
        tempRoot = Files.createTempDirectory("surgemusic-render")
    }

    @AfterTest
    fun tearDown() {
        // Closables first — a manager's coroutines must not outlive the root — the root last.
        opened.asReversed().forEach { it.close() }
        opened.clear()
        tempRoot.toFile().deleteRecursively()
        check(!Files.exists(tempRoot)) { "render temp root outlived its test: $tempRoot" }
    }

    /** A fresh settings-store home under this test's temp root (never the real `~/.surgemusic`). */
    private fun newHome(): Path = Files.createTempDirectory(tempRoot, "home")

    // --- shell -------------------------------------------------------------------

    /** `App` at 1280×800, Search tab, logged in, 8 fixture rows, rows 0/1 queue-marked. */
    @Test
    fun shellSearchDesktop() {
        // Fixtures are built (and their async states awaited) OUTSIDE composition: awaiting
        // a Main-dispatched view model inside the content lambda deadlocks the scene.
        val light = ShellFixture.build(home = newHome(), dark = false, russian = false).also(opened::add)
        renderFrame(
            name = "shell-search-desktop-L-EN",
            width = 1280,
            height = 800,
            content = { RenderedApp(light) },
        )
        val dark = ShellFixture.build(home = newHome(), dark = true, russian = true).also(opened::add)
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
     * "Pause all" header present. Carries the C7 assertion: every action label, the header's
     * included, is one text line and appears exactly [PhoneQueueActions] times.
     */
    @Test
    fun downloadsPhone() {
        val queue = QueueFixture.build(longDownloadingTitle = true).also(opened::add)
        val titles = queue.items.value.map { it.request.title }
        renderFrame(
            name = "downloads-phone-L-RU",
            width = 392,
            height = 1400,
            phoneType = true,
            russian = true,
            content = { DownloadsScreen(viewModel = queue.viewModel()) },
            verify = {
                assertDownloadActionLabels(
                    name = "downloads-phone-L-RU",
                    width = 392,
                    titles = titles,
                    expected = PhoneQueueActions,
                )
            },
        )
    }

    /** The same six-card queue at 1280×800, English dark, desktop typography. */
    @Test
    fun downloadsDesktop() {
        val queue = QueueFixture.build().also(opened::add)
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
            verify = { assertDialogContainerColor("dialog-confirm-delete-L", LightSurfaceContainerHigh, En.deleteFiles) },
        )
        renderFrame(
            name = "dialog-confirm-delete-D",
            width = 1280,
            height = 800,
            dark = true,
            content = { SurgeConfirmDialog(text = En.confirmDeleteItemFiles, onConfirm = {}, onDismiss = {}) },
            verify = { assertDialogContainerColor("dialog-confirm-delete-D", DarkSurfaceContainerHigh, En.deleteFiles) },
        )
    }

    /** Clear-history dialog, reached by tapping "Clear history" in `DownloadsScreen`. */
    @Test
    fun clearHistoryDialog() {
        val lightQueue = QueueFixture.build().also(opened::add)
        renderFrame(
            name = "dialog-clear-history-L",
            width = 1280,
            height = 800,
            interact = { onNodeWithText(En.clearHistory).performClick() },
            content = { DownloadsScreen(viewModel = lightQueue.viewModel()) },
            verify = { assertDialogContainerColor("dialog-clear-history-L", LightSurfaceContainerHigh, En.confirmClearHistory) },
        )
        val darkQueue = QueueFixture.build().also(opened::add)
        renderFrame(
            name = "dialog-clear-history-D",
            width = 1280,
            height = 800,
            dark = true,
            interact = { onNodeWithText(En.clearHistory).performClick() },
            content = { DownloadsScreen(viewModel = darkQueue.viewModel()) },
            verify = { assertDialogContainerColor("dialog-clear-history-D", DarkSurfaceContainerHigh, En.confirmClearHistory) },
        )
    }

    /** Log-out confirmation, reached from a logged-in `SettingsScreen`. */
    @Test
    fun logOutDialog() {
        val light = SettingsFixture.build(home = newHome(), loggedIn = true)
        renderFrame(
            name = "dialog-logout-L",
            width = 1280,
            height = 800,
            interact = { onNodeWithText(En.logOut).performClick() },
            content = { SettingsScreen(viewModel = light.viewModel) },
            verify = { assertDialogContainerColor("dialog-logout-L", LightSurfaceContainerHigh, En.confirmLogOut) },
        )
        val dark = SettingsFixture.build(home = newHome(), dark = true, russian = true, loggedIn = true)
        renderFrame(
            name = "dialog-logout-D",
            width = 1280,
            height = 800,
            dark = true,
            russian = true,
            interact = { onNodeWithText(Ru.logOut).performClick() },
            content = { SettingsScreen(viewModel = dark.viewModel) },
            verify = { assertDialogContainerColor("dialog-logout-D", DarkSurfaceContainerHigh, Ru.confirmLogOut) },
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
            verify = { assertDialogContainerColor("dialog-torrent-files-L", LightSurfaceContainerHigh, En.chooseFilesTitle) },
        )
        renderFrame(
            name = "dialog-torrent-files-D",
            width = 1280,
            height = 800,
            dark = true,
            content = { TorrentFilesDialog(files = ChooserFiles, onConfirm = {}, onDismiss = {}) },
            verify = { assertDialogContainerColor("dialog-torrent-files-D", DarkSurfaceContainerHigh, En.chooseFilesTitle) },
        )
    }

    // --- settings ----------------------------------------------------------------

    /** Settings: desktop logged out (EN light), desktop logged in (RU dark), phone (RU light). */
    @Test
    fun settingsRenders() {
        val loggedOut = SettingsFixture.build(home = newHome(), loggedIn = false)
        renderFrame(
            name = "settings-desktop-L-EN-loggedout",
            width = 1280,
            height = 800,
            content = { SettingsScreen(viewModel = loggedOut.viewModel) },
        )
        val loggedInDark = SettingsFixture.build(home = newHome(), dark = true, russian = true, loggedIn = true)
        renderFrame(
            name = "settings-desktop-D-RU-loggedin",
            width = 1280,
            height = 800,
            dark = true,
            russian = true,
            content = { SettingsScreen(viewModel = loggedInDark.viewModel) },
        )
        val phone = SettingsFixture.build(home = newHome(), russian = true, loggedIn = true)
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
        val desktop = ShellFixture.build(home = newHome(), dark = false, russian = false).also(opened::add)
        renderFrame(
            name = "details-desktop-L-EN",
            width = 1280,
            height = 800,
            interact = { onNodeWithText(SearchFixtures.rows()[0].title).performClick() },
            content = { RenderedApp(desktop) },
        )
        val phone = ShellFixture.build(home = newHome(), dark = false, russian = true).also(opened::add)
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

    /**
     * How often each action label must appear in [downloadsPhone]'s render — the queue has
     * one item per state, so the counts follow from [QueueFixture]: Pause — the DOWNLOADING
     * card. Resume — the PAUSED card. Add files — only the PAUSED card, the one item
     * enqueued with a partial file selection. Cancel — every active card (DOWNLOADING,
     * PAUSED, QUEUED). Remove — every terminal card (DONE, FAILED, CANCELLED). Delete files —
     * the DONE card. Header: Pause all, because something is downloading; Clear history and
     * Delete all files — once each. Header first, then cards, so a failure names the header.
     */
    private val PhoneQueueActions: Map<String, Int> = linkedMapOf(
        Ru.pauseAll to 1,
        Ru.clearHistory to 1,
        Ru.deleteAllFiles to 1,
        Ru.pause to 1,
        Ru.resume to 1,
        Ru.addFiles to 1,
        Ru.cancel to 3,
        Ru.remove to 3,
        Ru.deleteFiles to 1,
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

    private companion object {
        /**
         * The render suite starts from an empty directory, so an image left by a previous
         * run can never be mistaken for a fresh one. Once per class, not per test — every
         * test's images must outlive the other tests — so a second render test class would
         * have to share this hook rather than add one of its own.
         */
        @BeforeClass
        @JvmStatic
        fun clearRenders() = clearRenderDir()
    }
}

/**
 * Settings fixture: a `DesktopSettingsStore` on [home] — a fresh directory under the test's
 * temp root, never the real `~/.surgemusic` — forced to the render's theme/language, an
 * optional saved session, and a validation probe that always succeeds (nothing networked).
 * Manual import stays collapsed — its default state. Nothing to close: `AppSettings` defines
 * no `close()` (the store flushes to disk on a daemon thread of its own).
 */
private class SettingsFixture(val viewModel: SettingsViewModel) {
    companion object {
        fun build(home: Path, dark: Boolean = false, russian: Boolean = false, loggedIn: Boolean): SettingsFixture =
            SettingsFixture(
                SettingsViewModel(
                    sessionRepository = InMemorySessionRepository(
                        if (loggedIn) Session("cookie=fixture", "fixture-agent", 1_700_000_000_000) else null,
                    ),
                    settings = tempStore(home, dark, russian),
                    validateSession = { Result.success(Unit) },
                ),
            )

        /** Desktop settings store on the given temp home — the "settings store on temp dirs" seam. */
        fun tempStore(home: Path, dark: Boolean, russian: Boolean): AppSettings {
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
 * queue; the download flow is never armed in a render. [close] tears both queues down.
 */
private class ShellFixture(
    val search: SearchViewModel,
    val downloads: DownloadsViewModel,
    val library: LibraryViewModel,
    val settings: SettingsViewModel,
    val flow: DownloadFlowViewModel,
    val session: SessionRepository,
    private val marks: ShellMarksFixture,
    private val queue: QueueFixture,
) : AutoCloseable {
    override fun close() {
        queue.close()
        marks.close()
    }

    companion object {
        fun build(home: Path, dark: Boolean, russian: Boolean): ShellFixture {
            val marks = ShellMarksFixture.build(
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
            val queue = QueueFixture.build()
            val session = Session("cookie=fixture", "fixture-agent", 1_700_000_000_000)
            return ShellFixture(
                search = vm,
                downloads = queue.viewModel(),
                library = LibraryViewModel(FakeDownloadedLibrary(LibraryFixtures.releases())),
                settings = SettingsViewModel(
                    sessionRepository = InMemorySessionRepository(session),
                    settings = SettingsFixture.tempStore(home, dark, russian),
                    validateSession = { Result.success(Unit) },
                ),
                flow = DownloadFlowViewModel(
                    prepareFn = { Result.failure(IllegalStateException("render: download flow never armed")) },
                    startFn = { _, _, _ -> Result.success(Unit) },
                ),
                session = InMemorySessionRepository(session),
                marks = marks,
                queue = queue,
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
