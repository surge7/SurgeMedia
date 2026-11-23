package com.surgemusic.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.surgemusic.core.downloads.DownloadItem
import com.surgemusic.core.downloads.DownloadState
import com.surgemusic.core.model.SearchResultRow
import kotlinx.coroutines.flow.MutableStateFlow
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
 * Crossfade length for the tab switch and the details pane/overlay transitions (quality
 * pass C10) — a subtle fade only: no slides, no layout animation.
 */
private const val TabFadeMillis = 180

/**
 * [rememberSaveable] saver for the details selection (quality pass D1): [SearchResultRow]
 * is a plain data class — neither Parcelable nor Serializable — so it cannot ride an
 * autoSaver through the Android Bundle; the row is flattened to its primitive fields and
 * rebuilt on restore. Typed over the nullable row (`Saver` is invariant): saving null
 * stores nothing, which restores as the initial null. `internal` so the saveable
 * round-trip test exercises the real thing.
 */
internal val SearchResultRowSaver: Saver<SearchResultRow?, Any> = Saver(
    save = { row ->
        row?.let { listOf(it.topicId, it.title, it.forumId, it.forumName, it.sizeBytes, it.seeds, it.leechs, it.dateText) }
    },
    restore = { value ->
        val fields = value as List<Any?>
        SearchResultRow(
            topicId = fields[0] as Long,
            title = fields[1] as String,
            forumId = fields[2] as Long,
            forumName = fields[3] as String,
            sizeBytes = fields[4] as Long,
            seeds = fields[5] as Int,
            leechs = fields[6] as Int,
            dateText = fields[7] as String,
        )
    },
)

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
 * [downloadFlowViewModel] is [DownloadFlowViewModel], the details download state holder
 * (quality pass D2) that owns the platform download pipeline — prepare → chooser → start
 * (androidMain: fetch .torrent → enqueue → start the foreground service) — and the sticky
 * retry. Since quality pass D1 it is a container-level process singleton that closes over
 * `AppContainer.prepare` / `AppContainer.startDownload` inside each platform's
 * `AppContainer` (this shell no longer receives the pipeline functions), so an in-flight
 * prepare/start — and the multi-file chooser parked in
 * [DownloadFlowViewModel.pendingSelection] — survive the recreation a configuration
 * change causes; this shell only renders the holder's [DownloadFlowEvent]s as snackbars
 * in the active language.
 *
 * [localeTick] is the OS-language-change tick (the shell used to read the global
 * `AppContainer.localeTick` directly — quality pass D2 passes it in like everything else);
 * combined with [SettingsViewModel.language] it re-resolves the active strings.
 *
 * [windowTopInset] is the strip the shell leaves free at the top of the window: on macOS
 * the native title bar is an overlay (see `MacWindowChrome`), so that strip is where the
 * traffic lights live and it is painted in the theme background. It is 0 everywhere else.
 *
 * [focusSearchTick] is the desktop focus-search shortcut (quality pass D5): Main.kt bumps
 * it on Cmd/Ctrl+K (window-level key handler) and this shell switches to the Search tab and
 * arms the pending query-focus flag — [SearchScreen] focuses the query field once composed
 * and consumes the flag, so returning to the tab later does not re-focus it (finish phase).
 * The request only passes through while the field is actually reachable (fix round 1): no
 * login layer up and no details overlay covering the list — otherwise the flag stays armed
 * and is honoured once the covering layer closes.
 * [backTick] is the desktop
 * Escape-as-back key: this shell routes it through its own back state — dismiss the login
 * overlay first (it outranks details, mirroring the back-handler composition order),
 * close the details drill-down next, nothing at the top level. Android passes neither and
 * gets the no-op defaults.
 *
 * [notificationsPromptTick] / [mediaPromptTick] are the Android permission rationales
 * (quality pass D6): androidMain's MainActivity bumps a tick at the moment its system
 * permission dialog actually launches — notifications with the first queued download,
 * media reads on Downloaded-tab entry — and this shell renders the matching one-line
 * explanation through the shared snackbar host in the active language (the dialog covers
 * the screen while up; a Long-duration snackbar is still readable after it closes).
 * Desktop passes the no-op defaults. [onDownloadedTabOpened] is the Downloaded tab's
 * entry hook: androidMain passes the media-permission request (asked when the tab needs
 * it), desktop passes nothing.
 */

/** No-op ticks for callers without the desktop window shortcuts (androidMain). */
private val NoSearchFocusTick: StateFlow<Int> = MutableStateFlow(0)
private val NoBackTick: StateFlow<Int> = MutableStateFlow(0)

/** No-op tick for callers without the permission prompts (desktop, quality pass D6). */
private val NoPromptTick: StateFlow<Int> = MutableStateFlow(0)

/**
 * DONE-state item ids — the Downloaded tab's live-refresh diff key (quality pass D7c):
 * only a NEW id entering DONE triggers a refresh; the seen-set seeds from the queue as
 * it stands when observation starts, so restored DONE history never counts.
 */
internal fun doneIds(items: List<DownloadItem>): Set<String> =
    items.mapNotNull { if (it.state == DownloadState.DONE) it.request.id else null }.toSet()

/** [doneIds] of [items] minus [seen] — the completions to react to (quality pass D7c). */
internal fun newlyDone(seen: Set<String>, items: List<DownloadItem>): Set<String> =
    doneIds(items) - seen

@Composable
fun App(
    searchViewModel: SearchViewModel,
    downloadsViewModel: DownloadsViewModel,
    libraryViewModel: LibraryViewModel,
    settingsViewModel: SettingsViewModel,
    downloadFlowViewModel: DownloadFlowViewModel,
    sessionRepository: SessionRepository,
    loginOverlay: @Composable (onFinished: (Boolean) -> Unit) -> Unit,
    localeTick: StateFlow<Int>,
    windowTopInset: Dp = 0.dp,
    focusSearchTick: StateFlow<Int> = NoSearchFocusTick,
    backTick: StateFlow<Int> = NoBackTick,
    notificationsPromptTick: StateFlow<Int> = NoPromptTick,
    mediaPromptTick: StateFlow<Int> = NoPromptTick,
    onDownloadedTabOpened: (() -> Unit)? = null,
) {
    // Navigation state as saveable (quality pass D1): the manifest declares no
    // configChanges, so a rotation / dark-mode / font-scale change recreates the activity
    // and rebuilds this composition — rememberSaveable carries the tab and the details
    // selection across it. showLogin stays plain remember on purpose: the login WebView's
    // session state does not survive recreation, so a restored overlay would be a dead
    // end — dropping back to the tab is the cleaner outcome.
    var currentTab by rememberSaveable { mutableStateOf(AppTab.Search) }
    var selectedRow by rememberSaveable(stateSaver = SearchResultRowSaver) {
        mutableStateOf<SearchResultRow?>(null)
    }
    // Per-tab saveable state (search scroll position, list states): keyed by tab in
    // [tabContent] so switching tabs saves/restores instead of dropping it.
    val saveableStateHolder = rememberSaveableStateHolder()
    var showLogin by remember { mutableStateOf(false) }

    // Focus-search (quality pass D5): armed by the Cmd/Ctrl+K collector below, consumed by
    // [SearchScreen] once the query field took focus. Plain remember — re-focusing after a
    // recreation is not meaningful — and deliberately separate from the tick itself, which
    // a StateFlow replays on every recomposition.
    var pendingQueryFocus by remember { mutableStateOf(false) }

    // Last shown details row (quality pass C10): the compact/medium overlay keeps painting
    // it while its fade-out runs — see [closeDetails] below.
    var closingRow by remember { mutableStateOf<SearchResultRow?>(null) }

    // Overlay presence (fix round 1): the compact/medium details overlay's visibility state,
    // hoisted out of the overlay composable so the nav chrome can gate on "visible or still
    // animating" (`current || target`) instead of `selectedRow == null` — the bar/rail must
    // not pop back mid-exit and re-layout the still-visible overlay, nor hide late on open.
    // The shell body keeps `target` synced with the selection; [overlayLayer] below drives
    // the fade itself. `AnimatedVisibility` composes its content exactly while
    // `current || target` is true, so the gates below cover precisely the fade's lifetime.
    val overlayPresence = remember { MutableTransitionState(false) }

    val session by sessionRepository.session.collectAsState()
    val themeMode by settingsViewModel.themeMode.collectAsState()
    val language by settingsViewModel.language.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    // Live refresh for the Downloaded tab (quality pass D7c): bumped once per observed
    // DONE transition while the tab is visible; [LibraryScreen] collects it and re-reads
    // the library — a finished download lands in the list without a manual Refresh or a
    // tab switch.
    val libraryRefreshTick = remember { MutableStateFlow(0) }

    // Details download flow (prepare → file chooser → start + sticky retry snackbar):
    // [DownloadFlowViewModel], the plain state holder of quality pass D2 — strings-free,
    // it emits [DownloadFlowEvent]s and this shell renders them in the active language —
    // lifted to the DI container for D1, so the in-flight prepare/start and the parked
    // chooser outlive a recreation. Drives the details pane flags and the chooser below.
    val downloadFlow = downloadFlowViewModel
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
        closingRow = row
    }
    // The overlay's fade-out (quality pass C10) must keep painting the row just closed —
    // [selectedRow] is already null the moment it closes, so the exit would otherwise go
    // blank. Holding the row here keeps the close paths (back button, Escape,
    // open-downloads) covered; a fresh open replaces it through [selectedRow]. The
    // `?: closingRow` (fix round 1): DetailsScreen stays composed — and hit-testable —
    // while the exit fade runs, so a second close inside that window re-enters here with
    // [selectedRow] already null; keeping the held row prevents the overlay from popping
    // blank mid-fade.
    val closeDetails = {
        closingRow = selectedRow ?: closingRow
        selectedRow = null
    }
    val openDownloadsFromDetails = {
        closeDetails()
        currentTab = AppTab.Downloads
    }

    // The holder's staleness guard follows the open details topic — driven by the state
    // itself so it re-arms (and resets the pane flags) on in-session open/close AND after
    // a recreation restored [selectedRow], where no open/close ever ran (quality pass D1).
    LaunchedEffect(selectedRow?.topicId) {
        downloadFlow.showTopic(selectedRow?.topicId)
    }

    // Focus-search shortcut (desktop, quality pass D5): each Cmd/Ctrl+K from Main.kt's
    // window-level key handler lands here as a tick, lands the shell on the Search tab and
    // arms [pendingQueryFocus] — SearchScreen focuses the query field once composed and
    // consumes the flag, so coming back to the tab later does not re-focus the field.
    // Idempotent when already on Search (the field focuses at once); the open details
    // selection survives (Gmail-style).
    LaunchedEffect(focusSearchTick) {
        focusSearchTick.collect {
            currentTab = AppTab.Search
            pendingQueryFocus = true
        }
    }

    // Escape as back (desktop, quality pass D5): each Escape from Main.kt's window-level
    // key handler lands here. Order mirrors the back-handler composition contract: the
    // login overlay outranks the details drill-down (App renders login's handler last on
    // Android), and at the top level back does nothing. An Escape typed while a dialog
    // (file chooser, quit confirm) is up never reaches the window — dialogs are separate
    // windows that dismiss on their own Escape.
    LaunchedEffect(backTick) {
        backTick.collect {
            when {
                showLogin -> showLogin = false
                selectedRow != null -> closeDetails()
            }
        }
    }

    // Permission rationales (Android, quality pass D6): MainActivity bumps each tick the
    // moment it actually launches the matching system dialog, so a prompt is never
    // unexplained; the line renders through the shared snackbar host in the active
    // language (Long: still visible after the dialog closes). Initial 0 and desktop
    // no-ops are filtered by the guard.
    LaunchedEffect(notificationsPromptTick) {
        notificationsPromptTick.collect { tick ->
            if (tick > 0) snackbarHostState.showSnackbar(
                message = currentStrings.permissionNotificationsRationale,
                duration = SnackbarDuration.Long,
            )
        }
    }
    LaunchedEffect(mediaPromptTick) {
        mediaPromptTick.collect { tick ->
            if (tick > 0) snackbarHostState.showSnackbar(
                message = currentStrings.permissionMediaRationale,
                duration = SnackbarDuration.Long,
            )
        }
    }

    // Downloaded-tab entry (quality pass D6): the media-read permission is requested here,
    // when the tab needs it — a no-op where the hook is not installed (desktop, and after
    // the once-per-install prompt has fired).
    LaunchedEffect(currentTab) {
        if (currentTab == AppTab.Downloaded) onDownloadedTabOpened?.invoke()
    }

    // Downloaded-tab live refresh (quality pass D7c): while the tab is visible, observe
    // the download queue for items newly landing in DONE and bump the screen's refresh
    // tick. The seen-set seeds from the queue as observation starts, so restored DONE
    // history (and an already-finished item at tab entry — the entry refresh covers it)
    // never triggers; leaving the tab cancels the collector.
    LaunchedEffect(currentTab) {
        if (currentTab != AppTab.Downloaded) return@LaunchedEffect
        var seen = doneIds(downloadsViewModel.items.value)
        downloadsViewModel.items.collect { list ->
            val fresh = newlyDone(seen, list)
            seen = doneIds(list)
            if (fresh.isNotEmpty()) libraryRefreshTick.value += 1
        }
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

                // Keep the overlay presence in sync on every tier (also after a resize):
                // `target` follows the selection everywhere, and [overlayLayer] below is
                // composed on every tier (rendering nothing on the expanded one), so the
                // fade machinery always has a driver — `current` never goes stale.
                overlayPresence.targetState = selectedRow != null
                // The chrome gate: hidden while the overlay is up *or still fading*
                // (`current || target`), shown only once the fade has fully settled.
                val overlayShown = overlayPresence.currentState || overlayPresence.targetState

                Scaffold(
                    containerColor = MaterialTheme.colorScheme.background,
                    snackbarHost = { SurgeSnackbarHost(hostState = snackbarHostState) },
                    // A full-screen overlay (Details drill-down or the login WebView) would leave the
                    // nav bar visible but its taps masked by the overlay — tabs would switch invisibly.
                    // Hide the bar while either overlay is up — and through the details overlay's
                    // whole fade (in and out) via [overlayShown], so the bar never pops back
                    // mid-fade and re-lays the still-visible overlay into a shorter area (fix
                    // round 1). On expanded layouts there is no bottom bar at all (the rail lives
                    // inside the content row).
                    bottomBar = {
                        if (compact && !overlayShown && !showLogin) {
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
                        // Subtle tab-change transition (quality pass C10): a ~180ms crossfade,
                        // no slides and no layout animation. SaveableStateProvider keys on the
                        // crossfade lambda's [tab] — each tab's rememberSaveable state (e.g. the
                        // search results LazyListState) keeps saving/restoring across switches
                        // (finding D1) while both sides of the fade are composed.
                        Crossfade(
                            targetState = currentTab,
                            animationSpec = tween(TabFadeMillis),
                            label = "app-tab",
                        ) { tab ->
                            saveableStateHolder.SaveableStateProvider(tab) {
                                when (tab) {
                                    AppTab.Search -> SearchScreen(
                                        viewModel = searchViewModel,
                                        loggedIn = session != null,
                                        selectedTopicId = selectedRow?.topicId,
                                        onShowDetails = openDetails,
                                        onLogin = { showLogin = true },
                                        // Focus-search only lands when the field is actually
                                        // reachable (fix round 1): no login layer over the
                                        // screen, and no details overlay covering the list —
                                        // the expanded tier keeps the list visible beside the
                                        // details pane, so it always qualifies. While covered,
                                        // the flag simply stays armed and the request is
                                        // honoured once the covering layer closes.
                                        requestQueryFocus = pendingQueryFocus &&
                                            !showLogin && (selectedRow == null || twoPane),
                                        onQueryFocusHandled = { pendingQueryFocus = false },
                                    )
                                    AppTab.Downloads -> DownloadsScreen(viewModel = downloadsViewModel)
                                    AppTab.Downloaded -> LibraryScreen(
                                        viewModel = libraryViewModel,
                                        // Live refresh (quality pass D7c): the tab-observer
                                        // above bumps this per DONE transition.
                                        refreshTick = libraryRefreshTick,
                                    )
                                    AppTab.Settings -> SettingsScreen(
                                        viewModel = settingsViewModel,
                                        onLogin = { showLogin = true },
                                    )
                                }
                            }
                        }
                    }

                    // Details in the expanded pane (C10): a crossfade between the
                    // placeholder and a selected row (and between rows). The compact/medium
                    // drill-down lives in [overlayLayer] below. No slides, no layout
                    // animation.
                    val detailsPane: @Composable () -> Unit = {
                        Crossfade(
                            targetState = selectedRow,
                            animationSpec = tween(TabFadeMillis),
                            label = "detail-pane",
                        ) { row ->
                            if (row == null) {
                                DetailsPanePlaceholder()
                            } else {
                                DetailsScreen(
                                    row = row,
                                    onBack = closeDetails,
                                    onOpenDownloads = openDownloadsFromDetails,
                                    downloading = flowDownloading,
                                    added = flowAdded,
                                    error = flowError,
                                    onDownload = { downloadFlow.prepare(row) },
                                    embedded = true,
                                )
                            }
                        }
                    }

                    // Compact/medium details overlay (C10 + fix round 1): fades in and out
                    // around the hoisted [overlayPresence] — the state the nav chrome gates
                    // on, so it reappears only after this exit fade has fully settled — and
                    // holds [closingRow] so the exit keeps painting the row that was just
                    // closed (selectedRow is already null the moment it closes). Composed on
                    // EVERY tier: on the expanded tier the content renders nothing (details
                    // live in the pane beside the list), but the fade machinery keeps the
                    // presence state driven, so a resize across tiers can never leave a
                    // stale `current` behind.
                    val overlayLayer: @Composable () -> Unit = {
                        AnimatedVisibility(
                            visibleState = overlayPresence,
                            enter = fadeIn(animationSpec = tween(TabFadeMillis)),
                            exit = fadeOut(animationSpec = tween(TabFadeMillis)),
                        ) {
                            if (!twoPane) {
                                (selectedRow ?: closingRow)?.let { row ->
                                    DetailsScreen(
                                        row = row,
                                        onBack = closeDetails,
                                        onOpenDownloads = openDownloadsFromDetails,
                                        downloading = flowDownloading,
                                        added = flowAdded,
                                        error = flowError,
                                        onDownload = { downloadFlow.prepare(row) },
                                        embedded = false,
                                    )
                                }
                            }
                        }
                    }

                    if (compact) {
                        Box(
                            modifier = Modifier.padding(padding).fillMaxSize(),
                        ) {
                            tabContent()
                            loginLayer()
                            overlayLayer()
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
                            if (!showLogin && (twoPane || !overlayShown)) {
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
                                            // The embedded crossfade inside covers the
                                            // placeholder ↔ row and row ↔ row fades (C10).
                                            detailsPane()
                                        }
                                    }
                                    loginLayer()
                                    // [overlayLayer] paints nothing on this tier — it just
                                    // keeps the overlay presence state driven (fix round 1).
                                    overlayLayer()
                                } else {
                                    Box(modifier = Modifier.fillMaxSize()) {
                                        tabContent()
                                        loginLayer()
                                        // [overlayLayer] self-gates: it paints only on the
                                        // compact/medium tiers (a details drill-down is a
                                        // full-screen overlay there), and on the expanded
                                        // tier it renders nothing — it just keeps the overlay
                                        // presence state driven for the chrome gate above
                                        // (the selection waits in the Search pane).
                                        overlayLayer()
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
