package com.surgemusic.app.login

import com.surgemusic.app.IsWindows
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.net.ServerSocket
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/**
 * Desktop browser sign-in — the click-once twin of androidMain's WebViewLoginScreen.
 *
 * rutracker sits behind Cloudflare, so the app can't POST credentials itself. Instead
 * [capture] launches the user's real Chromium browser (Chrome / Edge / Yandex — see
 * [findChromiumBrowser]) on the tracker's login page in a dedicated login profile with
 * the DevTools remote-debugging port open. The user signs in inside that ordinary
 * browser window (Cloudflare passes because it IS a real browser); meanwhile we poll
 * the page session's cookie jar over the DevTools websocket — one socket kept for the
 * whole capture, standalone cookie getters only, because Cloudflare fingerprints CDP
 * attach churn and `Network.enable` (see [CookieSocket]). As soon as the jar holds the
 * login cookie (`bb_session`) — the browser is then navigated to the tracker's
 * challenge-protected search endpoint ([clearanceProbeUrl]): login.php never runs a
 * Cloudflare challenge, so harvesting there ships the profile's stale `cf_clearance`,
 * which tracker.php rejects with 403 "Just a moment" even under a valid session
 * (verified 2026-11-28 on the target machine) — solving the challenge on the endpoint
 * the app itself calls refreshes the clearance before we assemble the raw Cookie
 * header for the tracker host and pair it with the browser's own User-Agent (read
 * from `/json/version`), which is exactly the pairing Cloudflare requires
 * (cf_clearance is UA-bound). The browser is then closed; the profile is kept so
 * challenge state (`cf_clearance`, `cf_chl*`) survives between attempts — Cloudflare
 * passes more easily on retry and on the next login. The caller persists + validates
 * the [CapturedSession] through the normal session store.
 *
 * One launch-arg subtlety: a DevTools port alone makes Chromium flag itself as automated
 * (`navigator.webdriver === true`), which Cloudflare then challenges forever — so the
 * launch also carries `--disable-blink-features=AutomationControlled` (see
 * [browserLaunchArgs]).
 *
 * Why a separate profile: Chrome only accepts `--remote-debugging-port` with a
 * non-default `--user-data-dir`, and the user's normal profile is never touched. The
 * login profile lives under `~/.surgemusic` ([defaultLoginProfile]), next to the
 * session store — no new privacy surface. Tests that want the old delete-after behavior
 * pass a temp dir plus `deleteProfile = true`. Safari and Firefox expose no such debug
 * protocol — for those the manual Cookie/User-Agent import remains.
 */
object BrowserLoginCapture {

    /** A session captured from the browser — same shape as the manual import fields. */
    data class CapturedSession(val cookieHeader: String, val userAgent: String)

    sealed interface Result {
        data class Success(val session: CapturedSession) : Result
        data object BrowserClosed : Result
        data class Error(val message: String) : Result
    }

    private val json = Json { ignoreUnknownKeys = true }

    /** Continuous challenge-title duration after which [capture] reports a loop via [onChallengeLoop]. */
    private val challengeLoopAfter: Duration = Duration.ofSeconds(60)

    /**
     * Window after a probe navigate past which the page still sitting on the login URL
     * means the navigation was silently swallowed — re-send, up to [maxProbeNavigates].
     * Nanos constant (like [gracefulCloseTimeoutNanos]): a Duration val would trip
     * detekt's MagicNumber on the `10`.
     */
    private const val probeRetryAfterNanos = 10_000_000_000L

    /** Probe navigate cap; past it the clearance phase degrades to the plain harvest instead of looping forever. */
    private const val maxProbeNavigates = 3

    /** `taskkill` exit codes meaning the graceful close was accepted or the browser is already gone. */
    private val gracefulCloseExitCodes = setOf(0, 128)

    /** How long a WM_CLOSE-accepted Chromium gets to shut down cleanly before the hard kill. */
    private const val gracefulCloseTimeoutNanos = 5_000_000_000L

    /**
     * First Chromium-based browser found, in preference order (Chrome, Edge, Yandex,
     * Brave, Chromium, Opera). `$CHROME_BIN` wins when set (handy on CI). Null when no
     * supported browser is installed — the UI then falls back to manual import.
     *
     * Windows looks in `Program Files`, `Program Files (x86)` and `%LOCALAPPDATA%`
     * (Chromium browsers install per-user by default, so the last one is the common
     * location for Yandex/Brave/Chromium/Opera). Edge ships preinstalled on Windows 11,
     * so browser sign-in works out of the box there.
     */
    fun findChromiumBrowser(): Path? {
        System.getenv("CHROME_BIN")?.takeIf { Files.isExecutable(Path.of(it)) }?.let { return Path.of(it) }
        val home = System.getProperty("user.home")
        val candidates = sequence {
            if (System.getProperty("os.name").lowercase().contains("mac")) {
                yield("/Applications/Google Chrome.app/Contents/MacOS/Google Chrome")
                yield("/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge")
                yield("/Applications/Yandex.app/Contents/MacOS/Yandex")
                yield("/Applications/Brave Browser.app/Contents/MacOS/Brave Browser")
                yield("/Applications/Chromium.app/Contents/MacOS/Chromium")
                yield("/Applications/Opera.app/Contents/MacOS/Opera")
                yield("$home/Applications/Google Chrome.app/Contents/MacOS/Google Chrome")
            } else if (System.getProperty("os.name").startsWith("Windows")) {
                val pf = System.getenv("ProgramFiles") ?: "C:\\Program Files"
                val pf86 = System.getenv("ProgramFiles(x86)") ?: "C:\\Program Files (x86)"
                val lad = System.getenv("LOCALAPPDATA") ?: "$home\\AppData\\Local"
                // Chrome: machine-wide (64-bit in Program Files, 32-bit in (x86)) or per-user.
                yield("$pf\\Google\\Chrome\\Application\\chrome.exe")
                yield("$pf86\\Google\\Chrome\\Application\\chrome.exe")
                yield("$lad\\Google\\Chrome\\Application\\chrome.exe")
                // Edge: ships preinstalled on Windows 11; the classic install root is (x86).
                yield("$pf86\\Microsoft\\Edge\\Application\\msedge.exe")
                yield("$pf\\Microsoft\\Edge\\Application\\msedge.exe")
                yield("$lad\\Microsoft\\Edge\\Application\\msedge.exe")
                yield("$lad\\Yandex\\YandexBrowser\\Application\\browser.exe")
                yield("$pf\\Yandex\\YandexBrowser\\Application\\browser.exe")
                yield("$pf\\BraveSoftware\\Brave-Browser\\Application\\brave.exe")
                yield("$lad\\BraveSoftware\\Brave-Browser\\Application\\brave.exe")
                yield("$lad\\Chromium\\Application\\chrome.exe")
                yield("$lad\\Programs\\Opera\\opera.exe")
                yield("$pf\\Opera\\opera.exe")
            } else {
                yield("/usr/bin/google-chrome-stable")
                yield("/usr/bin/google-chrome")
                yield("/usr/bin/chromium-browser")
                yield("/usr/bin/chromium")
                yield("/snap/bin/chromium")
                yield("/usr/bin/yandex-browser")
            }
        }
        return candidates.map(Path::of).firstOrNull { Files.isExecutable(it) }
    }

    /**
     * Launches [browser] on [loginUrl] and polls its cookies until [requiredCookie]
     * (default `bb_session`) appears for the login URL's host. Once seen, waits up to
     * [optionalGrace] for [optionalCookie] (`cf_clearance`) too, then navigates the
     * browser to [clearanceProbeUrl] and keeps polling until the page sits on that
     * search endpoint with a non-challenge title — only there does Cloudflare run the
     * managed challenge whose FRESH `cf_clearance` tracker.php demands (a stale one
     * 403s even under a valid `bb_session`); without a challenge the probe page just
     * loads and the harvest proceeds unchanged. Degrade, never hang: a refused
     * navigate (dead socket) or a page that never leaves the login URL after
     * [maxProbeNavigates] tries ([probeRetryAfter] apart) falls back to the plain
     * harvest and leaves the pass/fail call to validation. The deadline expiring
     * inside the clearance phase fails with a distinct "Cloudflare clearance" message.
     * [extraArgs] lets tests run `--headless=new`; the real flow opens a visible window.
     *
     * Profile: [profileDir] (tests pass a temp dir there) or, by default, the persistent
     * [defaultLoginProfile] — kept after the capture, because challenge state
     * (`cf_clearance`, `cf_chl*`) surviving between attempts is what makes Cloudflare
     * pass on retry and on the next login; `deleteProfile = true` restores the old
     * delete-on-exit behavior for throwaway dirs. [onChallengeLoop] fires once when the
     * page has sat on a Cloudflare interstitial ([isChallengeTitle]) continuously for
     * over [challengeLoopAfter] — a UI hint, never an abort: the user may still get
     * through.
     *
     * Debug port: the browser starts with `--remote-debugging-port=0` — Chrome binds a
     * free port itself (no `freePort()` bind race) and writes the port it picked to
     * `<profileDir>/DevToolsActivePort` (first line). Chrome never deletes that file on
     * exit, so with the persistent login profile a stale port from a previous run
     * survives — the file is therefore cleared before launch, and a port read from it
     * is never trusted verbatim: the discovery loop verifies every candidate against
     * `GET /json/version`, one call that proves both the port's liveness and the
     * browser's User-Agent (see [awaitVerifiedDevtoolsEndpoint]). Browsers that never
     * produce a verified port fall back to the old fixed-port relaunch, verified the
     * same way.
     */
    suspend fun capture(
        browser: Path,
        loginUrl: String,
        requiredCookie: String = "bb_session",
        optionalCookie: String = "cf_clearance",
        extraArgs: List<String> = emptyList(),
        timeout: Duration = Duration.ofMinutes(5),
        optionalGrace: Duration = Duration.ofSeconds(8),
        profileDir: Path? = null,
        deleteProfile: Boolean = false,
        onStatus: (String) -> Unit = {},
        onChallengeLoop: () -> Unit = {},
    ): Result = withContext(Dispatchers.IO) {
        val host = runCatching { URI(loginUrl).host }.getOrNull()
            ?: return@withContext Result.Error("cannot parse host from $loginUrl")
        val profile = (profileDir ?: defaultLoginProfile()).also { Files.createDirectories(it) }
        val client = OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
        val cookieSocket = CookieSocket(client)
        var process: Process? = null
        try {
            // Chrome does NOT delete DevToolsActivePort on exit, so with the persistent
            // profile the previous run's port survives here — and reading that stale
            // value verbatim is what made 0.4.2 sit 25 s on a dead port, fail with
            // "browser did not open a debug port" and close the browser mid-login.
            // Clear it best-effort; the verified discovery below re-reads whatever
            // Chrome writes fresh.
            runCatching { Files.deleteIfExists(profile.resolve("DevToolsActivePort")) }
            onStatus("launching")
            var current = launchBrowser(browser, loginUrl, profile, extraArgs, debugPort = 0)
            process = current
            val (port, userAgent) = awaitVerifiedDevtoolsEndpoint(client, profile, Duration.ofSeconds(15)) ?: run {
                // Browser never produced a verified port — relaunch the old way, on a fixed port.
                stopProcess(current)
                val fixedPort = freePort()
                current = launchBrowser(browser, loginUrl, profile, extraArgs, debugPort = fixedPort)
                process = current
                awaitVerifiedDevtoolsUserAgent(client, fixedPort, Duration.ofSeconds(25))
                    ?.let { DevtoolsEndpoint(fixedPort, it) }
                    ?: return@withContext Result.Error("browser did not open a debug port (crashed?)")
            }
            onStatus("waiting for login")
            val deadline = System.nanoTime() + timeout.toNanos()
            var requiredSeenAt = 0L
            var challengeSince = 0L
            var challengeLoopReported = false
            // Clearance-phase state; empty probeUrl = plain login polling. lastNavigateAt
            // == 0L means "no probe navigate sent yet" — the first one goes out on the
            // first iteration that finds the session complete.
            var probeUrl = ""
            var probePage = ""
            var lastNavigateAt = 0L
            var navigateAttempts = 0
            while (System.nanoTime() < deadline) {
                coroutineContext.ensureActive()
                if (!current.isAlive) return@withContext Result.BrowserClosed
                val target = pageTarget(client, port)
                val cookies = target?.let { cookieSocket.fetch(it.webSocketDebuggerUrl) }.orEmpty()
                val header = assembleCookieHeader(cookies, host)
                val now = System.nanoTime()
                val hasRequired = cookies.any { it.name == requiredCookie && domainMatches(it.domain, host) }
                val hasOptional = optionalCookie.isBlank() ||
                    cookies.any { it.name == optionalCookie && domainMatches(it.domain, host) }
                if (hasRequired) {
                    if (requiredSeenAt == 0L) requiredSeenAt = System.nanoTime()
                    if (hasOptional || now - requiredSeenAt >= optionalGrace.toNanos()) {
                        // Session complete — but harvesting NOW would ship the profile's
                        // STALE cf_clearance: login.php never runs a challenge, so nothing
                        // refreshes it, and tracker.php answers 403 "Just a moment" on a
                        // stale clearance even under a valid bb_session (verified
                        // 2026-11-28: same cookie set, index.php 200, tracker.php 403;
                        // after a real browser solved the challenge on tracker.php, the
                        // harvested set passed both). Steer the visible browser to the
                        // challenge-protected search endpoint and wait the challenge out
                        // there; without a challenge this is a quick no-op (page loads,
                        // title is normal, next iteration harvests).
                        if (probeUrl.isEmpty()) {
                            probeUrl = clearanceProbeUrl(loginUrl)
                            probePage = probeUrl.substringBefore('?').substringAfterLast('/')
                            onStatus("waiting for Cloudflare clearance")
                        }
                        // Harvest only off a page that demonstrably moved to the probe
                        // endpoint with a non-challenge title — a still-login.php URL
                        // (navigate silently swallowed) or an interstitial title means
                        // the fresh clearance does not exist yet; this iteration's fetch
                        // above already got the post-navigation cookie set.
                        if (target != null && target.url.contains(probePage) && !isChallengeTitle(target.title)) {
                            onStatus("captured")
                            return@withContext Result.Success(CapturedSession(header, userAgent))
                        }
                        // Re-send only while the page never left the login URL —
                        // re-navigating mid-challenge would restart the very challenge
                        // we are waiting out. ~10 s per attempt, at most three, then
                        // give up probing: a refused send (dead socket) or a swallowed
                        // navigation degrades to the old harvest, validation decides.
                        val pageNeverLeftLogin = target != null && !target.url.contains(probePage)
                        val navigateRetryDue = lastNavigateAt == 0L ||
                            now - lastNavigateAt >= probeRetryAfterNanos
                        if (pageNeverLeftLogin && navigateRetryDue) {
                            if (navigateAttempts >= maxProbeNavigates || !cookieSocket.navigate(probeUrl)) {
                                onStatus("captured")
                                return@withContext Result.Success(CapturedSession(header, userAgent))
                            }
                            navigateAttempts++
                            lastNavigateAt = now
                        }
                    }
                }
                // Challenge-loop detection: while the page title stays on a Cloudflare
                // interstitial, remember when that streak began; after a full minute of
                // the challenge not resolving, hint the UI once. Deliberately non-fatal —
                // the user may still tick through. A non-challenge title resets the streak.
                // Covers the probe page too — that is where the challenge now happens.
                if (target != null && isChallengeTitle(target.title)) {
                    if (challengeSince == 0L) challengeSince = now
                    if (!challengeLoopReported && now - challengeSince >= challengeLoopAfter.toNanos()) {
                        challengeLoopReported = true
                        onChallengeLoop()
                    }
                } else {
                    challengeSince = 0L
                }
                delay(1_500)
            }
            // Distinct message when the deadline expires inside the clearance phase: the
            // login cookies were fine — the challenge on the probe endpoint is what
            // never cleared, so the bb_session timeout text would mislead the user.
            if (probeUrl.isNotEmpty()) {
                Result.Error("timed out waiting for Cloudflare clearance (challenge page did not clear)")
            } else {
                Result.Error("timed out waiting for $requiredCookie cookie")
            }
        } catch (e: IOException) {
            Result.Error(e.message ?: "failed to launch ${browser.fileName}")
        } finally {
            // NonCancellable: on CANCEL the coroutine is already cancelled when the
            // finally runs, so the delays below would throw on the spot — skipping the
            // graceful-kill wait and (for throwaway profiles) the cookie-bearing deletion.
            withContext(NonCancellable) {
                cookieSocket.close()
                process?.let { stopProcess(it) }
                client.dispatcher.executorService.shutdown()
                if (deleteProfile) deleteQuietly(profile)
            }
        }
    }

    /**
     * Launch args for the capture browser: binary first, DevTools port, login profile,
     * the fixed window flags, [extraArgs] (tests add `--headless=new` there), [loginUrl]
     * last. Internal so tests can pin the exact args both capture paths (port-0 launch
     * and fixed-port fallback relaunch) start the browser with.
     *
     * Why `--disable-blink-features=AutomationControlled`, applied unconditionally (not
     * only once a challenge shows up): launching with `--remote-debugging-port` makes
     * Chromium enable its AutomationControlled runtime feature, so pages see
     * `navigator.webdriver === true`. Measured on the real site, same fresh profile,
     * same URL: the port alone → `webdriver = true` and the "Just a moment..."
     * interstitial; with this flag → `webdriver = false` and the real page, no
     * challenge. Cloudflare's bot management reads that signal and re-challenges
     * automation-flagged clients forever — even after the user ticks "Verify you are
     * human" — so suppressing it restores a clean browser identity. The DevTools port
     * itself stays open: the cookie polling over the single CDP socket ([CookieSocket])
     * depends on it, and the flag doesn't disturb the CDP connection, so the harvest
     * keeps working as before.
     */
    internal fun browserLaunchArgs(
        browser: Path,
        loginUrl: String,
        profile: Path,
        extraArgs: List<String>,
        debugPort: Int,
    ): List<String> = buildList {
        add(browser.toString())
        add("--remote-debugging-port=$debugPort")
        add("--user-data-dir=$profile")
        add("--disable-blink-features=AutomationControlled")
        add("--no-first-run")
        add("--no-default-browser-check")
        add("--window-size=1100,800")
        addAll(extraArgs)
        add(loginUrl)
    }

    /** Starts [browser] on [loginUrl] in the login [profile]; only IOException escapes. */
    private fun launchBrowser(
        browser: Path,
        loginUrl: String,
        profile: Path,
        extraArgs: List<String>,
        debugPort: Int,
    ): Process = ProcessBuilder(browserLaunchArgs(browser, loginUrl, profile, extraArgs, debugPort))
        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .redirectErrorStream(true)
        .start()

    /**
     * First line of `<profile>/DevToolsActivePort` as a usable port, or null while the
     * file is missing (cleared before launch / Chrome hasn't written it yet) or holds
     * garbage. Chrome writes it once the debug port is bound — first line the port,
     * second the browser websocket path (unused) — but does NOT delete it on exit, so
     * whatever is here may equally be a stale port from a previous run: verification is
     * [awaitVerifiedDevtoolsEndpoint]'s job, never this read alone.
     */
    internal fun devtoolsPortFromFile(profile: Path): Int? = runCatching {
        Files.newBufferedReader(profile.resolve("DevToolsActivePort")).useLines { lines -> lines.firstOrNull() }
    }.getOrNull()?.trim()?.toIntOrNull()?.takeIf { it > 0 }

    /** A DevTools endpoint that answered `GET /json/version` — the port is genuinely live and [userAgent] is the browser's own identity for the cookie capture. */
    internal data class DevtoolsEndpoint(val port: Int, val userAgent: String)

    /**
     * Discovery loop for a VERIFIED DevTools endpoint: every round re-reads
     * `<profile>/DevToolsActivePort` (Chrome rewrites it a few hundred ms after launch,
     * so a candidate read earlier may already be outdated) and verifies the candidate by
     * calling `GET /json/version` — a single HTTP call that returns both the port's
     * liveness and the browser's User-Agent. The first verified (port, User-Agent) pair
     * wins; a candidate that doesn't answer is ignored, not fatal — polling continues,
     * so Chrome's late rewrite of the file is still picked up. Null when nothing
     * verifies within [timeout]. Trusting the file verbatim here is exactly what broke
     * 0.4.2 on the persistent profile: the stale port from the previous run came back
     * as "browser did not open a debug port", and the `finally` block then killed the
     * browser the user was still logging in with. Internal for tests.
     */
    internal suspend fun awaitVerifiedDevtoolsEndpoint(
        client: OkHttpClient,
        profile: Path,
        timeout: Duration,
    ): DevtoolsEndpoint? {
        val deadline = System.nanoTime() + timeout.toNanos()
        while (System.nanoTime() < deadline) {
            coroutineContext.ensureActive()
            val port = devtoolsPortFromFile(profile)
            if (port != null) {
                fetchDevtoolsUserAgent(client, port)?.let { return DevtoolsEndpoint(port, it) }
            }
            delay(200)
        }
        return null
    }

    /**
     * Closes the capture browser. On Windows `destroy()` is TerminateProcess — no
     * WM_CLOSE, so Chromium skips the clean-shutdown cookie flush into the persistent
     * login profile — so a graceful `taskkill` (no `/F`) goes first: exit 0 = close
     * accepted, 128 = already gone; on acceptance we wait for the natural exit before
     * falling through to destroy()/destroyForcibly. POSIX `destroy()` is SIGTERM, which
     * Chromium already treats as clean. Shared by cleanup and the fallback relaunch.
     */
    private suspend fun stopProcess(process: Process) {
        if (IsWindows) {
            val requested = runCatching {
                val taskkill = ProcessBuilder("taskkill", "/pid", process.pid().toString()).start()
                taskkill.waitFor(2, TimeUnit.SECONDS) && taskkill.exitValue() in gracefulCloseExitCodes
            }.getOrDefault(false)
            if (requested) {
                val deadline = System.nanoTime() + gracefulCloseTimeoutNanos
                while (process.isAlive && System.nanoTime() < deadline) {
                    delay(100)
                }
                if (!process.isAlive) return
            }
        }
        runCatching { process.destroy() }
        val killDeadline = System.nanoTime() + 2_000_000_000L
        while (process.isAlive && System.nanoTime() < killDeadline) {
            delay(100)
        }
        if (process.isAlive) process.destroyForcibly()
    }

    /** One verified probe: `GET /json/version` on [port] → the browser's User-Agent, or null when nothing answers (dead/stale port, server not up yet). */
    private fun fetchDevtoolsUserAgent(client: OkHttpClient, port: Int): String? {
        val body = httpGet(client, "http://127.0.0.1:$port/json/version") ?: return null
        return runCatching {
            json.parseToJsonElement(body).jsonObject["User-Agent"]?.jsonPrimitive?.content
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    /**
     * Fixed-port fallback verification, same call the discovery loop uses: poll
     * `GET /json/version` until the relaunched browser answers with its User-Agent —
     * null only when verification genuinely fails for a launched browser within
     * [timeout] (nothing ever listened on the port), the one case that may still
     * surface as "browser did not open a debug port".
     */
    private suspend fun awaitVerifiedDevtoolsUserAgent(client: OkHttpClient, port: Int, timeout: Duration): String? {
        val deadline = System.nanoTime() + timeout.toNanos()
        while (System.nanoTime() < deadline) {
            coroutineContext.ensureActive()
            fetchDevtoolsUserAgent(client, port)?.let { return it }
            delay(200)
        }
        return null
    }

    /**
     * First real page target from `/json/list` — its DevTools websocket, window title
     * and URL — or null while Chrome is still starting. Internal for tests: the
     * clearance phase gates the cookie harvest on the target URL, so parsing is pinned.
     */
    internal fun pageTarget(client: OkHttpClient, port: Int): PageTarget? {
        val body = httpGet(client, "http://127.0.0.1:$port/json/list") ?: return null
        return runCatching {
            json.parseToJsonElement(body).jsonArray
                .mapNotNull { entry ->
                    val obj = entry.jsonObject
                    // The url is read once for both the devtools:// filter and PageTarget:
                    // the clearance phase steers + judges the page by it, so filter and
                    // payload can never disagree about which page was found.
                    val url = obj["url"]?.jsonPrimitive?.content ?: ""
                    if ((obj["type"]?.jsonPrimitive?.content ?: "") != "page" || url.startsWith("devtools://")) {
                        null
                    } else {
                        obj["webSocketDebuggerUrl"]?.jsonPrimitive?.content?.let { wsUrl ->
                            PageTarget(
                                webSocketDebuggerUrl = wsUrl,
                                url = url,
                                title = obj["title"]?.jsonPrimitive?.content ?: "",
                            )
                        }
                    }
                }
                .firstOrNull()
        }.getOrNull()
    }

    /**
     * A real page target from `/json/list`: its DevTools websocket, window title and
     * URL — the clearance phase navigates the page and judges success by that URL.
     */
    internal data class PageTarget(val webSocketDebuggerUrl: String, val url: String, val title: String)

    /**
     * The page-target DevTools websocket, kept open for the whole capture instead of a
     * fresh attach per poll. Cloudflare's bot management fingerprints CDP attachment:
     * opening a new websocket every 1.5 s poll — each also sending `Network.enable` on
     * the challenge page itself — is what put the "Verify you are human" widget into an
     * endless loop. So the socket carries only standalone commands with incrementing
     * ids — [fetch]'s two cookie getters (`Network.getAllCookies` for older builds +
     * `Storage.getCookies` for newer builds that retire the former, whichever answers
     * first wins) plus [navigate]'s single `Page.navigate` of the clearance phase;
     * none requires `Network.enable`, so none is ever sent — and a reconnect happens
     * only when the page navigated ([pageTarget]'s `webSocketDebuggerUrl` changed) or
     * the socket died.
     */
    private class CookieSocket(private val client: OkHttpClient) {
        @Volatile private var socket: WebSocket? = null
        private var attachedTo: String? = null
        private var nextRequestId = 1

        @Volatile private var pending: CompletableFuture<List<CdpCookie>>? = null

        /**
         * In-flight `Page.navigate` waiters by command id — [onMessage] dispatches replies
         * to them by id; everything else keeps flowing to [pending].
         */
        private val navigateWaiters = ConcurrentHashMap<Int, CompletableFuture<Boolean>>()

        /** Cookie jar from the page at [url], or null while no answer arrives within 5 s. */
        fun fetch(url: String): List<CdpCookie>? {
            val done = CompletableFuture<List<CdpCookie>>()
            val attached = socket
            if (attached == null || attachedTo != url) {
                // (Re)attach: a new page target after navigation, or the old socket died.
                attached?.cancel()
                attachedTo = url
                pending = done
                socket = client.newWebSocket(
                    Request.Builder().url(url).build(),
                    object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            sendGetters(webSocket)
                        }

                        override fun onMessage(webSocket: WebSocket, text: String) {
                            if (webSocket !== socket) return
                            // Dispatch by id: a Page.navigate reply belongs to its command
                            // waiter (true only without an error field); cookie replies,
                            // whose ids are never registered here, fall through as before.
                            val waiter = replyId(text)?.let(navigateWaiters::remove)
                            if (waiter != null) {
                                waiter.complete(!hasErrorField(text))
                            } else {
                                parseCookieResult(text)?.let { pending?.complete(it) }
                            }
                        }

                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            // Stale callbacks from a just-replaced socket must not kill the new one.
                            if (webSocket !== socket) return
                            pending?.completeExceptionally(t)
                            failNavigateWaiters()
                            socket = null
                        }

                        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                            if (webSocket === socket) {
                                socket = null
                                failNavigateWaiters()
                            }
                        }
                    },
                )
            } else {
                pending = done
                if (!sendGetters(attached)) {
                    // Send refused — the socket died silently; reconnect on the next poll.
                    attached.cancel()
                    socket = null
                    return null
                }
            }
            return try {
                done.get(5, TimeUnit.SECONDS)
            } catch (e: Exception) {
                null
            }
        }

        /**
         * Navigates the attached page to [url] — `Page.navigate` on the existing socket,
         * the one command beyond the cookie getters: still no `Network.enable` and no
         * reconnect, because Cloudflare fingerprints exactly that CDP churn. True only
         * when the browser acknowledged by id without an error field (5 s, the same
         * window as [fetch]); false means socket dead/refused — [capture] then degrades
         * to the plain harvest instead of hanging on a browser it cannot steer.
         */
        fun navigate(url: String): Boolean {
            val attached = socket ?: return false
            val id = nextRequestId++
            val done = CompletableFuture<Boolean>()
            navigateWaiters[id] = done
            // Send refused = the socket died silently: report it, next fetch reconnects.
            val sent = attached.send("""{"id":$id,"method":"Page.navigate","params":{"url":"$url"}}""")
            val acknowledged = try {
                if (sent) done.get(5, TimeUnit.SECONDS) else false
            } catch (e: Exception) {
                false
            }
            if (!acknowledged) {
                navigateWaiters.remove(id)
                if (!sent) {
                    attached.cancel()
                    socket = null
                }
            }
            return acknowledged
        }

        /** The command id of a CDP reply, or null when the message carries none (events). */
        private fun replyId(message: String): Int? = runCatching {
            json.parseToJsonElement(message).jsonObject["id"]?.jsonPrimitive?.content?.toIntOrNull()
        }.getOrNull()

        /** True when a CDP reply carries an `error` field (e.g. a refused navigate); unparseable counts as refused. */
        private fun hasErrorField(message: String): Boolean = runCatching {
            json.parseToJsonElement(message).jsonObject.containsKey("error")
        }.getOrDefault(true)

        /** Settles every in-flight navigate as refused — the socket that would answer is gone. */
        private fun failNavigateWaiters() {
            navigateWaiters.values.forEach { it.complete(false) }
            navigateWaiters.clear()
        }

        /** Both standalone getters, ids incrementing so replies never collide. */
        private fun sendGetters(webSocket: WebSocket): Boolean {
            val getAllCookiesId = nextRequestId++
            val storageId = nextRequestId++
            val first = webSocket.send("""{"id":$getAllCookiesId,"method":"Network.getAllCookies"}""")
            webSocket.send("""{"id":$storageId,"method":"Storage.getCookies"}""")
            return first
        }

        /** Detaches — capture cleanup. */
        fun close() {
            socket?.cancel()
            socket = null
            failNavigateWaiters()
        }
    }

    /** `{"id":…,"result":{"cookies":[…]}}` → cookies, or null for events/error replies. */
    internal fun parseCookieResult(message: String): List<CdpCookie>? {
        val cookies = runCatching {
            json.parseToJsonElement(message).jsonObject["result"]?.jsonObject?.get("cookies")?.jsonArray
        }.getOrNull() ?: return null
        return cookies.mapNotNull { entry ->
            runCatching {
                val obj = entry.jsonObject
                CdpCookie(
                    name = obj["name"]!!.jsonPrimitive.content,
                    value = obj["value"]!!.jsonPrimitive.content,
                    domain = obj["domain"]?.jsonPrimitive?.content ?: "",
                )
            }.getOrNull()
        }
    }

    private fun httpGet(client: OkHttpClient, url: String): String? = runCatching {
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (response.isSuccessful) response.body?.string() else null
        }
    }.getOrNull()

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    /** Temp profiles are deleted best-effort — Chrome flushes files asynchronously at exit. */
    private suspend fun deleteQuietly(dir: Path) {
        var attempts = 0
        while (Files.exists(dir) && attempts < 4) {
            runCatching { dir.toFile().deleteRecursively() }
            if (!Files.exists(dir)) return
            runCatching { delay(400) }
            attempts++
        }
    }
}

/**
 * Default persistent login profile: `~/.surgemusic/login-profile` — under the user
 * home, next to the session store. Kept between attempts (unlike the old per-attempt
 * temp dir) so Cloudflare challenge state survives retries; internal for tests.
 */
internal fun defaultLoginProfile(): Path =
    Path.of(System.getProperty("user.home"), ".surgemusic", "login-profile")

/**
 * The challenge-protected search endpoint for [loginUrl]'s tracker — navigating the
 * login browser here makes it solve Cloudflare's managed challenge on the endpoint
 * the app itself calls, refreshing cf_clearance before the harvest.
 *
 * Only the last path segment is replaced (login.php → tracker.php + `?nm=surgemusic`,
 * a benign one-word search): same host, same subdirectory, the endpoint validation
 * actually calls — verified 2026-11-28 to be challenge-guarded while index.php is
 * not. Query and fragment of the login URL are dropped: they are login-form state
 * the probe must not inherit.
 */
internal fun clearanceProbeUrl(loginUrl: String): String =
    "${loginUrl.substringBefore('#').substringBefore('?').substringBeforeLast('/')}/tracker.php?nm=surgemusic"

/**
 * True when a page title looks like a Cloudflare interstitial: "Just a moment…",
 * "Attention Required!", Russian «Проверка браузера…», Cloudflare's ru-locale managed
 * challenge «Один момент…» — seen on ru-locale browsers, where the missing prefix
 * left both the challenge-loop hint and the clearance wait invisible. Prefix-only on
 * purpose — conservative, so an ordinary page title never reads as a challenge.
 */
internal fun isChallengeTitle(title: String): Boolean {
    val trimmed = title.trim()
    return trimmed.startsWith("Just a moment") ||
        trimmed.startsWith("Attention Required") ||
        trimmed.startsWith("Проверка браузера") ||
        trimmed.startsWith("Один момент")
}

/** Raw CDP cookie fields — only what the header assembly needs. */
internal data class CdpCookie(val name: String, val value: String, val domain: String)

/** Cookie domains arrive as `rutracker.org` or `.rutracker.org`; both must match the host and its subdomains. */
internal fun domainMatches(cookieDomain: String, host: String): Boolean {
    val domain = cookieDomain.removePrefix(".").lowercase()
    val target = host.lowercase()
    if (domain.isEmpty()) return false
    return target == domain || target.endsWith(".$domain")
}

/** Builds the raw Cookie header exactly like a browser would send it for [host]. */
internal fun assembleCookieHeader(cookies: List<CdpCookie>, host: String): String =
    cookies.filter { domainMatches(it.domain, host) }.joinToString("; ") { "${it.name}=${it.value}" }
