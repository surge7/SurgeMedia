package com.surgemusic.app

import com.surgemusic.core.diag.SurgeLog
import com.surgemusic.core.downloads.DownloadItem
import com.surgemusic.core.downloads.DownloadStates
import java.awt.Color
import java.awt.Image
import java.awt.RenderingHints
import java.awt.SystemTray
import java.awt.Taskbar
import java.awt.TrayIcon
import java.awt.image.BufferedImage
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities

/**
 * The dock/taskbar seam for the notifier (quality pass D7a): a capability probe plus the
 * two calls the app needs, so the decision logic is unit-testable against a recording
 * fake — the real AWT surface ([AwtTaskbarSurface]) is only exercised by running the
 * packaged app, since a test cannot see the dock or the taskbar.
 */
internal interface TaskbarSurface {

    /** Whether the platform peer supports [feature] (e.g. [Taskbar.Feature.PROGRESS_VALUE]). */
    fun isSupported(feature: Taskbar.Feature): Boolean

    /** Overall progress percentage 0–100; negative disables the indicator (the AWT contract). */
    fun setProgress(percent: Int)

    /** One completion bounce/flash ([Taskbar.requestUserAttention]). */
    fun requestAttention()
}

/**
 * The default [TaskbarSurface] over the JDK's own `java.awt.Taskbar` — the macOS dock and
 * the Windows/Linux taskbar wherever the JDK ships a peer (Temurin 21's macOS peer
 * answers PROGRESS_VALUE and USER_ATTENTION, among others). Created lazily from
 * [DesktopDownloadNotifier]; every AWT touch is marshalled to the event thread and
 * contained, so a dock failure never takes a download down.
 */
internal class AwtTaskbarSurface private constructor(private val taskbar: Taskbar) : TaskbarSurface {

    override fun isSupported(feature: Taskbar.Feature): Boolean = taskbar.isSupported(feature)

    override fun setProgress(percent: Int) {
        onEdt { taskbar.setProgressValue(percent) }
    }

    override fun requestAttention() {
        onEdt { taskbar.requestUserAttention(true, false) }
    }

    /** Marshals one AWT touch onto the event thread, contained and logged once on failure. */
    private fun onEdt(block: () -> Unit) {
        SwingUtilities.invokeLater {
            runCatching(block).onFailure { t -> logTaskbarFailure("Taskbar call", t) }
        }
    }

    companion object {

        /** One probe; null = the JDK has no dock/taskbar peer here (or the probe failed). */
        fun create(): TaskbarSurface? {
            val supported = runCatching { Taskbar.isTaskbarSupported() }
                .onFailure { t -> logTaskbarFailure("Taskbar.isTaskbarSupported", t) }
                .getOrNull() ?: return null
            if (!supported) {
                SurgeLog.info("notify", "no dock/taskbar peer — dock progress and attention are disabled")
                return null
            }
            return runCatching { AwtTaskbarSurface(Taskbar.getTaskbar()) }
                .onFailure { t -> logTaskbarFailure("Taskbar.getTaskbar", t) }
                .getOrNull()
        }
    }
}

/**
 * Finished-download desktop signals + download progress on the application icon
 * (quality pass D7a, finishing plan finding D7). Per platform:
 *
 * - Windows / Linux: a java.awt [SystemTray] [TrayIcon] balloon per completed download,
 *   plus taskbar progress where the JDK ships a peer; Linux tray-less desktops (modern
 *   GNOME) fail the [SystemTray.isSupported] probe — logged once, notifications quietly
 *   disabled.
 * - macOS: no balloon ([TrayIcon.displayMessage] is not wired to Notification Center —
 *   the icon alone would be a stray menu-bar item), so a completion bounces the dock
 *   icon ([Taskbar.requestUserAttention]) instead, and the dock icon shows overall
 *   download progress while items are active ([onQueueChanged]).
 *
 * All dock/taskbar effects ride the JDK's own `java.awt.Taskbar` — no new dependency, no
 * native bridge — and take effect only where the platform peer reports support
 * ([Taskbar.isTaskbarSupported] plus the per-feature [Taskbar.isSupported]). The AWT side
 * sits behind the [TaskbarSurface] seam so the decision logic is unit-testable with a
 * fake; the real dock/taskbar rendering can only be confirmed by running the packaged app.
 *
 * Main.kt fires the completion signal only while the main window is NOT focused — a user
 * looking at the app already sees the DONE card on the Downloads tab, so a toast would be
 * noise — and feeds every queue emission to [onQueueChanged], which pushes only actual
 * changes (the queue emits about once a second per torrent). The tray icon is created
 * lazily at the first notification and stays resident for the process lifetime: removing
 * it early would cut a still-visible balloon short (Windows), and the resident icon is
 * also the anchor for the next completion.
 *
 * The tray icon is painted programmatically (the brand mark simplified — Surge navy
 * rounded square, cyan down-arrow) so the desktop build carries no extra resource. Every
 * call is contained: a notification or dock failure must never take a download down.
 */
internal object DesktopDownloadNotifier {

    /**
     * Test seam: when set, takes the place of the lazily created [AwtTaskbarSurface] so
     * the queue/attention logic runs against a fake. Production leaves it null forever.
     */
    @Volatile internal var surfaceForTest: TaskbarSurface? = null

    /** Test seam for the platform branch (mirrors [IsMacOs], which is a val): null = real OS. */
    @Volatile internal var macOsForTest: Boolean? = null

    /** Lazily created real surface; null = the JDK has no dock/taskbar peer here. */
    private val realSurface: TaskbarSurface? by lazy { AwtTaskbarSurface.create() }

    /** Last pushed dock-progress value; null = nothing pushed yet, [PROGRESS_CLEAR] = idle. */
    private var pushed: Int? = null

    /**
     * Dock/taskbar progress (quality pass D7a): overall percentage over the items still in
     * [DownloadStates.FGS] (QUEUED / DOWNLOADING / PAUSED / FINALIZING — history entries
     * don't count), pushed only on an actual change; a queue with no active items clears
     * the indicator once. Safe to call on every queue emission.
     */
    fun onQueueChanged(items: List<DownloadItem>) {
        val surface = surface() ?: return
        val supportsProgress = probe(surface, Taskbar.Feature.PROGRESS_VALUE) ?: return
        if (!supportsProgress) return
        val active = items.filter { it.state in DownloadStates.FGS }
        val target = if (active.isEmpty()) PROGRESS_CLEAR else percentOf(active)
        if (pushed == target) return
        pushed = target
        contained("Taskbar.setProgressValue") { surface.setProgress(target) }
    }

    /**
     * Shows one completion signal: the system-tray balloon on Windows/Linux, the dock
     * bounce on macOS (the balloon is not wired to Notification Center there, see the
     * class KDoc). The Main.kt gate (window not focused, once per completion) applies to
     * both branches.
     */
    fun notifyDownloadDone(titleText: String, bodyText: String) {
        if (macOsForTest ?: IsMacOs) {
            val surface = surface() ?: return
            val attention = probe(surface, Taskbar.Feature.USER_ATTENTION) ?: return
            if (!attention) return
            contained("Taskbar.requestUserAttention") { surface.requestAttention() }
            return
        }
        val icon = trayIcon ?: return
        // Balloons are an AWT surface — like every tray call, run it on the event thread.
        SwingUtilities.invokeLater {
            runCatching { icon.displayMessage(titleText, bodyText, TrayIcon.MessageType.INFO) }
                .onFailure { t ->
                    SurgeLog.warn("notify", "displayMessage failed: ${t.message ?: t::class.simpleName}")
                }
        }
    }

    /** Clears the test seams' memory so each test starts from a fresh dedupe state. */
    internal fun resetForTest() {
        pushed = null
    }

    /** The surface to talk to: the injected fake under test, else the lazily created AWT one. */
    private fun surface(): TaskbarSurface? = surfaceForTest ?: realSurface

    /** Per-feature probe, contained: null = the probe itself failed (the notifier goes inert). */
    private fun probe(surface: TaskbarSurface, feature: Taskbar.Feature): Boolean? =
        runCatching { surface.isSupported(feature) }
            .onFailure { t -> logTaskbarFailure("Taskbar.isSupported($feature)", t) }
            .getOrNull()

    /** Contained surface call: logged once on failure, never propagated to the caller. */
    private fun contained(what: String, block: () -> Unit) {
        runCatching(block).onFailure { t -> logTaskbarFailure(what, t) }
    }

    /** Overall percentage over [active] — sum(done)/sum(total), whole percent (truncated). */
    private fun percentOf(active: List<DownloadItem>): Int {
        val total = active.sumOf { it.bytesTotal }
        if (total <= 0) return 0
        val done = active.sumOf { it.bytesDone }
        return (done * 100 / total).toInt().coerceIn(0, 100)
    }

    /** One-time SystemTray probe; null = unavailable (unsupported, headless, or error). */
    private val trayIcon: TrayIcon? by lazy { createTrayIcon() }

    /**
     * Adds a resident tray icon; returns null (and logs once) when the platform has no
     * tray or the toolkit is headless — [SystemTray.getSystemTray] throws
     * HeadlessException before [isSupported] is even reached in a headless JVM.
     */
    private fun createTrayIcon(): TrayIcon? = runCatching {
        if (!SystemTray.isSupported()) {
            SurgeLog.info("notify", "no system tray — finished-download notifications are disabled")
            return null
        }
        TrayIcon(trayImage(), "Surge Media").apply {
            isImageAutoSize = true
            SystemTray.getSystemTray().add(this)
        }
    }.onFailure { t ->
        SurgeLog.warn(
            "notify",
            "SystemTray unavailable — finished-download notifications are disabled: ${t.message ?: t::class.simpleName}",
        )
    }.getOrNull()

    /** 16×16 programmatic mark: Surge navy rounded square, cyan down-arrow. */
    private fun trayImage(): Image {
        val size = 16
        val image = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.color = Color(0x0B, 0x0E, 0x17) // SurgeBackground
            g.fillRoundRect(0, 0, size, size, 6, 6)
            g.color = Color(0x00, 0xE5, 0xFF) // SurgeCyan
            g.drawLine(8, 3, 8, 9) // arrow shaft
            g.drawLine(5, 7, 8, 10) // chevron, left half
            g.drawLine(8, 10, 11, 7) // chevron, right half
        } finally {
            g.dispose()
        }
        return image
    }

    /** `java.awt.Taskbar.setProgressValue`'s own "disable" value, pushed when the queue idles. */
    private const val PROGRESS_CLEAR = -1
}

/** First dock/taskbar-path failure logs once; later ones stay silent (the queue emits ~1/s). */
private val taskbarFailureLogged = AtomicBoolean(false)

private fun logTaskbarFailure(what: String, t: Throwable) {
    if (taskbarFailureLogged.compareAndSet(false, true)) {
        SurgeLog.warn("notify", "$what failed: ${t.message ?: t::class.simpleName}")
    }
}
