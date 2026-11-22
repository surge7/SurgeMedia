package com.surgemusic.core.tracker.jvm

import com.surgemusic.core.model.SearchQuery
import com.surgemusic.core.tracker.TrackerError
import com.surgemusic.core.tracker.TrackerErrorKind
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Bounded-retry policy for the idempotent GETs (search + torrentFile): retry iff the
 * failure is a java.io.IOException — TrackerError kinds are real answers, never retried.
 * Clients point at 127.0.0.1 literally instead of MockWebServer's localhost URL: localhost
 * can resolve to several addresses, which would hand OkHttp extra routes to silently
 * retry connect failures on and break the exact request-count assertions below.
 */
class RutrackerClientRetryTest {
    private val server = MockWebServer()
    private lateinit var client: RutrackerClient

    @AfterTest fun tearDown() { if (this::client.isInitialized) client.close(); server.shutdown() }

    private fun newClient(retryDelaysMs: List<Long> = listOf(1L, 1L)): RutrackerClient {
        server.start()
        return RutrackerClient(baseUrl = "http://127.0.0.1:${server.port}", retryDelaysMs = retryDelaysMs)
            .also { client = it }
    }

    private fun disconnected() = MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START)

    private fun searchFixture() = javaClass.getResource("/fixtures/search_two_rows.html")!!.readText()

    @Test fun searchRetriesIOExceptionThenSucceeds() = runTest {
        val c = newClient()
        c.importSession("bb_session=ok")
        server.enqueue(disconnected())
        server.enqueue(MockResponse().setBody(searchFixture()))

        val result = c.search(SearchQuery(text = "pink floyd", start = 0))
        assertTrue(result.isSuccess, "${result.exceptionOrNull()}")
        assertTrue(result.getOrNull()!!.rows.isNotEmpty())
        assertEquals(2, server.requestCount)
    }

    @Test fun trackerErrorIsNeverRetried() = runTest {
        val c = newClient()
        c.importSession("bb_session=ok")
        server.enqueue(MockResponse().setBody("Just a moment..."))
        // a wrong retry would consume this and fail fast instead of hanging the test
        server.enqueue(disconnected())

        val result = c.search(SearchQuery(text = "pink floyd", start = 0))
        assertTrue(result.isFailure)
        assertEquals(TrackerErrorKind.AUTH, (result.exceptionOrNull() as TrackerError).kind)
        assertEquals(1, server.requestCount)
    }

    @Test fun searchGivesUpAfterAllAttemptsFail() = runTest {
        val c = newClient(retryDelaysMs = listOf(1L, 1L))
        c.importSession("bb_session=ok")
        repeat(3) { server.enqueue(disconnected()) }

        val result = c.search(SearchQuery(text = "pink floyd", start = 0))
        val e = assertNotNull(result.exceptionOrNull())
        assertTrue(e is java.io.IOException, "expected the raw IOException, got $e")
        assertEquals(3, server.requestCount)
    }

    @Test fun torrentFileRetriesIOExceptionThenSucceeds() = runTest {
        val c = newClient()
        c.importSession("bb_session=ok")
        val torrentBytes = "d8:announce29:https://bt.t-ru.org/announce10:info.dict4:infod6:lengthi1024eee"
            .toByteArray(Charsets.ISO_8859_1)
        server.enqueue(disconnected())
        server.enqueue(MockResponse().setBody(Buffer().write(torrentBytes)))

        val result = c.torrentFile(567890L)
        assertTrue(result.isSuccess, "${result.exceptionOrNull()}")
        assertContentEquals(torrentBytes, result.getOrNull())
        assertEquals(2, server.requestCount)
    }
}
