package com.surgemusic.app.network

import com.surgemusic.app.IsMacOs
import com.surgemusic.app.IsWindows
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Poll cadence for default-route changes (desktop Wi-Fi-only enforcement). */
private const val POLL_INTERVAL_MS = 15_000L

/** Subprocess timeout for the per-OS probes — a hung probe must not stall the poll loop. */
private const val PROBE_TIMEOUT_MS = 8_000L

/**
 * Windows probe: the [PhysicalMediaType][windows.mediaType] of the adapter carrying the
 * default route. Wi-Fi NICs report `Native802.11`, Ethernet NICs `802.3`; Bluetooth PAN
 * and cellular modems report anything else. A command that exits cleanly with no output
 * means no default route (disconnected).
 */
private const val WINDOWS_PROBE =
    "\$r = Get-NetRoute -DestinationPrefix '0.0.0.0/0' -ErrorAction SilentlyContinue | " +
        "Sort-Object RouteMetric | Select-Object -First 1; if (\$r) { " +
        "\$a = Get-NetAdapter -InterfaceIndex \$r.InterfaceIndex -ErrorAction SilentlyContinue; " +
        "if (\$a) { [string]\$a.PhysicalMediaType } }"

/**
 * Pure classifiers of [DesktopNetworkMonitor]'s per-OS probes, extracted so plain JVM
 * tests can drive the parsing (same pattern as `DesktopLocaleMonitor`'s
 * [detectLocaleChange] / [languageOfOsTag]). Each returns the probe outcome as far as the
 * platform could tell: `true` = default route on Wi-Fi/Ethernet (unmetered), `false` =
 * disconnected or metered-only, `null` = probe failed — unknown.
 */

/**
 * macOS: [routeOutput] is `route -n get default` stdout ([ifaceRoute] extraction), [portsOutput]
 * is `networksetup -listallhardwareports` stdout. The route's interface is matched against
 * the port list; Wi-Fi / Ethernet (incl. Thunderbolt/USB LAN) hardware ports are unmetered,
 * everything else (Bluetooth PAN, WWAN) is metered. A missing interface line or an
 * unmatched device returns null — unknown.
 */
internal fun classifyMacInterface(routeOutput: String?, portsOutput: String?): Boolean? {
    val iface = routeOutput?.lineSequence()
        ?.map { it.trim() }
        ?.firstOrNull { it.startsWith("interface:") }
        ?.substringAfter(':')?.trim()
        .takeUnless { it.isNullOrEmpty() } ?: return null
    var pendingPort: String? = null
    portsOutput?.lineSequence()?.forEach { raw ->
        val line = raw.trim()
        when {
            line.startsWith("Hardware Port:") -> pendingPort = line.substringAfter(':').trim()
            line.startsWith("Device:") -> {
                if (line.substringAfter(':').trim() == iface) {
                    val port = pendingPort.orEmpty().lowercase()
                    return when {
                        port.isEmpty() -> null
                        "wi-fi" in port || "wifi" in port || "ethernet" in port -> true
                        else -> false
                    }
                }
                pendingPort = null
            }
        }
    }
    return null
}

/**
 * Windows: [raw] is the probe's stdout — the default-route adapter's PhysicalMediaType.
 * `Native802.11` (Wi-Fi) and `802.3` (Ethernet, incl. VPN TAPs) are unmetered; anything
 * else (WWAN, Bluetooth PAN) is metered. Blank output = no default route → false; the
 * caller maps a failed command to null before this runs.
 */
internal fun classifyWindowsMediaType(raw: String?): Boolean? = when {
    raw == null -> null
    raw.isBlank() -> false // clean exit, no output → no default route (disconnected)
    else -> {
        val media = raw.trim().lowercase()
        "802.11" in media || "802.3" in media
    }
}

/**
 * Linux: [routes] is `/proc/net/route`. The interface holding the default route
 * (destination `00000000`) decides: its `/sys/class/net/<iface>/wireless` presence
 * ([isWireless]) means Wi-Fi; `ppp*`/`wwan*`/`usb*` names are cellular/tethering (metered);
 * anything else is Ethernet. No default route = disconnected → false.
 */
internal fun classifyLinuxRoute(routes: String, isWireless: (String) -> Boolean): Boolean {
    val iface = routes.lineSequence().drop(1)
        .map { it.trim().split(Regex("\\s+")) }
        .firstOrNull { it.getOrNull(1) == "00000000" }
        ?.firstOrNull()
    return when {
        iface == null -> false
        isWireless(iface) -> true
        iface.startsWith("ppp") || iface.startsWith("wwan") || iface.startsWith("usb") -> false
        else -> true
    }
}

/**
 * Desktop Wi-Fi-only enforcement (plan: the desktop twin of androidMain's NetworkGate
 * pipeline): a daemon poll loop (15s cadence, [DesktopLocaleMonitor] pattern) samples the
 * default-route interface type; [AppContainer][com.surgemusic.app.AppContainer] combines
 * the result with the `wifiOnly` setting and pauses/resumes the download queue — the same
 * pause-and-track / resume-only-what-we-paused contract as androidMain.
 *
 * Per-platform probing:
 * - macOS: `route -n get default` (interface) + `networksetup -listallhardwareports`
 *   (device → hardware port), parsed by [classifyMacInterface].
 * - Windows: the PowerShell probe [WINDOWS_PROBE] (default-route adapter's
 *   PhysicalMediaType), parsed by [classifyWindowsMediaType].
 * - Linux: `/proc/net/route` + `/sys/class/net/<iface>/wireless`, parsed by
 *   [classifyLinuxRoute].
 *
 * [shouldProbe] gates the probe itself — AppContainer passes `{ settings.wifiOnly.value }`
 * so a disabled setting costs no subprocesses. A `null` probe (tool missing, command
 * failed) never pauses anything: the desktop app cannot distinguish a probe failure from
 * a genuinely metered link, and blocking downloads on our own ignorance is worse.
 * Lifecycles mirror [com.surgemusic.app.locale.DesktopLocaleMonitor]: [start] at desktop
 * startup, [stop] from the shutdown hook, both idempotent, loop on Dispatchers.IO.
 */
class DesktopNetworkMonitor(private val shouldProbe: () -> Boolean) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    /** Last probe result; null = never probed / probe failed → wiring treats it as unmetered. */
    private val _unmetered = MutableStateFlow<Boolean?>(null)
    val unmetered: StateFlow<Boolean?> = _unmetered.asStateFlow()

    /** Starts the poll loop (restarts it if already running). */
    fun start() {
        stop()
        job = scope.launch {
            while (isActive) {
                pollOnce()
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    /** Cancels the poll loop; safe to call repeatedly. */
    fun stop() {
        job?.cancel()
        job = null
    }

    /** One poll: probe (when gated on) → publish only on change. */
    private fun pollOnce() {
        if (!shouldProbe()) return
        val sample = when {
            IsMacOs -> macProbe()
            IsWindows -> windowsProbe()
            else -> linuxProbe()
        }
        if (sample != null && sample != _unmetered.value) _unmetered.value = sample
    }

    /** macOS probe: default-route interface → hardware-port classification. */
    private fun macProbe(): Boolean? {
        val route = runCommand("route", "-n", "get", "default")
        val ports = runCommand("networksetup", "-listallhardwareports")
        return classifyMacInterface(route, ports)
    }

    /** Windows probe: the default-route adapter's PhysicalMediaType via PowerShell. */
    private fun windowsProbe(): Boolean? {
        val out = runCommand(
            "powershell", "-NoProfile", "-NonInteractive", "-Command", WINDOWS_PROBE,
            timeoutMs = 20_000L, // PowerShell startup alone can take seconds
        )
        return classifyWindowsMediaType(out)
    }

    /** Linux probe: `/proc/net/route` + the `/sys/class/net/<iface>/wireless` marker. */
    private fun linuxProbe(): Boolean? = runCatching {
        val routes = Files.readString(Path.of("/proc/net/route"))
        classifyLinuxRoute(routes) { iface ->
            Files.exists(Path.of("/sys/class/net", iface, "wireless"))
        }
    }.getOrNull()

    /** Subprocess stdout, or null on any failure / non-zero exit / timeout. */
    private fun runCommand(vararg command: String, timeoutMs: Long = PROBE_TIMEOUT_MS): String? =
        runCatching {
            val process = ProcessBuilder(*command).start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            when {
                !process.waitFor(timeoutMs, TimeUnit.MILLISECONDS) -> {
                    process.destroyForcibly()
                    null
                }
                process.exitValue() != 0 -> null
                else -> output
            }
        }.getOrNull()
}
