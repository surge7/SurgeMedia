package com.surgemusic.app

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.surgemusic.app.ui.components.SurgeTextButton
import com.surgemusic.app.ui.login.DesktopLoginScreen
import com.surgemusic.app.ui.strings.AppStrings
import com.surgemusic.app.ui.strings.stringsFor
import com.surgemusic.core.diag.SurgeLog
import com.surgemusic.core.downloads.DownloadStates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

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
        // Active strings + theme for the quit dialog (D3): resolved exactly like App()
        // resolves its own, because the dialog lives beside the window it confirms —
        // outside the shell's composition and its CompositionLocals.
        val language by AppContainer.settingsViewModel.language.collectAsState()
        val localeTickState by AppContainer.localeTick.collectAsState()
        val strings = remember(language, localeTickState) { stringsFor(language, systemLanguageIsRussian()) }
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
        // would be killed mid-transfer) or shut down directly when idle.
        val requestClose: () -> Unit = {
            if (!shutdownStarted.get()) {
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

        Window(
            onCloseRequest = { requestClose() },
            title = "Surge Media",
            state = rememberWindowState(
                width = 1080.dp,
                height = 720.dp,
                // CMP 1.12.0 has no Platform.WindowCenter — WindowPosition(Alignment)
                // is the Aligned variant that centers the window on screen.
                position = WindowPosition(Alignment.Center),
            ),
        ) {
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
 * launch fails fast with a printed line. The channel and lock are pinned in
 * [InstanceLock] for the process lifetime (an unreferenced FileLock can be finalized
 * away, which would silently re-allow a second instance). Returns false when another
 * instance holds the lock; true when this instance owns it — or when the lock file
 * cannot be created at all (an infra failure must not make the app unlaunchable).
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
        println("Surge Media is already running — closing this launch.")
        return false
    }
    InstanceLock.channel = channel
    InstanceLock.lock = lock
    return true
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
