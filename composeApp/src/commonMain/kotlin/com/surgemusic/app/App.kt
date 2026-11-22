package com.surgemusic.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.surgemusic.app.session.SessionRepository
import com.surgemusic.app.ui.back.PlatformBackHandler
import com.surgemusic.app.ui.components.SurgeSnackbarHost
import com.surgemusic.app.ui.components.SurgeWaveformMark
import com.surgemusic.app.ui.components.ScanlineVerticalDivider
import com.surgemusic.app.ui.details.DetailsPanePlaceholder
import com.surgemusic.app.ui.details.DetailsScreen
import com.surgemusic.app.ui.details.DownloadFlowEvent
import com.surgemusic.app.ui.details.DownloadFlowViewModel
import com.surgemusic.app.ui.downloads.DownloadsScreen
import com.surgemusic.app.ui.downloads.DownloadsViewModel
import com.surgemusic.app.ui.downloads.TorrentFilesDialog
import com.surgemusic.app.ui.library.LibraryScreen
import com.surgemusic.app.ui.library.LibraryViewModel
import com.surgemusic.app.ui.search.SearchScreen
import com.surgemusic.app.ui.search.SearchViewModel
import com.surgemusic.app.ui.settings.SettingsScreen
import com.surgemusic.app.ui.settings.SettingsViewModel
import com.surgemusic.app.ui.strings.AppStrings
import com.surgemusic.app.ui.strings.LocalStrings
import com.surgemusic.app.ui.strings.stringsFor
import com.surgemusic.core.downloads.PreparedTorrent
import com.surgemusic.core.model.SearchResultRow
import kotlinx.coroutines.flow.StateFlow

/** Nav tabs; navigation is plain state (no navigation library this phase). */
enum class AppTab(val icon: ImageVector) {
    Search(Icons.Rounded.Search),
    Downloads(Icons.Rounded.Download),
    Downloaded(Icons.Rounded.VideoLibrary),
    Settings(Icons.Rounded.Settings),
    ;

    /** Display label resolved against the active language (re-reads on a language switch). */
    fun label(strings: AppStrings): String = when (this) {
        Search -> strings.tabSearch
        Downloads -> strings.tabDownloads
        Downloaded -> strings.tabDownloaded
        Settings -> strings.tabSettings
    }
}

/** Width at or below which the shell uses a bottom NavigationBar (phones). */
private val CompactBreakpoint = 700.dp

/**
 * Width at or above which the Search tab switches from "details as a full-screen overlay"
 * to a list-detail layout: results list on the left, details in a permanent right pane
 * (tablets in landscape / desktop windows). Between the two breakpoints the shell shows
 * the NavigationRail but keeps the overlay drill-down — the pane pair would be too cramped.
 */
private val ListDetailBreakpoint = 840.dp

/**
 * Adaptive app shell (plan Tasks 4/6/8/9): three tabs, three width tiers —
 * - compact (<700dp): bottom NavigationBar; details drill-down is a full-screen overlay.
 * - medium (700–840dp): NavigationRail; details still a full-screen overlay.
 * - expanded (≥840dp, tablet/desktop): NavigationRail plus a list-detail Search tab —
 *   results on the left, details in an embedded right pane ([DetailsScreen] `embedded`),
 *   with the selected row glowing in the list. The rail and tabs stay usable while
 *   details are open, and the selection persists across tab switches (Gmail-style).
 *
 * [loginOverlay] is a platform slot — androidMain passes [com.surgemusic.app.ui.login.WebViewLoginScreen]
 * (`WebViewLoginScreen` is android-only); it renders over the current tab while the login flow is up.
 * Both the Search tab's "Log in" hero and the Settings tab's "Log in" button raise it.
 *
 * Search-result drill-down: tapping a row lifts the row into [selectedRow]. On compact/
 * medium widths [DetailsScreen] covers the tabs; on expanded widths it renders in the
 * right pane. The Details screen owns the Download button, so [onDownload] is only invoked
 * from there. A failure surfaces two ways — inline on the details screen AND as a long
 * snackbar with a Retry action — so a transient tracker timeout (e.g. `dl.php` socket
 * timeout) is impossible to miss.
 *
 * [onPrepareDownload] and [onStartDownload] are the platform download pipeline in two
 * steps (Task 8; androidMain: fetch .torrent → enqueue → start the foreground service),
 * split by the file chooser: prepare fetches+parses the torrent, start enqueues the
 * user's file selection. They back [DownloadFlowViewModel] — the details download state
 * holder (quality pass D2) that owns prepare → chooser → start and the sticky retry —
 * constructed here and rendered through its flags; this shell only renders the holder's
 * [DownloadFlowEvent]s as snackbars in the active language.
 *
 * [localeTick] is the OS-language-change tick (the shell used to read the global
 * `AppContainer.localeTick` directly — quality pass D2 passes it in like everything else);
 * combined with [SettingsViewModel.language] it re-resolves the active strings.
 *
 * [windowTopInset] is the strip the shell leaves free at the top of the window: on macOS
 * the native title bar is an overlay (see `MacWindowChrome`), so that strip is where the
 * traffic lights live and it is painted in the theme background. It is 0 everywhere else.
 */
@Composable
fun App(
    searchViewModel: SearchViewModel,
    downloadsViewModel: DownloadsViewModel,
    libraryViewModel: LibraryViewModel,
    settingsViewModel: SettingsViewModel,
    sessionRepository: SessionRepository,
    loginOverlay: @Composable (onFinished: (Boolean) -> Unit) -> Unit,
    onPrepareDownload: suspend (SearchResultRow) -> Result<PreparedTorrent>,
    onStartDownload: suspend (SearchResultRow, PreparedTorrent, Set<Int>) -> Result<Unit>,
    localeTick: StateFlow<Int>,
    windowTopInset: Dp = 0.dp,
) {
    var currentTab by remember { mutableStateOf(AppTab.Search) }
    // Per-tab saveable state (search scroll position, list states): keyed by tab in
    // [tabContent] so switching tabs saves/restores instead of dropping it.
    val saveableStateHolder = rememberSaveableStateHolder()
    var showLogin by remember { mutableStateOf(false) }
    var selectedRow by remember { mutableStateOf<SearchResultRow?>(null) }

    val session by sessionRepository.session.collectAsState()
    val themeMode by settingsViewModel.themeMode.collectAsState()
    val language by settingsViewModel.language.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    // Details download flow (prepare → file chooser → start + sticky retry snackbar) as a
    // plain state holder instead of local functions in the composable (quality pass D2):
    // unit-testable and not tied to composition lifetime. The holder is strings-free —
    // it emits [DownloadFlowEvent]s and this shell renders them in the active language —
    // and drives the details pane flags and the file chooser below.
    val downloadFlow = remember { DownloadFlowViewModel(onPrepareDownload, onStartDownload) }
    val flowDownloading by downloadFlow.downloading.collectAsState()
    val flowAdded by downloadFlow.added.collectAsState()
    val flowError by downloadFlow.error.collectAsState()
    val flowPendingSelection by downloadFlow.pendingSelection.collectAsState()

    // Active strings: forced English/Russian, or SYSTEM following the OS locale. Read on
    // every language change so the whole shell re-resolves without a restart. The tick
    // bumps whenever the OS language moves (desktop: DesktopLocaleMonitor polls every 10s;
    // static 0 on android) so SYSTEM follows the OS live — no app restart needed.
    val localeTickState by localeTick.collectAsState()
    val strings = remember(language, localeTickState) { stringsFor(language, systemLanguageIsRussian()) }

    // Snackbar rendering of the holder's events. rememberUpdatedState keeps the language
    // current inside this long-lived collector without restarting it (a snackbar that is
    // mid-show is never cancelled by a language switch). Retry: the holder re-runs the
    // attempt the tapped snackbar came from — a no-op once a newer attempt was armed or
    // the selection moved on.
    val currentStrings by rememberUpdatedState(strings)
    LaunchedEffect(downloadFlow) {
        downloadFlow.events.collect { event ->
            when (event) {
                DownloadFlowEvent.Added -> snackbarHostState.showSnackbar(
                    message = currentStrings.addedToDownloads,
                    duration = SnackbarDuration.Short,
                )
                is DownloadFlowEvent.Failed -> {
                    if (snackbarHostState.showSnackbar(
                            message = currentStrings.downloadFailed(event.detail ?: currentStrings.unknownError),
                            actionLabel = currentStrings.actionRetry,
                            duration = SnackbarDuration.Long,
                        ) == SnackbarResult.ActionPerformed
                    ) {
                        downloadFlow.retry(event.attempt)
                    }
                }
            }
        }
    }

    val openDetails: (SearchResultRow) -> Unit = { row ->
        selectedRow = row
        // The holder re-arms its staleness guard and resets the pane flags for the new row.
        downloadFlow.showTopic(row.topicId)
    }
    val closeDetails = {
        selectedRow = null
        downloadFlow.showTopic(null)
    }
    val openDownloadsFromDetails = {
        closeDetails()
        currentTab = AppTab.Downloads
    }

    SurgeMediaTheme(themeMode = themeMode) {
        CompositionLocalProvider(LocalStrings provides strings) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    // macOS: the native title bar is an overlay, so the shell reserves that
                    // strip at the top and paints it in the theme background — the traffic
                    // lights live there. 0 on every other platform, where the OS insets the
                    // content itself.
                    .background(MaterialTheme.colorScheme.background)
                    .padding(top = windowTopInset),
            ) {
                val compact = maxWidth < CompactBreakpoint
                val twoPane = maxWidth >= ListDetailBreakpoint

                Scaffold(
                    containerColor = MaterialTheme.colorScheme.background,
                    snackbarHost = { SurgeSnackbarHost(hostState = snackbarHostState) },
                    // A full-screen overlay (Details drill-down or the login WebView) would leave the
                    // nav bar visible but its taps masked by the overlay — tabs would switch invisibly.
                    // Hide the bar while either overlay is up. On expanded layouts there is no bottom
                    // bar at all (the rail lives inside the content row).
                    bottomBar = {
                        if (compact && selectedRow == null && !showLogin) {
                            NavigationBar(
                                containerColor = MaterialTheme.colorScheme.background,
                            ) {
                                AppTab.entries.forEach { tab ->
                                    NavigationBarItem(
                                        selected = currentTab == tab,
                                        onClick = { currentTab = tab },
                                        icon = { Icon(tab.icon, contentDescription = tab.label(strings)) },
                                        label = { Text(tab.label(strings)) },
                                        colors = NavigationBarItemDefaults.colors(
                                            selectedIconColor = MaterialTheme.colorScheme.primary,
                                            selectedTextColor = MaterialTheme.colorScheme.primary,
                                            indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        ),
                                    )
                                }
                            }
                        }
                    },
                ) { padding ->
                    // File chooser — an AlertDialog overlays everything (details, tabs, login)
                    // while the user picks which files of the torrent to download.
                    flowPendingSelection?.let { pending ->
                        TorrentFilesDialog(
                            files = pending.prepared.files,
                            onConfirm = { wanted -> downloadFlow.confirmSelection(wanted) },
                            onDismiss = { downloadFlow.dismissSelection() },
                        )
                    }

                    // Login layer — rendered after (over) the tab area in every tier, so its back
                    // handler also composes last and outranks any details handler while login is up.
                    val loginLayer: @Composable () -> Unit = {
                        if (showLogin) {
                            loginOverlay { showLogin = false }
                        }
                        // System back closes the login overlay (same action as its Cancel path),
                        // not the activity behind it.
                        PlatformBackHandler(enabled = showLogin) { showLogin = false }
                    }

                    val tabContent: @Composable () -> Unit = {
                        // SaveableStateProvider keys each tab's rememberSaveable state (e.g. the
                        // search results LazyListState) so scroll positions survive tab switches
                        // instead of being discarded when the tab composable leaves composition.
                        saveableStateHolder.SaveableStateProvider(currentTab) {
                            when (currentTab) {
                                AppTab.Search -> SearchScreen(
                                    viewModel = searchViewModel,
                                    loggedIn = session != null,
                                    selectedTopicId = selectedRow?.topicId,
                                    onShowDetails = openDetails,
                                    onLogin = { showLogin = true },
                                )
                                AppTab.Downloads -> DownloadsScreen(viewModel = downloadsViewModel)
                                AppTab.Downloaded -> LibraryScreen(viewModel = libraryViewModel)
                                AppTab.Settings -> SettingsScreen(
                                    viewModel = settingsViewModel,
                                    onLogin = { showLogin = true },
                                )
                            }
                        }
                    }

                    // Details in either render mode; null selection renders nothing (the expanded
                    // tier substitutes [DetailsPanePlaceholder] beside the list).
                    val detailsContent: @Composable (embedded: Boolean) -> Unit = { embedded ->
                        val row = selectedRow
                        if (row != null) {
                            DetailsScreen(
                                row = row,
                                onBack = closeDetails,
                                onOpenDownloads = openDownloadsFromDetails,
                                downloading = flowDownloading,
                                added = flowAdded,
                                error = flowError,
                                onDownload = { downloadFlow.prepare(row) },
                                embedded = embedded,
                            )
                        }
                    }

                    if (compact) {
                        Box(
                            modifier = Modifier.padding(padding).fillMaxSize(),
                        ) {
                            tabContent()
                            loginLayer()
                            detailsContent(false)
                        }
                    } else {
                        Row(
                            modifier = Modifier.padding(padding).fillMaxSize(),
                        ) {
                            // Rail visibility: on the medium tier a details drill-down is still a
                            // full-screen overlay, so hide the rail while it (or login) is up — it
                            // would otherwise stay interactive beside the overlay and switch tabs
                            // invisibly beneath it (final-review F3). On the expanded tier details
                            // live in a pane next to the rail, so only the login overlay hides it.
                            if (!showLogin && (twoPane || selectedRow == null)) {
                                NavigationRail(
                                    containerColor = Color.Transparent,
                                    // Wrap-content only: the rail's header slot is NOT width-
                                    // constrained (the rail itself is widthIn(min=80dp)), so a
                                    // fillMaxWidth child here would stretch the rail across the
                                    // whole window and leave the content pane zero-width. The
                                    // rail centers this slot horizontally on its own.
                                    header = {
                                        SurgeWaveformMark(
                                            modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
                                        )
                                    },
                                ) {
                                    AppTab.entries.forEach { tab ->
                                        NavigationRailItem(
                                            selected = currentTab == tab,
                                            onClick = { currentTab = tab },
                                            icon = { Icon(tab.icon, contentDescription = tab.label(strings)) },
                                            label = { Text(tab.label(strings)) },
                                            colors = NavigationRailItemDefaults.colors(
                                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                            ),
                                        )
                                    }
                                }
                            }
                            Box(modifier = Modifier.weight(1f)) {
                                if (twoPane && currentTab == AppTab.Search) {
                                    // List-detail: the tab content above IS the Search screen for
                                    // this tab, so it slots straight into the list pane. The
                                    // selection survives tab switches — returning to Search
                                    // restores the pane.
                                    Row(modifier = Modifier.fillMaxSize()) {
                                        Box(modifier = Modifier.weight(0.42f)) {
                                            tabContent()
                                        }
                                        ScanlineVerticalDivider(
                                            modifier = Modifier.padding(vertical = 12.dp),
                                        )
                                        Box(
                                            modifier = Modifier
                                                .weight(0.58f)
                                                .padding(
                                                    start = 8.dp,
                                                    top = 8.dp,
                                                    end = 16.dp,
                                                    bottom = 8.dp,
                                                ),
                                        ) {
                                            if (selectedRow != null) {
                                                detailsContent(true)
                                            } else {
                                                DetailsPanePlaceholder()
                                            }
                                        }
                                    }
                                    loginLayer()
                                } else {
                                    Box(modifier = Modifier.fillMaxSize()) {
                                        tabContent()
                                        loginLayer()
                                        // Medium tier only: the details drill-down is a full-screen
                                        // overlay. On the expanded tier other tabs render plain
                                        // (the selection just waits in the Search pane).
                                        if (!twoPane) {
                                            detailsContent(false)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
