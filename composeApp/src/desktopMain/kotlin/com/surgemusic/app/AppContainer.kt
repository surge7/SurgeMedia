package com.surgemusic.app

import com.surgemusic.app.downloads.DesktopDownloadMover
import com.surgemusic.app.downloads.DesktopFileCleaner
import com.surgemusic.app.downloads.DesktopFinalizer
import com.surgemusic.app.downloads.DesktopQueuePersistence
import com.surgemusic.app.downloads.DesktopRevealer
import com.surgemusic.app.locale.DesktopLocaleMonitor
import com.surgemusic.app.network.DesktopNetworkMonitor
import com.surgemusic.app.session.FileSessionStore
import com.surgemusic.app.session.SessionRepository
import com.surgemusic.app.session.SessionVaults
import com.surgemusic.app.settings.DesktopSettingsStore
import com.surgemusic.app.settings.DirectoryPicker
import com.surgemusic.app.downloads.DesktopLibrary
import com.surgemusic.app.tracker.TrackerAppFactory
import com.surgemusic.app.ui.details.DownloadFlowViewModel
import com.surgemusic.app.ui.downloads.DownloadsViewModel
import com.surgemusic.app.ui.search.SearchViewModel
import com.surgemusic.app.ui.library.LibraryViewModel
import com.surgemusic.app.ui.settings.SettingsViewModel
import com.surgemusic.app.ui.strings.stringsFor
import com.surgemusic.core.downloads.DownloadManager
import com.surgemusic.core.downloads.DownloadState
import com.surgemusic.core.downloads.PreparedTorrent
import com.surgemusic.core.diag.SurgeLog
import com.surgemusic.core.diag.redactUrls
import com.surgemusic.core.engine.TorrentEngine
import com.surgemusic.core.model.SearchQuery
import com.surgemusic.core.model.SearchResultRow
import com.surgemusic.core.tracker.TrackerClient
import com.surgemusic.core.tracker.jvm.RutrackerClient
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Manual DI on desktop (plan Task 6) — the jvm twin of androidMain's [AppContainer]:
 * lazy singletons shared by all screens, with the platform-agnostic members
 * ([trackerClient], [prepare], [startDownload], [validateSession]) delegating to
 * [TrackerAppFactory]. `engine`, `sessionStore`, `settings`, the search/downloads/
 * settings view models, `downloadManager` and the search→download pipeline are wired.
 *
 * Desktop v1 differences from android (by design): there is no `DownloadService` —
 * downloads run in-process, so the queue lives (and pauses) only while the app does, and
 * nothing starts a foreground notification. The Wi-Fi-only setting is enforced through
 * [startNetworkGate] (the [DesktopNetworkMonitor] poll loop), the desktop twin of
 * androidMain's NetworkGate pipeline.
 */
actual object AppContainer {

    /**
     * Torrent engine, desktop (quality pass D4): the concrete engine is [AsyncTorrentEngine] —
     * JLibTorrentEngine's constructor starts the native libtorrent session (measured
     * ~0.3–1 s cold, ~10 ms warm), and the container's old `by lazy` was first touched
     * during the first composition on the AWT event thread (the `App()` argument chain:
     * downloadsViewModel → downloadManager → engine), stalling the first frame by the
     * whole construction. The proxy constructs instantly and starts the real engine on
     * Dispatchers.IO; callers gate on it — suspending in [prepare]/[startDownload], on
     * the manager's Dispatchers.Default workers for the queue pump, and (bounded ≤ the
     * remaining construction, only within the first second after launch) on the UI
     * thread for the Downloads tab's pause/cancel/remove pass-throughs. Android prewarms
     * instead (MainActivity.onCreate).
     */
    private val engineAsync = AsyncTorrentEngine()

    /** The [TorrentEngine] seam — the async proxy of [engineAsync]. */
    val engine: TorrentEngine get() = engineAsync

    /**
     * Session persistence (Task 6; android uses KeystoreSessionStore): OS credential vault
     * when the host has one (DPAPI / Keychain / secret-tool), 0600 plaintext file as the
     * fallback — see [FileSessionStore].
     */
    val sessionStore: SessionRepository by lazy { FileSessionStore(vault = SessionVaults.create()) }

    /** Properties-backed StateFlows (Task 6; android uses SettingsStore over SharedPreferences). */
    val settings: DesktopSettingsStore by lazy { DesktopSettingsStore() }

    /** Backing tick for [localeTick]; bumped by [localeMonitor] on an OS-language change. */
    private val localeTickState = MutableStateFlow(0)

    /** OS-language-change tick (see the commonMain expect declaration). */
    actual val localeTick: StateFlow<Int> get() = localeTickState

    /**
     * OS-language watcher feeding [localeTick]: started at desktop startup (Main.kt) and
     * stopped from its shutdown hook — the container just hosts the pair.
     */
    private val localeMonitor by lazy { DesktopLocaleMonitor(localeTickState) }

    /** Starts the OS-language poll loop (desktop startup; see [DesktopLocaleMonitor]). */
    fun startLocaleMonitor() = localeMonitor.start()

    /** Stops the OS-language poll loop (shutdown hook — no exit path leaks it). */
    fun stopLocaleMonitor() = localeMonitor.stop()

    /**
     * Wi-Fi gate, desktop: combines [DesktopNetworkMonitor]'s default-route sampling with
     * the `wifiOnly` setting and pauses/resumes the queue — the same pause-and-track /
     * resume-only-what-we-paused contract as androidMain's NetworkGate, so a manual pause
     * survives network changes and only gate-paused items come back automatically. An
     * unknown probe (null) counts as unmetered: never block downloads on our own
     * ignorance. Started in Main.kt; [stopNetworkGate] runs from the shutdown hook.
     */
    private val networkMonitor by lazy { DesktopNetworkMonitor(shouldProbe = { settings.wifiOnly.value }) }

    /** Ids this gate auto-paused (NetworkGate-style self-tracking — no DownloadItem field). */
    private val gateLock = Any()
    private val gateAutoPaused = mutableSetOf<String>()

    /** Gate collector job; cancelled by [stopNetworkGate] (shutdown hook). */
    private var gateJob: Job? = null

    /** Starts the Wi-Fi gate (desktop startup, Main.kt). Idempotent — restarts the collector. */
    fun startNetworkGate() {
        stopNetworkGate()
        gateJob = gateScope.launch {
            combine(settings.wifiOnly, networkMonitor.unmetered) { wifiOnly, probe ->
                wifiOnly to (probe ?: true) // probe failed / not yet sampled → unmetered
            }.collect { (wifiOnly, unmetered) ->
                when {
                    // Gate off, or unmetered connectivity: anything the gate parked runs again.
                    !wifiOnly || unmetered -> resumeGatePaused()
                    // Metered-only (or offline) with Wi-Fi-only on: park the active downloads.
                    else -> {
                        val ids = downloadManager.items.value
                            .filter { it.state == DownloadState.DOWNLOADING }
                            .map { it.request.id }
                        if (ids.isEmpty()) return@collect
                        synchronized(gateLock) { gateAutoPaused += ids }
                        downloadManager.pauseAll()
                        SurgeLog.info("gate", "paused ${ids.size} item(s) on a metered-only connection")
                    }
                }
            }
        }
    }

    /** Cancels the gate collector and the monitor's poll loop (shutdown hook). */
    fun stopNetworkGate() {
        gateJob?.cancel()
        gateJob = null
        networkMonitor.stop()
    }

    /** Resumes exactly the ids this gate auto-paused (the manager's resume guard no-ops the rest). */
    private fun resumeGatePaused() {
        val ids = synchronized(gateLock) { gateAutoPaused.toList() }
        if (ids.isEmpty()) return
        synchronized(gateLock) { gateAutoPaused.clear() }
        ids.forEach { downloadManager.resume(it) }
        SurgeLog.info("gate", "resumed ${ids.size} item(s)")
    }

    /** Gate collector scope — Dispatchers.IO (daemon threads) so no exit path is blocked. */
    private val gateScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Tracker client singleton (the [TrackerClient] seam — mirror-rebuild + session
     * re-import moved verbatim to [TrackerAppFactory.trackerClient], shared with
     * android). A blank mirror setting falls back to the rutracker default
     * ([RutrackerClient.DEFAULT_BASE_URL], the one concrete constant left here); the
     * session is re-imported from [sessionStore] on every call so a search right after
     * a paste-cookie login carries the fresh cookies.
     */
    fun trackerClient(): TrackerClient = TrackerAppFactory.trackerClient(
        base = settings.mirror.value.trim().ifBlank { RutrackerClient.DEFAULT_BASE_URL },
        session = { sessionStore.session.value?.let { it.cookieHeader to it.userAgent } },
    )

    /** Search view model for the Search tab (queue feed for the B5 row marks). */
    val searchViewModel: SearchViewModel by lazy {
        SearchViewModel(
            searchFn = { query, start ->
                trackerClient().search(SearchQuery(text = query, start = start))
            },
            downloads = downloadManager.items,
        )
    }

    /**
     * Download queue: the finalize hook moves a finished torrent's staged files into the
     * active music / video folders (Settings ▸ Storage; built-ins `~/Music/SurgeMedia`
     * and `~/Movies|Videos/SurgeMedia` — macOS `Movies`, Windows/Linux `Videos`) via
     * [DesktopFinalizer] (desktop twin of MediaStoreFinalizer, spec §6 without MediaStore).
     * `maxConcurrent` is the live settings flow, so the concurrent-downloads slider takes
     * effect without an app restart; queue persistence survives app restarts
     * (`~/.surgemusic/queue.json` via [DesktopQueuePersistence]).
     */
    val downloadManager: DownloadManager by lazy {
        DownloadManager(
            engine = engine,
            maxConcurrent = settings.concurrentDownloads,
            persistence = DesktopQueuePersistence(),
            logError = { msg, t -> SurgeLog.error("downloads", redactUrls("$msg: ${t.message ?: t::class.simpleName}")) },
            // The finalizer returns a structured outcome (audit C8); the manager's seam
            // still speaks Result<String>, so the outcome rides as its wire string and the
            // Downloads screen decodes + localizes it.
            finalize = { item, staging -> DesktopFinalizer(settings).finalize(item, staging).map { it.encode() } },
        )
    }

    /** Downloads view model for the Downloads tab (file deletion via DesktopFileCleaner). */
    val downloadsViewModel: DownloadsViewModel by lazy {
        DownloadsViewModel(downloadManager, DesktopFileCleaner(settings))
    }

    /** Downloaded tab (finalized files on the media libraries). */
    val libraryViewModel: LibraryViewModel by lazy {
        val library = DesktopLibrary(settings)
        LibraryViewModel(
            library = library,
            revealRelease = { release -> DesktopRevealer(library).reveal(release) },
        )
    }

    /**
     * Settings view model for the Settings tab: session management + manual import over
     * [sessionStore], network prefs over [settings], the validate probe —
     * [validateSession] (plan Task 9) — and the native folder picker behind
     * Settings ▸ Storage (the AWT dialog must run on the EDT, i.e. Dispatchers.Main).
     */
    val settingsViewModel: SettingsViewModel by lazy {
        SettingsViewModel(
            sessionRepository = sessionStore,
            settings = settings,
            validateSession = { validateSession() },
            pickFolder = { isVideo ->
                withContext(Dispatchers.Main) {
                    // Outside composition (audit C10: the title used to be hard-coded
                    // English) — resolve the strings from the language setting directly.
                    val strings = stringsFor(settings.language.value, systemLanguageIsRussian())
                    DirectoryPicker.pick(
                        if (isVideo) strings.chooseVideoFolderTitle else strings.chooseMusicFolderTitle,
                    )
                }
            },
            moveDownloads = { isVideo, from, to -> DesktopDownloadMover().move(isVideo, from, to) },
        )
    }

    /**
     * Details-pane download flow (prepare → file chooser → start, quality pass D2; lifted
     * here from `App` for D1): a process singleton like the view models above, matching
     * the androidMain twin so the shell wiring stays identical on both platforms.
     */
    val downloadFlowViewModel: DownloadFlowViewModel by lazy {
        DownloadFlowViewModel(
            prepareFn = { row -> prepare(row) },
            startFn = { row, prepared, wanted -> startDownload(row, prepared, wanted) },
        )
    }

    /**
     * Shared validate probe — the plan's "settings probe" (Task 9): one test search
     * through [TrackerAppFactory.validateSession]. Used by the Settings tab (Validate
     * button + manual import) and by [com.surgemusic.app.ui.login.DesktopLoginScreen]'s
     * SAVE path (Task 6: save + validate via the settings probe, then exit only when it
     * passes).
     */
    suspend fun validateSession(): Result<Unit> = TrackerAppFactory.validateSession { trackerClient() }

    /**
     * Search→download, step 1 (plan Task 8, split for the file chooser): [TrackerAppFactory.prepare]
     * fetches the .torrent for [row] and parses its file list (a parse failure degrades
     * to an empty list — the chooser is skipped and everything downloads) on
     * Dispatchers.Default. Awaits the engine first (D4): without it the proxy's
     * parseFiles would runBlocking on the readiness latch — parking a Default worker
     * for the remaining construction instead of suspending here.
     */
    suspend fun prepare(row: SearchResultRow): Result<PreparedTorrent> =
        TrackerAppFactory.prepare(row, trackerClient(), engineAsync.await())

    /**
     * Search→download, step 2: [TrackerAppFactory.startDownload] enqueues the prepared
     * torrent with the user's file selection into [downloadManager] with a per-topic
     * private staging dir under `~/.surgemusic/staging`. No foreground service on
     * desktop — the default no-op [TrackerAppFactory.startDownload]'s `onEnqueued` hook
     * keeps this the no-FGS path. Failures propagate to the caller — the Search tab
     * surfaces them as a snackbar.
     */
    suspend fun startDownload(
        row: SearchResultRow,
        prepared: PreparedTorrent,
        wantedFiles: Set<Int>,
    ): Result<Unit> {
        // Await the engine first (D4): the enqueue parses the torrent synchronously
        // (on Dispatchers.Default, inside TrackerAppFactory.startDownload) — the await
        // keeps that parse from runBlocking on the readiness latch.
        engineAsync.await()
        return TrackerAppFactory.startDownload(
            row = row,
            prepared = prepared,
            wantedFiles = wantedFiles,
            downloadManager = downloadManager,
            stagingRoot = ::stagingDir,
        )
    }

    private fun stagingDir(topicId: Long): String =
        Path.of(System.getProperty("user.home"), DIR_NAME, STAGING_NAME, topicId.toString()).toString()

    private const val DIR_NAME = ".surgemusic"
    private const val STAGING_NAME = "staging"
}
