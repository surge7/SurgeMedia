package com.surgemusic.app

import com.surgemusic.core.diag.SurgeLog
import java.awt.Color
import java.awt.Image
import java.awt.RenderingHints
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.image.BufferedImage
import javax.swing.SwingUtilities

/**
 * Finished-download desktop notification (quality pass D7a): a java.awt [SystemTray]
 * [TrayIcon] balloon per completed download. Main.kt fires it only while the main window
 * is NOT focused — a user looking at the app already sees the DONE card on the Downloads
 * tab, so a toast would be noise. The tray icon is created lazily at the first
 * notification and stays resident for the process lifetime: removing it early would cut
 * a still-visible balloon short (Windows), and the resident icon is also the anchor for
 * the next completion.
 *
 * Platform scope, deliberately honest: this is the Windows/Linux path. On macOS the AWT
 * tray exists but [TrayIcon.displayMessage] is not wired to Notification Center (no
 * balloon ever appears — the icon alone would be a stray menu-bar item), and a real
 * Notification Center post needs either a new dependency or a native bridge, both of
 * which the quality pass forbids — so [notifyDownloadDone] no-ops there and the feature
 * is deferred (the reason recorded here for the follow-up). On Linux, tray-less desktops
 * (modern GNOME) fail the [SystemTray.isSupported] probe: logged once, notifications
 * quietly disabled.
 *
 * The icon is painted programmatically (the brand mark simplified — Surge navy rounded
 * square, cyan down-arrow) so the desktop build carries no extra resource. Every call is
 * contained: a notification failure must never take a download down.
 */
internal object DesktopDownloadNotifier {

    /** One-time SystemTray probe; null = unavailable (unsupported, headless, or error). */
    private val trayIcon: TrayIcon? by lazy { createTrayIcon() }

    /** Shows one completion balloon; a no-op on macOS (deferred, see the class KDoc). */
    fun notifyDownloadDone(titleText: String, bodyText: String) {
        if (IsMacOs) return
        val icon = trayIcon ?: return
        // Balloons are an AWT surface — like every tray call, run it on the event thread.
        SwingUtilities.invokeLater {
            runCatching { icon.displayMessage(titleText, bodyText, TrayIcon.MessageType.INFO) }
                .onFailure { t ->
                    SurgeLog.warn("notify", "displayMessage failed: ${t.message ?: t::class.simpleName}")
                }
        }
    }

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
}
