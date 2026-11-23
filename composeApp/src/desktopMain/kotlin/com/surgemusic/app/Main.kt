package com.surgemusic.app

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.surgemusic.app.ui.components.SurgeTextButton
import com.surgemusic.app.ui.login.DesktopLoginScreen
import com.surgemusic.app.ui.strings.AppStrings
import com.surgemusic.app.ui.strings.stringsFor
import com.surgemusic.app.window.DesktopWindowStateStore
import com.surgemusic.app.window.WindowSnapshot
import com.surgemusic.core.diag.SurgeLog
import com.surgemusic.core.downloads.DownloadStates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.swing.SwingUtilities
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/**
 * Compose Desktop entry point (plan Tasks 5/6): the themed window hosts the real [App]
 * shell over the desktop DI container — same wiring as androidMain MainActivity minus the
 * platform extras (no edge-to-edge, no permission prompts, no foreground service). The
 * login overlay is the paste-cookie [DesktopLoginScreen]; its single `() -> Unit` exit is
 * mapped to the shell's `(Boolean) -> Unit` as `false` — App only hides the overlay on
 * that callback (App.kt passes `{ showLogin = false }`), session state drives the UI.
 *
 * macOS chrome: the native title bar is turned into an overlay (see [MacWindowChrome]) so
 * the app paints the top strip in its own theme colour instead of AppKit painting it with
 * the system appearance. The traffic lights and drag-to-move stay native.
 *
 * Windows chrome: the caption cannot be handed to the app, so [WindowsWindowChrome] paints
 * it in the theme colours via DWM (dark-mode flag on Windows 10) — same visual contract,
 * platform-native mechanics. The title-bar height stays 0: Windows insets the content
 * itself, like every non-macOS platform.
 *
 * Startup hardening: a second launch exits early (process-lifetime FileLock on
 * `~/.surgemusic/app.lock`, see [acquireSingleInstanceLock]) and uncaught exceptions on
 * any thread are appended to `~/.surgemusic/crash.log` (see [installCrashLog]). Log output
 * (the [SurgeLog] seam) is appended to `~/.surgemusic/logs/surgemusic.log`
 * (see [installLogSink]) — a packaged desktop build discards stdout, so the file sink is
 * the only place diagnosable lines survive.
 *
 * Quit (quality pass D3): closing the window is confirm-and-quit — with anything in the
 * queue still needing service it asks first ("Quit anyway / Cancel"), then tears the
 * download manager and the torrent engine down in a shutdown bounded by a watchdog halt
 * (see [requestClose] / [shutdownAndExit]); the engine itself is started asynchronously
 * at startup ([AsyncTorrentEngine], quality pass D4) so first composition never waits
 * out the native session start.
 *
 * Window behaviour (quality pass D5): the geometry (size, position, maximized) is
 * remembered across launches — persisted continuously (debounced) to
 * `~/.surgemusic/window-state.properties` (see [DesktopWindowStateStore]) so even the D3
 * watchdog halt finds it on disk — with a minimum size ([MIN_WINDOW_WIDTH],
 * [MIN_WINDOW_HEIGHT]); the window-level key handler (onPreviewKeyEvent) wires Cmd/Ctrl+K
 * (switch the shell to the Search tab) and Escape (back — routed into the shell's back
 * state through [backTick]); and a second launch surfaces this window instead of only
 * dying with a stdout line (see [acquireSingleInstanceLock] / [startSurfaceListener]).
 */
fun main() {
    // One instance at a time, before any window/AWT exists. A second launch prints a
    // line and exits; the lock needs no stale-file cleanup (the OS releases it on
    // crash/kill) because it lives for the whole process lifetime.
    if (!acquireSingleInstanceLock()) return

    // Crash log first, so even a startup crash leaves a timestamped trace on disk.
    installCrashLog()

    // The logging seam's file sink, before anything logs (the gate/engine start below).
    installLogSink()

    // Second-launch surfacing (D5): listen for the one-datagram "show yourself" ping a
    // second launch sends when it loses the single-instance lock, and bring this window
    // forward. Daemon loop; the window closure is registered once the Window composes.
    startSurfaceListener()

    // OS-language watch: polls every 10s so AppLanguage.SYSTEM follows an OS-language
    // change live (Locale.setDefault + a tick bump → the shell re-resolves its strings)
    // instead of needing an app restart. Daemon loop on Dispatchers.IO, stopped from a
    // shutdown hook so no exit path leaks it. Linux: the environment is fixed for the
    // process lifetime — only the JVM-default watch applies; a full OS-language change
    // still needs an app restart there (see DesktopLocaleMonitor).
    AppContainer.startLocaleMonitor()
    AppContainer.startNetworkGate()
    Runtime.getRuntime().addShutdownHook(
        Thread {
            AppContainer.stopLocaleMonitor()
            AppContainer.stopNetworkGate()
        },
    )

    // AWT reads the application appearance once, while the toolkit starts, so it has to be
    // set before any window exists. "system" makes the native chrome — and the native menu
    // bar — follow the OS appearance instead of being pinned to Aqua. (macOS-only property.)
    if (IsMacOs) System.setProperty("apple.awt.application.appearance", "system")

    // Height of the native title bar the shell has to leave free at the top of the window
    // (that is where the traffic lights live). Measured, not assumed; 0 off macOS, where
    // the platform insets the content itself.
    val titleBarHeight = if (IsMacOs) measureNativeTitleBarHeight() else 0.dp

    application {
        // Remembered window state (D5): restore the last geometry from
        // `~/.surgemusic/window-state.properties` (defaults 1080×720 centered when the
        // file is missing/corrupt or the saved position fell off every screen), then keep
        // persisting it continuously as the window moves — see the debounced collector
        // below and [DesktopWindowStateStore] for why the save never runs on the EDT.
        val windowStateStore = remember { DesktopWindowStateStore() }
        val initialGeometry = remember(windowStateStore) { restoredWindowGeometry(windowStateStore) }
        val windowState = rememberWindowState(
            placement = if (initialGeometry.maximized) WindowPlacement.Maximized else WindowPlacement.Floating,
            size = DpSize(initialGeometry.widthDp.dp, initialGeometry.heightDp.dp),
            position = initialGeometry.xDp?.let { x ->
                initialGeometry.yDp?.let { y -> WindowPosition(x.dp, y.dp) }
            } ?: WindowPosition(Alignment.Center),
        )
        // Last Floating-placement geometry — what gets persisted while the window is
        // maximized (a maximized size/position is the screen's, not the user's), and what
        // [requestClose] flushes without racing the debounced writer for freshness.
        var lastFloatingGeometry by remember { mutableStateOf(initialGeometry.copy(maximized = false)) }
        val snapshotNow: () -> WindowSnapshot = {
            if (windowState.placement == WindowPlacement.Maximized) {
                lastFloatingGeometry.copy(maximized = true)
            } else {
                val position = windowState.position as? WindowPosition.Absolute
                lastFloatingGeometry.copy(
                    widthDp = windowState.size.width.value,
                    heightDp = windowState.size.height.value,
                    xDp = position?.x?.value ?: lastFloatingGeometry.xDp,
                    yDp = position?.y?.value ?: lastFloatingGeometry.yDp,
                )
            }
        }

        // Focus-search shortcut (D5): the window-level Cmd/Ctrl+K handler below bumps this
        // tick; the shell collects it and lands on the Search tab.
        val focusSearchTick = remember { MutableStateFlow(0) }

        // Escape as back (D5): the window-level handler bumps this tick; the shell routes
        // it into its own back state (dismiss the login overlay, close the details
        // drill-down; nothing when already at the top level). The shell owns that state,
        // so the routing lives in App(), not here.
        val backTick = remember { MutableStateFlow(0) }

        // Active strings + theme for the quit dialog (D3): resolved exactly like App()
        // resolves its own, because the dialog lives beside the window it confirms —
        // outside the shell's composition and its CompositionLocals.
        val language by AppContainer.settingsViewModel.language.collectAsState()
        val localeTickState by AppContainer.localeTick.collectAsState()
        val strings = remember(language, localeTickState) { stringsFor(language, systemLanguageIsRussian()) }
        // Language-current strings inside long-lived collectors (the D7a notification
        // observer below) — a mid-session language switch re-resolves without restarting it.
        val currentStrings by rememberUpdatedState(strings)
        val themeMode by AppContainer.settingsViewModel.themeMode.collectAsState()

        // Confirm-and-quit (D3): the close request shows the quit dialog when the
        // restored queue still has anything that needs service; the shutdown path itself
        // is guarded idempotent — a second close request (or a second "Quit anyway"
        // click) while the teardown runs is a no-op, never a double shutdown.
        var showQuitConfirm by remember { mutableStateOf(false) }
        val shutdownStarted = remember { AtomicBoolean(false) }
        val quitScope = rememberCoroutineScope()

        // Orderly, time-bounded shutdown: stop the manager first (engine-event collector,
        // finalize continuations, persistence writes), then the engine (native libtorrent
        // session stop, ~0.75 s measured). Both closes block, so they run off the UI
        // thread. The withTimeoutOrNull below bounds only the wait — session.stop() is
        // non-suspending native code that cancellation cannot interrupt, and a hung close
        // would leave non-daemon AWT/session threads keeping the process alive after
        // [exitApplication]. The watchdog is the bound's teeth: armed only here, it halts
        // the process at the deadline unless the orderly teardown finished in time
        // ([orderlyDone] disarms it) — normally it never fires, the orderly path wins the
        // race. Overruns are logged via the SurgeLog file sink (stdout is discarded in a
        // packaged build). No resume-data saving: torrent re-verification on the next
        // start is the accepted cost (deferred quality-pass item, see the D3 report).
        val shutdownAndExit: () -> Unit = {
            if (shutdownStarted.compareAndSet(false, true)) {
                showQuitConfirm = false
                // Daemon + halt(0) so the backstop itself can never keep the process
                // alive; a halt racing the very end of a successful exit skips only the
                // trivial monitor-stopping shutdown hooks.
                val orderlyDone = AtomicBoolean(false)
                thread(start = true, isDaemon = true, name = "quit-watchdog") {
                    Thread.sleep(QUIT_SHUTDOWN_TIMEOUT_MS)
                    if (!orderlyDone.get()) {
                        SurgeLog.warn("shutdown", "orderly shutdown overran ${QUIT_SHUTDOWN_TIMEOUT_MS} ms — halting the process")
                        Runtime.getRuntime().halt(0)
                    }
                }
                quitScope.launch {
                    val overran = withTimeoutOrNull(QUIT_SHUTDOWN_TIMEOUT_MS) {
                        withContext(Dispatchers.IO) {
                            runCatching { AppContainer.downloadManager.close() }.onFailure { t ->
                                SurgeLog.warn("shutdown", "downloadManager.close failed: ${t.message ?: t::class.simpleName}")
                            }
                            runCatching { AppContainer.engine.close() }.onFailure { t ->
                                SurgeLog.warn("shutdown", "engine.close failed: ${t.message ?: t::class.simpleName}")
                            }
                        }
                    } == null
                    if (overran) {
                        // The deadline hit while the close was (or still is) hung: the
                        // watchdog halts at the same deadline; this path only gets to
                        // exit gracefully when the close returned late.
                        SurgeLog.warn("shutdown", "orderly shutdown overran ${QUIT_SHUTDOWN_TIMEOUT_MS} ms — exiting anyway")
                    } else {
                        orderlyDone.set(true) // closes done inside the bound — disarm
                    }
                    exitApplication()
                }
            }
        }

        // Window close (D3): wait out the queue restore briefly (the android FGS gate's
        // pattern) so a quit landing right after launch still sees the persisted queue,
        // then confirm when anything needs service (QUEUED/DOWNLOADING/PAUSED/FINALIZING
        // would be killed mid-transfer) or shut down directly when idle. The geometry
        // flushes first (D5) — before any teardown, so the quit-confirm wait and even the
        // D3 watchdog halt can never lose the last window move/resize.
        val requestClose: () -> Unit = {
            if (!shutdownStarted.get()) {
                windowStateStore.save(snapshotNow())
                quitScope.launch {
                    withTimeoutOrNull(QUIT_RESTORE_WAIT_MS) {
                        AppContainer.downloadManager.restoreCompleted.first { it }
                    }
                    if (DownloadStates.needsService(AppContainer.downloadManager.items.value)) {
                        showQuitConfirm = true
                    } else {
                        shutdownAndExit()
                    }
                }
            }
        }

        // Continuous geometry persistence (D5): every placement/size/position change
        // lands on disk within WINDOW_SAVE_DEBOUNCE_MS of settling — a quit through ANY
        // path (including the D3 watchdog halt, which skips shutdown hooks) then finds
        // the geometry already saved. While maximized, the last Floating geometry is what
        // gets persisted (see [lastFloatingGeometry]); Fullscreen is never persisted.
        LaunchedEffect(windowStateStore) {
            snapshotFlow { Triple(windowState.placement, windowState.size, windowState.position) }
                .collectLatest { (placement, _, _) ->
                    when (placement) {
                        WindowPlacement.Floating -> {
                            lastFloatingGeometry = snapshotNow()
                            delay(WINDOW_SAVE_DEBOUNCE_MS)
                            windowStateStore.save(lastFloatingGeometry)
                        }
                        WindowPlacement.Maximized -> {
                            delay(WINDOW_SAVE_DEBOUNCE_MS)
                            windowStateStore.save(lastFloatingGeometry.copy(maximized = true))
                        }
                        WindowPlacement.Fullscreen -> Unit
                    }
                }
        }

        Window(
            onCloseRequest = { requestClose() },
            title = "Surge Media",
            state = windowState,
            // Window-level keys (D5), preview-level so they fire regardless of which
            // component holds focus, and consumed so a text field never sees them:
            // - Cmd+K (macOS Meta) / Ctrl+K — the platform "focus the location field"
            //   convention → focusSearchTick.
            // - Escape — the desktop back key → backTick (the shell decides what back
            //   means). Repeat KeyDowns are harmless: the tick collectors' reactions are
            //   idempotent. Dialogs (quit confirm, file chooser) are separate windows —
            //   their Escape reaches onDismissRequest untouched.
            onPreviewKeyEvent = { event: KeyEvent ->
                when {
                    event.type == KeyEventType.KeyDown &&
                        (event.isCtrlPressed || event.isMetaPressed) &&
                        event.key == Key.K -> {
                        focusSearchTick.value += 1
                        true
                    }
                    event.type == KeyEventType.KeyDown && event.key == Key.Escape -> {
                        backTick.value += 1
                        true
                    }
                    else -> false
                }
            },
        ) {
            // Minimum window size (D5): around the shell's CompactBreakpoint (700dp), so
            // the smallest usable window still fits the medium-tier NavigationRail layout
            // instead of collapsing into an unusable bottom-bar sliver. AWT wants pixels —
            // convert once per density. (CMP 1.12's Window composable has no min-size
            // parameters; this is the supported AWT route.)
            val density = LocalDensity.current
            LaunchedEffect(window, density) {
                with(density) {
                    window.minimumSize = Dimension(
                        MIN_WINDOW_WIDTH.toPx().roundToInt(),
                        MIN_WINDOW_HEIGHT.toPx().roundToInt(),
                    )
                }
            }

            // Finished-download notification + dock/taskbar progress (quality pass D7a):
            // post-restore, every queue item newly landing in DONE surfaces one system-tray
            // balloon (per completion — a re-download completing again notifies again) —
            // but only while the window is NOT focused, when the user cannot see the
            // Downloads tab's DONE card. The seen-set seeds from the restored queue, so
            // persisted DONE history never toasts. macOS bounces the dock icon instead (the
            // AWT balloon is not wired to Notification Center — see DesktopDownloadNotifier);
            // Linux tray-less desktops degrade to a logged line. Every emission also
            // refreshes the dock/taskbar progress over the active downloads (cleared when
            // idle) — the notifier dedupes to actual changes.
            LaunchedEffect(window) {
                AppContainer.downloadManager.restoreCompleted.first { it }
                var seen = doneIds(AppContainer.downloadManager.items.value)
                AppContainer.downloadManager.items.collect { list ->
                    DesktopDownloadNotifier.onQueueChanged(list)
                    val fresh = newlyDone(seen, list)
                    seen = doneIds(list)
                    if (fresh.isEmpty() || window.isFocused) return@collect
                    fresh.forEach { id ->
                        val item = list.firstOrNull { it.request.id == id } ?: return@forEach
                        DesktopDownloadNotifier.notifyDownloadDone(
                            titleText = currentStrings.notifyDownloadDoneTitle,
                            bodyText = currentStrings.notifyDownloadDoneBody(item.request.title),
                        )
                    }
                }
            }

            // Second-launch surfacing (D5): register what a valid datagram on the
            // surface port runs — un-minimize, then raise the window on the EDT (the
            // listener wraps this in invokeLater). Re-registered per recomposition, cheap.
            SideEffect {
                surfaceRequest.set {
                    windowState.isMinimized = false
                    window.toFront()
                    window.requestFocus()
                }
            }

            // Native title-bar overlay: transparent bar, full-height content, no native
            // title text. Applied per window instance — the shell creates a fresh frame
            // every time it is un-hidden from the tray.
            NativeTitleBarOverlay()

            val theme = rememberResolvedTheme()

            // Record the window facts once the native window has settled, so the geometry
            // and the painted colour can be checked from outside the process.
            LaunchedEffect(window) {
                for (attempt in 0 until 40) {
                    if (isFullWindowContent(window)) break
                    delay(50)
                }
                writeWindowDiagnostic(window, titleBarHeight, theme.themeMode, theme.systemDark, theme.background)
            }

            // Windows caption in the app's own theme colours — the Windows 11 twin of the
            // macOS title-bar overlay above. Re-applied when the theme changes; the DWM
            // calls are best-effort (no-op off Windows, on Windows 10 only the dark flag).
            if (IsWindows) {
                LaunchedEffect(window, theme.themeMode, theme.systemDark) {
                    while (!window.isShowing) delay(50)
                    WindowsWindowChrome.apply(
                        window,
                        captionArgb = theme.background.toArgb(),
                        textArgb = theme.onSurface.toArgb(),
                        dark = theme.dark,
                    )
                }
            }

            // App() applies SurgeMediaTheme itself (commonMain App.kt) — wrapping again here
            // would double-apply the theme; androidMain's setContent calls it bare as well.
            App(
                searchViewModel = AppContainer.searchViewModel,
                downloadsViewModel = AppContainer.downloadsViewModel,
                libraryViewModel = AppContainer.libraryViewModel,
                settingsViewModel = AppContainer.settingsViewModel,
                downloadFlowViewModel = AppContainer.downloadFlowViewModel,
                sessionRepository = AppContainer.sessionStore,
                loginOverlay = { onFinished -> DesktopLoginScreen(onFinished = { onFinished(false) }) },
                localeTick = AppContainer.localeTick,
                // macOS: reserve the native title-bar strip and paint it in the theme colour.
                windowTopInset = titleBarHeight,
                // Cmd/Ctrl+K → the Search tab, Escape → back (quality pass D5; see
                // onPreviewKeyEvent above).
                focusSearchTick = focusSearchTick,
                backTick = backTick,
            )

            // Quit confirmation (D3) — over everything, themed like the shell (the dialog
            // sits outside App's composition, so it applies SurgeMediaTheme itself).
            if (showQuitConfirm) {
                SurgeMediaTheme(themeMode = themeMode) {
                    QuitConfirmDialog(
                        strings = strings,
                        onQuit = shutdownAndExit,
                        onDismiss = { showQuitConfirm = false },
                    )
                }
            }
        }
    }
}

/**
 * The quit confirmation (D3): same anatomy as [com.surgemusic.app.ui.components.SurgeConfirmDialog]
 * (title-small heading, body-medium body, error-tinted confirm + Cancel) but with its own
 * labels — the shared dialog hardcodes the delete strings and must not grow the
 * desktop-only quit wording. The engine stop behind "Quit anyway" takes under a second
 * (measured ~0.75 s), during which the dialog is already gone and a second quit attempt
 * is absorbed by the shutdown guard.
 */
@Composable
private fun QuitConfirmDialog(
    strings: AppStrings,
    onQuit: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = strings.quitTitle,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        },
        text = {
            Text(
                text = strings.quitBody,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        confirmButton = {
            SurgeTextButton(
                text = strings.quitAnyway,
                onClick = onQuit,
                tint = MaterialTheme.colorScheme.error,
            )
        },
        dismissButton = {
            SurgeTextButton(text = strings.cancel, onClick = onDismiss)
        },
    )
}

/**
 * Single instance: `tryLock` on `~/.surgemusic/app.lock` — non-blocking, so a second
 * launch fails fast with a printed line. When the lock is lost, the second launch sends
 * the [SINGLE_INSTANCE_PAYLOAD] datagram to the loopback [SINGLE_INSTANCE_PORT] before
 * exiting, so the running instance brings its window forward (quality pass D5 — a
 * packaged app shows no stdout, the surfacing is the only visible reaction). The channel
 * and lock are pinned in [InstanceLock] for the process lifetime (an unreferenced
 * FileLock can be finalized away, which would silently re-allow a second instance).
 * Returns false when another instance holds the lock; true when this instance owns it —
 * or when the lock file cannot be created at all (an infra failure must not make the app
 * unlaunchable).
 */
private fun acquireSingleInstanceLock(): Boolean {
    val lockFile = Path.of(System.getProperty("user.home"), APP_STATE_DIR, "app.lock")
    val channel = runCatching {
        Files.createDirectories(lockFile.parent)
        FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE)
    }.getOrNull() ?: return true
    val lock = runCatching { channel.tryLock() }.getOrNull()
    if (lock == null) {
        runCatching { channel.close() }
        runCatching { pingRunningInstance() }
        println("Surge Media is already running — closing this launch.")
        return false
    }
    InstanceLock.channel = channel
    InstanceLock.lock = lock
    return true
}

/**
 * The "show yourself" signal: one UDP datagram to the loopback port — fire-and-forget, no
 * response to wait for, and the second process exits right after. Loopback-only, so no
 * external traffic and no macOS firewall prompt. A ping racing the first instance's
 * startup (before [startSurfaceListener] binds) is dropped — UDP semantics; the user
 * simply re-launches.
 */
private fun pingRunningInstance() {
    DatagramSocket().use { socket ->
        val payload = SINGLE_INSTANCE_PAYLOAD.toByteArray(Charsets.UTF_8)
        socket.send(
            DatagramPacket(
                payload,
                payload.size,
                InetAddress.getLoopbackAddress(),
                SINGLE_INSTANCE_PORT,
            ),
        )
    }
}

/** The [pingRunningInstance] payload the listener validates against loopback noise. */
private const val SINGLE_INSTANCE_PAYLOAD = "surge-show"

/**
 * Loopback port the first instance binds for second-launch surfacing (D5). High,
 * unregistered; a collision is not fatal — [startSurfaceListener] logs and the app runs
 * without surfacing (the old lock-only behaviour).
 */
private const val SINGLE_INSTANCE_PORT = 51766

/**
 * Closure that brings the window forward, registered by the Window content once it
 * composes (un-minimize + raise). Held in an AtomicReference because the datagram
 * listener thread reads it from outside the composition.
 */
private val surfaceRequest = AtomicReference<(() -> Unit)?>(null)

/**
 * Second-launch surfacing (D5): binds the loopback [SINGLE_INSTANCE_PORT] and, on each
 * valid [SINGLE_INSTANCE_PAYLOAD] datagram, runs the registered [surfaceRequest] on the
 * AWT event thread (window operations are EDT-only). The bind failing (port taken by
 * another app) is degraded, not fatal: logged, and the app runs without surfacing.
 * A ping arriving before the window composes finds no closure registered and is dropped.
 */
private fun startSurfaceListener() {
    val socket = runCatching {
        DatagramSocket(SINGLE_INSTANCE_PORT, InetAddress.getLoopbackAddress())
    }.getOrNull() ?: run {
        SurgeLog.warn("single-instance", "cannot bind the loopback surface port $SINGLE_INSTANCE_PORT — second launches cannot surface this window")
        return
    }
    thread(start = true, isDaemon = true, name = "single-instance-surface") {
        val buffer = ByteArray(64)
        val packet = DatagramPacket(buffer, buffer.size)
        while (true) {
            // Socket closed (process exiting — the thread is a daemon) → end the loop.
            val matched = runCatching {
                socket.receive(packet)
                String(packet.data, 0, packet.length, Charsets.UTF_8) == SINGLE_INSTANCE_PAYLOAD
            }.getOrElse { break }
            if (!matched) continue
            surfaceRequest.get()?.let { request ->
                SwingUtilities.invokeLater { runCatching { request() } }
            }
        }
    }
}

/** Pins the single-instance FileLock so neither GC nor finalization can release it mid-run. */
private object InstanceLock {
    var channel: FileChannel? = null
    var lock: FileLock? = null
}

/**
 * Crash log: appends one timestamped entry per uncaught exception — thread, exception
 * chain and stack — to `~/.surgemusic/crash.log`, then defers to the previous default
 * handler so console behaviour (stderr stack trace, exit code) is unchanged. The write
 * is best-effort: a logging failure must never mask the original crash.
 */
private fun installCrashLog() {
    val logFile = Path.of(System.getProperty("user.home"), APP_STATE_DIR, "crash.log")
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
        runCatching {
            Files.createDirectories(logFile.parent)
            Files.writeString(
                logFile,
                buildString {
                    appendLine("${Instant.now()} [${thread.name}] $throwable")
                    var cause: Throwable? = throwable
                    while (cause != null) {
                        for (frame in cause.stackTrace) appendLine("    at $frame")
                        cause = cause.cause
                        if (cause != null) appendLine("Caused by: $cause")
                    }
                    appendLine()
                },
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND,
            )
        }
        previous?.uncaughtException(thread, throwable)
    }
}

/**
 * The [SurgeLog] sink for desktop: appends one timestamped line per entry to
 * `~/.surgemusic/logs/surgemusic.log` (a packaged build discards stdout — without this
 * file nothing diagnosable survives). Size cap instead of a rotation policy: once the
 * file exceeds [LOG_CAP_BYTES] it is deleted and recreated on the next append ("simple is
 * fine"). The write is best-effort — a logging failure must never take a feature down —
 * and per-call open/append/close keeps concurrent loggers (engine session thread, gate
 * scope) safe without extra locking.
 */
private fun installLogSink() {
    val logFile = Path.of(System.getProperty("user.home"), APP_STATE_DIR, "logs", "surgemusic.log")
    SurgeLog.sink = { level, tag, message ->
        runCatching {
            Files.createDirectories(logFile.parent)
            if (Files.exists(logFile) && Files.size(logFile) > LOG_CAP_BYTES) {
                Files.delete(logFile)
            }
            Files.writeString(
                logFile,
                "${Instant.now()} [$level] $tag: $message" + System.lineSeparator(),
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND,
            )
        }
    }
}

/** State directory under the user home (the session/settings stores live here too). */
private const val APP_STATE_DIR = ".surgemusic"

/**
 * Window size floor (D5): the shell's CompactBreakpoint is 700dp — a window that narrow
 * sits at the medium tier (NavigationRail), so the minimum keeps the bottom-bar tier from
 * ever appearing on desktop while leaving the rail layout intact. Height is unconstrained
 * by the shell; 480dp fits the search field, the filter bars and a usable results list.
 */
private val MIN_WINDOW_WIDTH = 700.dp
private val MIN_WINDOW_HEIGHT = 480.dp

/** First-launch geometry (D5) — the pre-D5 1080×720, still centered. */
private val DEFAULT_WINDOW_WIDTH = 1080.dp
private val DEFAULT_WINDOW_HEIGHT = 720.dp

/** Debounce for the continuous geometry persistence (D5): coalesces live resize/drag. */
private const val WINDOW_SAVE_DEBOUNCE_MS = 300L

/**
 * Slack (dp treated as px) around the screen bounds in the restored-position visibility
 * check — a window parked half-off one monitor stays trusted; one from an unplugged
 * monitor (fully outside every screen) falls back to centered.
 */
private const val OFFSCREEN_TOLERANCE_PX = 64f

/**
 * Restored window geometry (D5): [DesktopWindowStateStore.load] with the app-side
 * sanitization the file-format store deliberately does not do — clamp the size up to the
 * minimum, and drop a position no screen can show (monitor unplugged since the last run:
 * restoring it would put the window where the user cannot reach it). Never null —
 * missing/corrupt data degrades to the centered defaults.
 */
private fun restoredWindowGeometry(store: DesktopWindowStateStore): WindowSnapshot {
    val defaults = WindowSnapshot(DEFAULT_WINDOW_WIDTH.value, DEFAULT_WINDOW_HEIGHT.value, null, null, false)
    val loaded = runCatching { store.load() }.getOrNull() ?: return defaults
    val width = loaded.widthDp.coerceAtLeast(MIN_WINDOW_WIDTH.value)
    val height = loaded.heightDp.coerceAtLeast(MIN_WINDOW_HEIGHT.value)
    val positioned = loaded.xDp != null && loaded.yDp != null && positionVisible(loaded)
    return WindowSnapshot(width, height, loaded.xDp.takeIf { positioned }, loaded.yDp.takeIf { positioned }, loaded.maximized)
}

/**
 * Does [snapshot]'s floating rect intersect any current screen? dp values treated as
 * pixels ([OFFSCREEN_TOLERANCE_PX] slack) — exact at 1x density, approximate at 2x, but
 * the question it answers ("is this grossly off every display?") survives the scaling.
 * No display info at all → trust the file.
 */
private fun positionVisible(snapshot: WindowSnapshot): Boolean {
    val x = snapshot.xDp ?: return false
    val y = snapshot.yDp ?: return false
    return runCatching {
        GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.any { screen ->
            val bounds = screen.defaultConfiguration.bounds
            x < bounds.maxX + OFFSCREEN_TOLERANCE_PX &&
                x + snapshot.widthDp > bounds.minX - OFFSCREEN_TOLERANCE_PX &&
                y < bounds.maxY + OFFSCREEN_TOLERANCE_PX &&
                y + snapshot.heightDp > bounds.minY - OFFSCREEN_TOLERANCE_PX
        }
    }.getOrDefault(true)
}

/** Log-file size cap (~1 MB) — the file is deleted + recreated once it exceeds this. */
private const val LOG_CAP_BYTES = 1_000_000L

/**
 * Quit shutdown bound (D3): the orderly teardown — manager close, then the engine's
 * native session stop (~0.75 s measured) — must finish within this. Enforcement is the
 * daemon watchdog armed at shutdown start: at the deadline it halts the process unless
 * the teardown completed in time (the coroutine's timeout bounds only the wait — a hung
 * non-suspending close cannot be interrupted). Generous over the measured cost so a
 * normal quit never hits it.
 */
private const val QUIT_SHUTDOWN_TIMEOUT_MS = 2_000L

/**
 * How long the close request waits for the manager's queue restore (D3) — a quit in the
 * first moments after launch would otherwise read the pre-restore (empty) queue and skip
 * the confirmation. The restore is a small file read; this is pure belt-and-braces.
 */
private const val QUIT_RESTORE_WAIT_MS = 1_000L
