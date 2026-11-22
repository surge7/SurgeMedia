package com.surgemusic.app.window

import com.surgemusic.app.io.storeAtomicPrivate
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch

/**
 * One snapshot of the desktop window geometry (quality pass D5): size and floating
 * position in dp, plus whether the window was maximized when persisted. `x`/`y` are
 * null while the position was never anchored (a fresh, still-centered window) — such a
 * snapshot persists size only and restores centered, so "never moved" never becomes
 * "stuck in the top-left corner".
 */
data class WindowSnapshot(
    val widthDp: Float,
    val heightDp: Float,
    val xDp: Float?,
    val yDp: Float?,
    val maximized: Boolean,
)

/**
 * Desktop window state persistence (quality pass D5): `java.util.Properties` at
 * `~/.surgemusic/window-state.properties` — the `settings.properties` pattern (atomic
 * private writes, daemon flush thread, missing/corrupt file loads as defaults) applied to
 * the window geometry, saved continuously as the window moves/resizes (see Main.kt's
 * debounced snapshotFlow collector) so every quit path — including the D3 watchdog halt —
 * finds the geometry already on disk.
 *
 * The write path mirrors [com.surgemusic.app.settings.DesktopSettingsStore]: `save`
 * enqueues on the single-threaded daemon [persistScope] — last write wins on disk in
 * call order, and no file IO ever runs on the UI (AWT EDT) thread. A failed flush is
 * swallowed; a missing or corrupt file restores the app defaults (1080×720 centered).
 */
class DesktopWindowStateStore(
    private val homeDir: Path = Path.of(System.getProperty("user.home")),
) {
    private val propsFile = homeDir.resolve(DIR).resolve(FILE)

    /** All disk writes on one daemon thread: flush order matches save order. */
    private val persistScope = CoroutineScope(
        Executors.newSingleThreadExecutor { r -> Thread(r, "surgemusic-window-persist").apply { isDaemon = true } }
            .asCoroutineDispatcher(),
    )

    /**
     * Reads the persisted snapshot, or null when absent/corrupt (→ the caller applies the
     * centered defaults). Size values are sanity-clamped here (positive, non-absurd);
     * off-screen-position handling is a display-dependent concern and stays in Main.kt.
     */
    fun load(): WindowSnapshot? {
        val props = Properties()
        runCatching {
            Files.newInputStream(propsFile).use { props.load(it) }
        } // missing or unreadable file → null (defaults)
        val width = props.getProperty(KEY_WIDTH)?.toFloatOrNull() ?: return null
        val height = props.getProperty(KEY_HEIGHT)?.toFloatOrNull() ?: return null
        if (width < MIN_SIZE_DP || height < MIN_SIZE_DP || width > MAX_SIZE_DP || height > MAX_SIZE_DP) return null
        val x = props.getProperty(KEY_X)?.toFloatOrNull()
        val y = props.getProperty(KEY_Y)?.toFloatOrNull()
        // Both or neither: a half-written position is no position.
        val position = if (x != null && y != null && x > -MAX_SIZE_DP && y > -MAX_SIZE_DP) x to y else null
        return WindowSnapshot(
            widthDp = width,
            heightDp = height,
            xDp = position?.first,
            yDp = position?.second,
            maximized = props.getProperty(KEY_MAXIMIZED)?.toBooleanStrictOrNull() ?: false,
        )
    }

    /** Persists [snapshot] (atomic replace, 0600 — see [storeAtomicPrivate]); best-effort. */
    fun save(snapshot: WindowSnapshot) {
        persistScope.launch {
            runCatching {
                Properties().apply {
                    setProperty(KEY_WIDTH, snapshot.widthDp.toString())
                    setProperty(KEY_HEIGHT, snapshot.heightDp.toString())
                    snapshot.xDp?.let { setProperty(KEY_X, it.toString()) }
                    snapshot.yDp?.let { setProperty(KEY_Y, it.toString()) }
                    setProperty(KEY_MAXIMIZED, snapshot.maximized.toString())
                }.storeAtomicPrivate(propsFile)
            } // failed flush is swallowed — geometry loss is cosmetic
        }
    }

    private companion object {
        const val DIR = ".surgemusic"
        const val FILE = "window-state.properties"
        const val KEY_WIDTH = "width"
        const val KEY_HEIGHT = "height"
        const val KEY_X = "x"
        const val KEY_Y = "y"
        const val KEY_MAXIMIZED = "maximized"

        /** Sanity bounds for the persisted size (dp) — 40..10000 covers any real display. */
        const val MIN_SIZE_DP = 40f
        const val MAX_SIZE_DP = 10_000f
    }
}
