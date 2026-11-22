package com.surgemusic.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.surgemusic.app.ui.login.WebViewLoginScreen
import com.surgemusic.core.downloads.DownloadRequest
import java.io.File
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    /** Shared system permission dialog (quality pass D6): fired at need — see [launchPermissions]. */
    private val requestPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { /* best effort */ }

    /** Main-thread hop for the container's permission hooks — their callers may not be on it. */
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * Pending Settings ▸ Storage pick (SAF): the container's suspend picker parks a
     * [CompletableDeferred] on [AppContainer.folderPickDeferred] (not here — this activity
     * can be recreated while the chooser is showing), the launcher resolves it (tree URI
     * string, or null when the user abandons the picker) and persists read/write access so
     * later finalize/delete passes keep working across restarts.
     */
    private val pickFolder =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            val deferred = AppContainer.folderPickDeferred
            AppContainer.folderPickDeferred = null
            if (deferred == null) return@registerForActivityResult
            val path = uri?.let { u ->
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        u,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                    u.toString()
                }.getOrNull()
            }
            deferred.complete(path)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppContainer.appContext = applicationContext
        AppContainer.startNetworkGate()
        // Settings ▸ Storage folder picker: the system chooser must launch from this
        // activity, so the container's suspend picker hops over and parks its deferred
        // on AppContainer (survives recreation) for the launcher callback to complete.
        AppContainer.folderPicker = {
            withContext(Dispatchers.Main) {
                CompletableDeferred<String?>().also { deferred ->
                    AppContainer.folderPickDeferred = deferred
                    pickFolder.launch(null)
                }.await()
            }
        }
        // Prewarm the torrent engine off the main thread: the first lazy touch starts the
        // native libtorrent session (slow); paying it here removes the first-download jank
        // instead of blocking the UI thread at the first enqueue or service start.
        thread(name = "engine-prewarm") { AppContainer.engine }
        registerDebugEnqueueHook()
        installPermissionHooks()
        // Edge-to-edge baseline (transparent bars); the SideEffect below re-styles the
        // system-bar icons whenever the effective theme changes — the light theme needs
        // dark icons, the dark theme light ones.
        enableEdgeToEdge()
        setContent {
            // Effective theme = Settings ▸ Appearance preference (System / Light / Dark).
            val themeMode by AppContainer.settingsViewModel.themeMode.collectAsState()
            val dark = when (themeMode) {
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
            }
            SideEffect {
                val transparent = android.graphics.Color.TRANSPARENT
                val style = if (dark) {
                    SystemBarStyle.dark(transparent)
                } else {
                    SystemBarStyle.light(transparent, transparent)
                }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            App(
                searchViewModel = AppContainer.searchViewModel,
                downloadsViewModel = AppContainer.downloadsViewModel,
                libraryViewModel = AppContainer.libraryViewModel,
                settingsViewModel = AppContainer.settingsViewModel,
                downloadFlowViewModel = AppContainer.downloadFlowViewModel,
                sessionRepository = AppContainer.sessionStore,
                loginOverlay = { onFinished -> WebViewLoginScreen(onFinished) },
                localeTick = AppContainer.localeTick,
                // Permission rationales + the Downloaded-tab media prompt (quality pass
                // D6 — see installPermissionHooks / AppContainer.maybeRequestMediaPermission).
                notificationsPromptTick = AppContainer.notificationsPromptTick,
                mediaPromptTick = AppContainer.mediaPromptTick,
                onDownloadedTabOpened = { AppContainer.maybeRequestMediaPermission() },
            )
        }
    }

    override fun onResume() {
        super.onResume()
        AppContainer.startDownloadService() // quota-gated: re-evaluates FGS need, restarts after rollover
        AppContainer.healNetworkGate()
        AppContainer.resumeQuotaPaused() // quota-paused items may run in the foreground (no FGS needed)
    }

    /**
     * Permission prompts at need, not at launch (quality pass D6) — the container parks
     * the hooks (activity-scoped launchers, re-registered on recreation like the folder
     * picker), the app invokes them when the permission is actually wanted:
     * - notifications: from the first queued download ([AppContainer] enqueue path) —
     *   the same moment the foreground service starts wanting to notify;
     * - media reads: on Downloaded-tab entry ([App.onDownloadedTabOpened]) — the tab is
     *   what reads the media libraries.
     * Each hook hops to the main thread (the container may call it from anywhere),
     * filters out already-granted permissions, and bumps the matching rationale tick
     * only when a dialog will actually launch — the shell renders that line (AppStrings,
     * EN+RU) so no prompt is unexplained.
     */
    private fun installPermissionHooks() {
        AppContainer.requestNotificationsPermission = {
            mainHandler.post {
                val wanted =
                    if (Build.VERSION.SDK_INT >= 33) {
                        listOf(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        emptyList() // notifications need no runtime permission below API 33
                    }
                launchPermissions(wanted, AppContainer.notificationsPromptTick)
            }
        }
        AppContainer.requestMediaPermission = {
            mainHandler.post {
                val wanted =
                    if (Build.VERSION.SDK_INT >= 33) {
                        listOf(
                            Manifest.permission.READ_MEDIA_AUDIO,
                            Manifest.permission.READ_MEDIA_VIDEO,
                            Manifest.permission.READ_MEDIA_IMAGES,
                        )
                    } else {
                        @Suppress("DEPRECATION")
                        listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
                    }
                launchPermissions(wanted, AppContainer.mediaPromptTick)
            }
        }
    }

    /**
     * Launches the system dialog for [wanted] minus what is already granted; nothing to
     * ask (granted, or nothing wanted below API 33) → no dialog, no rationale tick. The
     * tick bumps BEFORE the launch so the shell's one-line explanation is up while the
     * dialog shows on top of it.
     */
    private fun launchPermissions(wanted: List<String>, tick: MutableStateFlow<Int>) {
        val missing = wanted.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) return
        tick.value += 1
        requestPermissions.launch(missing.toTypedArray())
    }

    /**
     * DIAGNOSTIC: debug-only torrent enqueue for on-device verification. Lets an adb
     * broadcast drive the exact production enqueue→service path with any small .torrent
     * (base64 in the `torrentB64` extra) — no rutracker session needed:
     * `adb shell am broadcast -a com.surgemusic.app.DEBUG_ENQUEUE --es title "diag"
     *    --el sizeBytes 9343070 --es torrentB64 <b64>`
     * Registered only when the APK is debuggable. Exported is required for adb (shell
     * uid ≠ app uid; a NOT_EXPORTED receiver silently drops shell broadcasts, verified
     * on API 36) — acceptable for a debug-only, app-specific action.
     */
    private fun registerDebugEnqueueHook() {
        if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) == 0) return
        registerReceiver(
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    // Optional in-process DNS probe: libtorrent's bundled resolver fails on
                    // some devices while Android's (bionic) resolver works — compare both.
                    intent.getStringExtra("resolveHost")?.let { host ->
                        Thread {
                            try {
                                val addrs = java.net.InetAddress.getAllByName(host)
                                Log.d(TAG, "DEBUG_ENQUEUE resolveHost $host -> ${addrs.joinToString()}")
                            } catch (e: Exception) {
                                Log.w(TAG, "DEBUG_ENQUEUE resolveHost $host FAILED: $e")
                            }
                        }.start()
                        return
                    }
                    val b64 = intent.getStringExtra("torrentB64")
                    if (b64.isNullOrEmpty()) {
                        Log.w(TAG, "DEBUG_ENQUEUE: missing torrentB64 extra")
                        return
                    }
                    val bytes = try {
                        Base64.decode(b64, Base64.DEFAULT)
                    } catch (e: IllegalArgumentException) {
                        Log.w(TAG, "DEBUG_ENQUEUE: bad base64", e)
                        return
                    }
                    val title = intent.getStringExtra("title") ?: "diag"
                    val size = intent.getLongExtra("sizeBytes", 0L)
                    val staging = File(getExternalFilesDir("staging"), "0").absolutePath
                    Log.d(TAG, "DEBUG_ENQUEUE: enqueueing '$title' (${bytes.size} torrent bytes, size=$size) → $staging")
                    AppContainer.downloadManager.enqueue(
                        DownloadRequest(id = "t-debug", topicId = 0, title = title, forumName = "diag", sizeBytes = size),
                        bytes,
                        staging,
                    )
                    AppContainer.startDownloadService()
                    Log.d(TAG, "DEBUG_ENQUEUE: enqueued + service started")
                }
            },
            IntentFilter(DEBUG_ENQUEUE_ACTION),
            Context.RECEIVER_EXPORTED,
        )
    }

    private companion object {
        const val TAG = "SurgeDiag"
        const val DEBUG_ENQUEUE_ACTION = "com.surgemusic.app.DEBUG_ENQUEUE"
    }
}
