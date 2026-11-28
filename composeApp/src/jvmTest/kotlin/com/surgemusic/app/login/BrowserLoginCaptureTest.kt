package com.surgemusic.app.login

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assume.assumeTrue
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [BrowserLoginCapture] coverage:
 *
 * - Pure pieces (domain matching, header assembly, CDP reply parsing, challenge-title
 *   matching, default-profile resolution) run everywhere.
 * - `launchArgsSuppressAutomationControlled` pins [BrowserLoginCapture.browserLaunchArgs] —
 *   the anti-automation flag exactly once, with the DevTools port / profile dir / URL /
 *   extraArgs still present. That one builder feeds both real launch call sites, so this
 *   also pins what the real-browser path starts Chrome with.
 * - `capturesCookiesFromRealChromium` runs the real path — launch → /json/version UA →
 *   page websocket → Network.getAllCookies → header assembly — against a local HTTP
 *   server that sets the tracker cookies. Gated on a Chromium browser being installed
 *   (`CHROME_BIN` overrides the search); runs headless (`--headless=new`) so it works
 *   on windowless CI runners too.
 * - `capturesCookiesDespiteStaleDevToolsPortFile` runs the same real path against a
 *   profile pre-seeded with a stale `DevToolsActivePort` — Chrome never deletes that
 *   file on exit, so with the persistent login profile the previous run's dead port
 *   survived and broke capture (the 0.4.2 "browser did not open a debug port" bug);
 *   the same gating and timeout bounds apply.
 * - `discoveryIgnoresStalePortAndHonoursVerifiedFile` + `devtoolsPortFileParsing`
 *   unit-test the verified-port discovery loop without a browser, against a fake
 *   DevTools server: a stale candidate is ignored (not fatal), Chrome's late rewrite
 *   of the port file is picked up and verified.
 * - `clearanceProbeUrlTargetsTrackerSearch` pins the probe endpoint the clearance
 *   phase navigates to: `<base>/forum/tracker.php?nm=surgemusic` — the
 *   challenge-protected search endpoint the app itself calls. Query strings and
 *   variant last segments of the login URL must not leak into it; scheme, host and
 *   subdirectory ride along (mirrors/tests stay on 127.0.0.1 that way).
 * - `pageTargetKeepsTargetUrlForProbeChecks` pins `/json/list` parsing: the target's
 *   URL rides into `PageTarget` (devtools:// entries filtered, url-less targets fall
 *   back to "") because the clearance phase gates the cookie harvest on it — a stale
 *   or missing URL must never read as "challenge cleared".
 */
class BrowserLoginCaptureTest {

    @Test
    fun cookieDomainMatching() {
        assertTrue(domainMatches("rutracker.org", "rutracker.org"))
        assertTrue(domainMatches(".rutracker.org", "rutracker.org"))
        assertTrue(domainMatches(".rutracker.org", "www.rutracker.org"))
        assertTrue(domainMatches("RUTRACKER.org", "rutracker.org"), "case-insensitive")
        assertTrue(domainMatches("127.0.0.1", "127.0.0.1"), "host-only cookie (no Domain attr)")
        assertNullDomain("")
        assertFalseMatch("rutracker.org", "notrutracker.org")
        assertFalseMatch("tracker.org", "rutracker.org.evil.com")
    }

    private fun assertNullDomain(domain: String) = assertTrue(!domainMatches(domain, "rutracker.org"))
    private fun assertFalseMatch(domain: String, host: String) = assertTrue(!domainMatches(domain, host))

    @Test
    fun headerAssemblyKeepsOnlyTrackerCookiesInOrder() {
        val cookies = listOf(
            CdpCookie("bb_guid", "g", ".rutracker.org"),
            CdpCookie("other", "x", "google.com"),
            CdpCookie("bb_session", "s", "rutracker.org"),
            CdpCookie("cf_clearance", "c", ".rutracker.org"),
            CdpCookie("session", "foreign", "sub.rutracker.org.evil.com"),
        )
        assertEquals(
            "bb_guid=g; bb_session=s; cf_clearance=c",
            assembleCookieHeader(cookies, "rutracker.org"),
        )
        assertEquals("", assembleCookieHeader(cookies, "example.org"))
    }

    @Test
    fun parsesCdpCookieReplies() {
        val reply = """
            {"id":2,"result":{"cookies":[
              {"name":"bb_session","value":"abc","domain":".rutracker.org","path":"/","expires":9999},
              {"name":"cf_clearance","value":"xyz","domain":".rutracker.org","path":"/"}
            ]}}
        """.trimIndent()
        assertEquals(
            listOf(CdpCookie("bb_session", "abc", ".rutracker.org"), CdpCookie("cf_clearance", "xyz", ".rutracker.org")),
            BrowserLoginCapture.parseCookieResult(reply),
        )
        // Events and error replies carry no result.cookies → null (caller keeps polling).
        assertNull(BrowserLoginCapture.parseCookieResult("""{"method":"Network.requestWillBeSent","params":{}}"""))
        assertNull(BrowserLoginCapture.parseCookieResult("""{"id":2,"error":{"code":-32601,"message":"not found"}}"""))
    }

    @Test
    fun challengeTitleMatching() {
        assertTrue(isChallengeTitle("Just a moment..."))
        assertTrue(isChallengeTitle("Just a moment"))
        assertTrue(isChallengeTitle("Attention Required! | Cloudflare"))
        assertTrue(isChallengeTitle("Attention Required"))
        assertTrue(isChallengeTitle("Проверка браузера"))
        assertTrue(isChallengeTitle("Проверка браузера перед доступом к сайту"))
        // Cloudflare's ru-locale managed-challenge title — measured on the user's
        // ru-locale Windows browser; without this prefix the challenge-loop hint and
        // the clearance phase never fire for ru users.
        assertTrue(isChallengeTitle("Один момент…"))
        assertTrue(isChallengeTitle("Один момент, ждём…"), "prefix-only, continuation ignored")
        assertTrue(isChallengeTitle("  Один момент…  "), "surrounding space ignored")
        assertTrue(isChallengeTitle("  Just a moment...  "), "surrounding space ignored")
        assertFalse(isChallengeTitle("rutracker.org :: Вход"), "ordinary titles never match")
        assertFalse(isChallengeTitle("Трекер"), "ordinary titles never match")
        assertFalse(isChallengeTitle("RuTracker.org"), "ordinary titles never match")
        assertFalse(isChallengeTitle("Just checking your browser"))
        assertFalse(isChallengeTitle("Browser check"))
        assertFalse(isChallengeTitle(""))
    }

    @Test
    fun clearanceProbeUrlTargetsTrackerSearch() {
        assertEquals(
            "https://rutracker.org/forum/tracker.php?nm=surgemusic",
            clearanceProbeUrl("https://rutracker.org/forum/login.php"),
        )
        // The probe is built from the path alone: a login-form redirect query must not
        // leak into it, and any other last segment (or a bare directory) is replaced by
        // the search endpoint the same way — browsers hand us such loginUrl variants.
        assertEquals(
            "https://rutracker.org/forum/tracker.php?nm=surgemusic",
            clearanceProbeUrl("https://rutracker.org/forum/login.php?redirect=%2Findex.php"),
        )
        assertEquals(
            "https://rutracker.org/forum/tracker.php?nm=surgemusic",
            clearanceProbeUrl("https://rutracker.org/forum/index.php"),
        )
        assertEquals(
            "https://rutracker.org/forum/tracker.php?nm=surgemusic",
            clearanceProbeUrl("https://rutracker.org/forum/"),
        )
        // Different host/base: scheme, host and subdirectory ride along unchanged, so
        // tests (127.0.0.1) and mirror setups probe their own base, never rutracker.
        assertEquals(
            "http://127.0.0.1:8080/forum/tracker.php?nm=surgemusic",
            clearanceProbeUrl("http://127.0.0.1:8080/forum/login.php"),
        )
        assertEquals(
            "https://example.org/forum/tracker.php?nm=surgemusic",
            clearanceProbeUrl("https://example.org/forum/login.php"),
        )
    }

    @Test
    fun pageTargetKeepsTargetUrlForProbeChecks() {
        val client = OkHttpClient()
        try {
            // Full entry: url, title and ws URL all surface — the clearance phase reads
            // exactly these to decide "challenge cleared, harvest now".
            val server = devtoolsListServer(
                """
                [{"description":"","devtoolsFrontendUrl":"/devtools/inspector.html","id":"PAGE1",
                  "title":"rutracker.org :: Трекер","type":"page",
                  "url":"http://127.0.0.1:9/forum/tracker.php?nm=surgemusic",
                  "webSocketDebuggerUrl":"ws://127.0.0.1:9/devtools/page/PAGE1"}]
                """.trimIndent(),
            )
            try {
                val target = BrowserLoginCapture.pageTarget(client, server.localPort)
                assertNotNull(target, "the single page target is chosen")
                assertEquals("http://127.0.0.1:9/forum/tracker.php?nm=surgemusic", target?.url)
                assertEquals("rutracker.org :: Трекер", target?.title)
                assertEquals("ws://127.0.0.1:9/devtools/page/PAGE1", target?.webSocketDebuggerUrl)
            } finally {
                server.close()
            }
            // devtools:// entries are filtered (they are pages but not the login tab);
            // an entry without a url field falls back to "" — never to the filter's
            // own read, so filter and payload can't disagree.
            val fallbackServer = devtoolsListServer(
                """
                [{"description":"","id":"DT1","title":"DevTools","type":"page",
                  "url":"devtools://devtools/bundled/inspector.html",
                  "webSocketDebuggerUrl":"ws://127.0.0.1:9/devtools/page/DT1"},
                 {"description":"","id":"PAGE2","title":"?","type":"page",
                  "webSocketDebuggerUrl":"ws://127.0.0.1:9/devtools/page/PAGE2"}]
                """.trimIndent(),
            )
            try {
                val target = BrowserLoginCapture.pageTarget(client, fallbackServer.localPort)
                assertNotNull(target, "the url-less page target is chosen after the devtools:// filter")
                assertEquals("", target?.url)
                assertEquals("?", target?.title)
            } finally {
                fallbackServer.close()
            }
        } finally {
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test
    fun defaultLoginProfileIsUnderSurgemusicHome() {
        assertEquals(
            Path.of(System.getProperty("user.home"), ".surgemusic", "login-profile"),
            defaultLoginProfile(),
        )
    }

    @Test
    fun launchArgsSuppressAutomationControlled() {
        val browser = Path.of("/opt/chrome/chrome")
        val profile = Path.of("/tmp/surgemusic-login-test")
        val extra = listOf("--headless=new", "--disable-gpu")
        val args = BrowserLoginCapture.browserLaunchArgs(
            browser = browser,
            loginUrl = "https://rutracker.org/forum/login.php",
            profile = profile,
            extraArgs = extra,
            debugPort = 0,
        )
        // The whole point of 0.4.2: the DevTools port alone sets navigator.webdriver=true
        // and Cloudflare re-challenges forever — the suppression flag must ride along,
        // unconditionally, exactly once.
        assertEquals(1, args.count { it == "--disable-blink-features=AutomationControlled" }, "flag once: $args")
        assertTrue(args.any { it.startsWith("--remote-debugging-port=") }, "CDP port kept: $args")
        assertTrue("--remote-debugging-port=0" in args, "auto-assigned port kept: $args")
        assertTrue("--user-data-dir=$profile" in args, "login profile kept: $args")
        assertTrue("https://rutracker.org/forum/login.php" in args, "login URL kept: $args")
        assertTrue("--headless=new" in args && "--disable-gpu" in args, "extraArgs kept: $args")
        // ProcessBuilder is positional: browser binary first, URL last.
        assertEquals(browser.toString(), args.first())
        assertEquals("https://rutracker.org/forum/login.php", args.last())
    }

    @Test
    fun capturesCookiesFromRealChromium() {
        val browser = BrowserLoginCapture.findChromiumBrowser()
        assumeTrue(
            "no Chromium browser found (set CHROME_BIN to force) — skipping real capture test",
            browser != null || System.getenv("CHROME_BIN") != null,
        )
        val resolved = browser ?: Path.of(System.getenv("CHROME_BIN"))
        // Tests use a throwaway dir + deleteProfile=true (the real flow keeps its
        // persistent profile); also implicitly proves the no-enable getters work on
        // modern Chrome. The browser starts with the args pinned by
        // launchArgsSuppressAutomationControlled — including
        // --disable-blink-features=AutomationControlled — so a green run here also
        // proves that flag doesn't break the DevTools port / CDP flow.
        val profile = Files.createTempDirectory("surgemusic-login-test")
        val server = cookieServer("bb_session=cdp-test-session; Path=/", "cf_clearance=cdp-test-clearance; Path=/")
        try {
            val port = server.localPort
            val statuses = mutableListOf<String>()
            val result = runBlocking {
                withTimeout(TimeUnit.SECONDS.toMillis(120)) {
                    BrowserLoginCapture.capture(
                        browser = resolved,
                        loginUrl = "http://127.0.0.1:$port/forum/login.php",
                        extraArgs = listOf("--headless=new", "--disable-gpu", "--no-sandbox"),
                        timeout = java.time.Duration.ofSeconds(90),
                        profileDir = profile,
                        deleteProfile = true,
                        onStatus = { statuses.add(it) },
                    )
                }
            }
            val session = (result as? BrowserLoginCapture.Result.Success)?.session
            assertNotNull(session, "capture should succeed, got $result (statuses=$statuses)")
            assertTrue("bb_session=cdp-test-session" in session.cookieHeader, "cookie header: ${session.cookieHeader}")
            assertTrue("cf_clearance=cdp-test-clearance" in session.cookieHeader, "cookie header: ${session.cookieHeader}")
            assertTrue("Chrome" in session.userAgent, "user agent: ${session.userAgent}")
        } finally {
            server.close()
        }
    }

    @Test
    fun capturesCookiesDespiteStaleDevToolsPortFile() {
        val browser = BrowserLoginCapture.findChromiumBrowser()
        assumeTrue(
            "no Chromium browser found (set CHROME_BIN to force) — skipping real capture test",
            browser != null || System.getenv("CHROME_BIN") != null,
        )
        val resolved = browser ?: Path.of(System.getenv("CHROME_BIN"))
        // 0.4.2 regression: Chrome writes DevToolsActivePort but never deletes it on
        // exit, so the persistent login profile keeps the previous run's port alive on
        // disk. Pre-write a bogus one (port 9 is closed) to simulate that previous run —
        // capture must clear/ignore it and still find the real browser, not sit 25 s on
        // the dead port, error with "browser did not open a debug port" and close the
        // window mid-login. Bounded timeout so a regression fails fast instead of
        // hanging the suite.
        val profile = Files.createTempDirectory("surgemusic-login-test")
        Files.writeString(profile.resolve("DevToolsActivePort"), "9\n/devtools/browser/stale")
        val server = cookieServer("bb_session=cdp-test-session; Path=/", "cf_clearance=cdp-test-clearance; Path=/")
        try {
            val port = server.localPort
            val statuses = mutableListOf<String>()
            val result = runBlocking {
                withTimeout(TimeUnit.SECONDS.toMillis(90)) {
                    BrowserLoginCapture.capture(
                        browser = resolved,
                        loginUrl = "http://127.0.0.1:$port/forum/login.php",
                        extraArgs = listOf("--headless=new", "--disable-gpu", "--no-sandbox"),
                        timeout = java.time.Duration.ofSeconds(60),
                        profileDir = profile,
                        deleteProfile = true,
                        onStatus = { statuses.add(it) },
                    )
                }
            }
            val session = (result as? BrowserLoginCapture.Result.Success)?.session
            assertNotNull(session, "stale port file must not break capture, got $result (statuses=$statuses)")
            assertTrue("bb_session=cdp-test-session" in session.cookieHeader, "cookie header: ${session.cookieHeader}")
            assertTrue("cf_clearance=cdp-test-clearance" in session.cookieHeader, "cookie header: ${session.cookieHeader}")
            assertTrue("Chrome" in session.userAgent, "user agent: ${session.userAgent}")
        } finally {
            server.close()
        }
    }

    @Test
    fun discoveryIgnoresStalePortAndHonoursVerifiedFile() = runBlocking {
        val client = OkHttpClient()
        // A dead candidate: bound once to reserve a free port, then closed — nothing answers.
        val stalePort = ServerSocket(0).use { it.localPort }
        val profile = Files.createTempDirectory("surgemusic-discovery-test")
        try {
            // Stale file only (the pre-fix state of ~/.surgemusic/login-profile): the
            // dead "previous run" port must not verify, and the loop must keep polling
            // — it expires with null inside its window, never failing on the candidate.
            Files.writeString(profile.resolve("DevToolsActivePort"), "$stalePort\n/devtools/browser/stale")
            val staleOnly = withTimeout(TimeUnit.SECONDS.toMillis(10)) {
                BrowserLoginCapture.awaitVerifiedDevtoolsEndpoint(client, profile, java.time.Duration.ofMillis(600))
            }
            assertNull(staleOnly, "dead stale port must not verify: $staleOnly")

            // Chrome's late rewrite mid-discovery — the exact shape of the 0.4.2 bug:
            // the stale file is there at launch, the real port lands a few hundred ms
            // later. The loop must pick up the rewritten file and return the verified
            // (port, User-Agent) pair.
            val server = devtoolsVersionServer("DiscoveryTest/1.0 (stale-port regression)")
            try {
                thread {
                    Thread.sleep(300)
                    Files.writeString(profile.resolve("DevToolsActivePort"), "${server.localPort}\n/devtools/browser/real")
                }
                val verified = withTimeout(TimeUnit.SECONDS.toMillis(10)) {
                    BrowserLoginCapture.awaitVerifiedDevtoolsEndpoint(client, profile, java.time.Duration.ofSeconds(5))
                }
                assertEquals(server.localPort, verified?.port, "rewritten live port must win: $verified")
                assertEquals("DiscoveryTest/1.0 (stale-port regression)", verified?.userAgent)
            } finally {
                server.close()
            }
        } finally {
            profile.toFile().deleteRecursively()
            client.dispatcher.executorService.shutdown()
        }
        Unit
    }

    @Test
    fun devtoolsPortFileParsing() {
        val profile = Files.createTempDirectory("surgemusic-portfile-test")
        try {
            assertNull(BrowserLoginCapture.devtoolsPortFromFile(profile), "missing file → null")
            Files.writeString(profile.resolve("DevToolsActivePort"), "57529\n/devtools/browser/abc\n")
            assertEquals(57529, BrowserLoginCapture.devtoolsPortFromFile(profile), "first line honoured")
            Files.writeString(profile.resolve("DevToolsActivePort"), " 6080 \n")
            assertEquals(6080, BrowserLoginCapture.devtoolsPortFromFile(profile), "surrounding space trimmed")
            Files.writeString(profile.resolve("DevToolsActivePort"), "not-a-port\njunk")
            assertNull(BrowserLoginCapture.devtoolsPortFromFile(profile), "garbage → null")
            Files.writeString(profile.resolve("DevToolsActivePort"), "0\n/devtools/browser/x")
            assertNull(BrowserLoginCapture.devtoolsPortFromFile(profile), "port 0 is never usable")
        } finally {
            profile.toFile().deleteRecursively()
        }
    }

    /** Minimal fake DevTools server: answers any GET with [body] (a `/json/list` shape), then closes. */
    private fun devtoolsListServer(body: String): ServerSocket {
        val server = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
        thread(isDaemon = true, name = "devtools-list-server") {
            while (!server.isClosed) {
                val socket: Socket = try {
                    server.accept()
                } catch (_: Exception) {
                    break
                }
                socket.use { s ->
                    runCatching {
                        s.soTimeout = 2000
                        // Drain the request (a GET fits in one read).
                        runCatching { s.getInputStream().read(ByteArray(8192)) }
                        // Content-Length must be the UTF-8 BYTE count, not String.length:
                        // realistic /json/list bodies carry Cyrillic titles, whose byte
                        // size exceeds the char count — a char-based length truncates the
                        // JSON mid-element and the parse comes back null.
                        val bytes = body.toByteArray(Charsets.UTF_8)
                        val response = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n$body"
                        s.getOutputStream().apply { write(response.toByteArray()); flush() }
                    }
                }
            }
        }
        return server
    }

    /** Minimal fake DevTools server: answers any GET with a `/json/version`-shaped body, then closes. */
    private fun devtoolsVersionServer(userAgent: String): ServerSocket {
        val server = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
        thread(isDaemon = true, name = "devtools-version-server") {
            while (!server.isClosed) {
                val socket: Socket = try {
                    server.accept()
                } catch (_: Exception) {
                    break
                }
                socket.use { s ->
                    runCatching {
                        s.soTimeout = 2000
                        // Drain the request (a GET fits in one read).
                        runCatching { s.getInputStream().read(ByteArray(8192)) }
                        val body = """{"Browser":"FakeChrome/1.0","Protocol-Version":"1.3","User-Agent":"$userAgent"}"""
                        val response = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                            "Content-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                        s.getOutputStream().apply { write(response.toByteArray()); flush() }
                    }
                }
            }
        }
        return server
    }

    /** Minimal HTTP server: every response sets the given cookies, then closes. */
    private fun cookieServer(vararg setCookies: String): ServerSocket {
        val server = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
        thread(isDaemon = true, name = "cookie-server") {
            while (!server.isClosed) {
                val socket: Socket = try {
                    server.accept()
                } catch (_: Exception) {
                    break
                }
                socket.use { s ->
                    runCatching {
                        s.soTimeout = 2000
                        // Drain the request (a GET fits in one read; favicon probes too).
                        runCatching { s.getInputStream().read(ByteArray(8192)) }
                        val body = "ok"
                        val cookieHeaders = setCookies.joinToString("") { "Set-Cookie: $it\r\n" }
                        val response = "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n" +
                            cookieHeaders +
                            "Content-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                        s.getOutputStream().apply { write(response.toByteArray()); flush() }
                    }
                }
            }
        }
        return server
    }
}
