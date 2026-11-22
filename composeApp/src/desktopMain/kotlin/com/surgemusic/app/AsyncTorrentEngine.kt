package com.surgemusic.app

import com.surgemusic.core.diag.SurgeLog
import com.surgemusic.core.engine.EngineEvent
import com.surgemusic.core.engine.TorrentEngine
import com.surgemusic.core.engine.TorrentFileInfo
import com.surgemusic.core.engine.jvm.JLibTorrentEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * The desktop engine seam (quality pass D4): [JLibTorrentEngine]'s constructor starts the
 * native libtorrent session and was measured at ~0.3–1 s cold (~10 ms warm) on the dev
 * machine, and on desktop the container's `by lazy` used to be first touched while
 * composing the window on the AWT event thread (the `App()` argument chain reaches it:
 * downloadsViewModel → downloadManager → engine) — so the first frame waited out the
 * whole construction. This proxy constructs instantly, starts the real engine on
 * Dispatchers.IO, and the UI composes while the native session warms up in the
 * background. Android keeps its prewarm thread instead (MainActivity.onCreate): its
 * first composition blocks on the same `by lazy` lock only when it outruns the prewarm.
 *
 * Contract:
 * - [events] is subscribable from construction — the relay attaches to the real engine's
 *   events BEFORE readiness is published, and no torrent can exist before readiness
 *   (every engine call is gated on it), so no event can slip past the relay.
 * - Suspending callers — AppContainer.prepare / startDownload — use [await] and wait
 *   without blocking their (UI) dispatcher.
 * - Non-suspending calls (DownloadManager's pump and pause/resume/cancel/remove
 *   pass-throughs) block on [ready]. The pump runs on the manager's Dispatchers.Default
 *   workers, but DownloadsViewModel's pass-throughs run on the AWT thread: a Downloads-tab
 *   action against the still-starting engine — pausing a restored DOWNLOADING row (items
 *   apply to the list before the pump parks) or removing a terminal history row (its
 *   engine teardown) — parks Main for up to the remaining construction: bounded ≤ ~1 s
 *   and only within the first second after launch. In steady state the latch is complete
 *   and every call returns through it instantly.
 * - A construction failure must not hang callers: [await] and [ready] rethrow it — the
 *   pump turns a throwing start into a FAILED item — and the construction coroutine
 *   rethrows into the default handler, which the desktop crash log records
 *   (Main.kt's installCrashLog), preserving the old composition-time crash's visibility.
 */
class AsyncTorrentEngine : TorrentEngine {

    /** Hosts the construction coroutine (and nothing else); cancelled by [close]. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Readiness latch: completed with the real engine, or exceptionally with its
     * construction failure. Completed (or failed) only from the construction coroutine or
     * a [close] racing it; [realEngine] is published first so that race still sees the
     * engine when there is one to stop.
     */
    private val readyLatch = CompletableDeferred<TorrentEngine>()

    @Volatile
    private var realEngine: TorrentEngine? = null

    /**
     * Event relay: subscribable from construction (DownloadManager's init collector
     * attaches before the real engine exists) and forwarded verbatim once the real
     * engine is up. Same buffer sizing as the real engine's own hub (its 256 default):
     * terminal events ride suspending emit end-to-end (a stalled collector delays the
     * engine's poll loop a tick instead of dropping a Completed), progress stays
     * best-effort.
     */
    private val relay = MutableSharedFlow<EngineEvent>(extraBufferCapacity = RELAY_BUFFER)

    override val events: SharedFlow<EngineEvent> = relay

    init {
        scope.launch {
            val engine = try {
                JLibTorrentEngine()
            } catch (t: Throwable) {
                readyLatch.completeExceptionally(t)
                SurgeLog.error("engine", "engine start failed: ${t.message ?: t::class.simpleName}")
                throw t // default handler → crash.log, like the old composition-time crash
            }
            if (!isActive) {
                // close() raced the construction: nobody owns this engine any more —
                // stop it here instead of publishing an engine that was already
                // declared failed (see [close]).
                runCatching { engine.close() }
                return@launch
            }
            // Relay BEFORE publishing readiness — UNDISPATCHED so the collector is
            // subscribed inside this call, strictly before the latch publishes: nothing
            // can emit until an engine call passes the latch, and every collector
            // attaches before the first call.
            launch(start = CoroutineStart.UNDISPATCHED) {
                engine.events.collect { relay.emit(it) }
            }
            realEngine = engine
            readyLatch.complete(engine)
            SurgeLog.info("engine", "libtorrent session started (async)")
        }
    }

    /** Suspending readiness for callers on a dispatchable thread — see the class KDoc. */
    suspend fun await(): TorrentEngine = readyLatch.await()

    /** Blocking readiness for [TorrentEngine]'s non-suspending methods — see the class KDoc. */
    private fun ready(): TorrentEngine = runBlocking { readyLatch.await() }

    override fun start(id: String, torrentBytes: ByteArray, targetDir: String, wantedFiles: Set<Int>) =
        ready().start(id, torrentBytes, targetDir, wantedFiles)

    override fun parseFiles(torrentBytes: ByteArray): List<TorrentFileInfo> =
        ready().parseFiles(torrentBytes)

    override fun pause(id: String) = ready().pause(id)

    override fun resume(id: String) = ready().resume(id)

    override fun cancel(id: String) = ready().cancel(id)

    override fun setWantedFiles(id: String, wantedFiles: Set<Int>) =
        ready().setWantedFiles(id, wantedFiles)

    override fun listenPort(): Int = ready().listenPort()

    /**
     * Stops the construction (a session still building cannot be aborted — the init
     * block notices the cancelled scope on return and stops the engine it built) and,
     * when the real engine exists, stops its native session — synchronous, ~0.75 s
     * measured; callers bound it (Main.kt's quit shutdown runs this under a
     * watchdog-enforced timeout, off the UI thread). When close races the construction,
     * the readiness latch is failed instead: late awaiters get an error, never a live
     * engine that nobody will ever close.
     */
    override fun close() {
        scope.cancel()
        val engine = realEngine
        if (engine != null) {
            runCatching { engine.close() }
        } else {
            readyLatch.completeExceptionally(
                IllegalStateException("engine closed while it was still starting"),
            )
        }
    }

    private companion object {
        /** Relay buffer — the engine hub's own default, so back-pressure behaves identically. */
        const val RELAY_BUFFER = 256
    }
}
