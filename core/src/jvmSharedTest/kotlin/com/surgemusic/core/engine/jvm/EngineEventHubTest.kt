package com.surgemusic.core.engine.jvm

import com.surgemusic.core.engine.EngineEvent
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The terminal-event contract: Completed/Failed survive a full event buffer (suspending
 * emission), stay exactly-once per round, and [EngineEventHub.clear] re-arms them.
 * Progress stays best-effort tryEmit — dropping when full is expected (test 1 asserts it).
 */
class EngineEventHubTest {

    /**
     * Starts a collector mirroring [EngineEventHub.events] into an unlimited channel, and
     * yields so the collector registers its subscription before any emission (replay = 0:
     * a pre-subscription emission would be lost). The collector lives on
     * [TestScope.backgroundScope] — runTest cancels it at body end instead of waiting for
     * it (a flow collector never completes on its own). [perEventDelayMs] makes the
     * collector slow — the SharedFlow buffer fills while it is parked between events.
     */
    private suspend fun TestScope.collectInto(hub: EngineEventHub, perEventDelayMs: Long = 0): Channel<EngineEvent> {
        val received = Channel<EngineEvent>(capacity = Channel.UNLIMITED)
        backgroundScope.launch {
            hub.events.collect {
                received.send(it)
                if (perEventDelayMs > 0) delay(perEventDelayMs)
            }
        }
        yield()
        return received
    }

    @Test
    fun terminalEventSurvivesFullBuffer() = runTest {
        val hub = EngineEventHub(extraBufferCapacity = 4)
        val received = collectInto(hub, perEventDelayMs = 5)
        var dropped = 0
        repeat(20) { i ->
            if (!hub.tryEmit(EngineEvent.Progress("p", i * 100L, 2_000L, 0L, 0))) dropped++
        }
        assertTrue(dropped > 0, "buffer never filled: all 20 progress emissions succeeded")
        assertTrue(hub.emitFailed("t-1", "boom"))
        // The Failed must be delivered despite the full buffer — emit suspends until it fits.
        withTimeout(5_000) {
            while (true) {
                val e = received.receive()
                if (e is EngineEvent.Failed) {
                    assertEquals(EngineEvent.Failed("t-1", "boom"), e)
                    break
                }
            }
        }
    }

    @Test
    fun terminalEventsAreExactlyOnce() = runTest {
        val hub = EngineEventHub(extraBufferCapacity = 4)
        val received = collectInto(hub)
        assertFalse(hub.hasCompleted("x"))
        assertTrue(hub.emitCompleted("x"))
        assertTrue(hub.hasCompleted("x"))
        assertFalse(hub.emitCompleted("x"), "second Completed for the same id must be guarded off")
        assertEquals(EngineEvent.Completed("x"), received.receive())
        assertNull(withTimeoutOrNull(200) { received.receive() }, "exactly one Completed must be delivered")
    }

    @Test
    fun clearReArmsTerminalEmission() = runTest {
        val hub = EngineEventHub(extraBufferCapacity = 4)
        val received = collectInto(hub)
        assertTrue(hub.emitCompleted("x"))
        assertTrue(hub.hasCompleted("x"))
        hub.clear("x")
        assertFalse(hub.hasCompleted("x"))
        assertTrue(hub.emitCompleted("x"), "cleared id must emit Completed again")
        assertEquals(EngineEvent.Completed("x"), received.receive())
        assertEquals(EngineEvent.Completed("x"), received.receive())
    }

    /**
     * Selection changes ([JLibTorrentEngine.setWantedFiles] and the add-window adoption
     * of a latched selection) clear only the Completed guard: a fresh Completed becomes
     * possible, but a fired Failed stays consumed — no second Failed for the id.
     */
    @Test
    fun clearCompletedReArmsCompletedButNotFailed() = runTest {
        val hub = EngineEventHub(extraBufferCapacity = 4)
        val received = collectInto(hub)
        assertTrue(hub.emitCompleted("x"))
        hub.clearCompleted("x")
        assertTrue(hub.emitCompleted("x"), "Completed must re-arm across a selection change")
        assertEquals(EngineEvent.Completed("x"), received.receive())
        assertEquals(EngineEvent.Completed("x"), received.receive())
        assertTrue(hub.emitFailed("x", "boom"))
        assertEquals(EngineEvent.Failed("x", "boom"), received.receive())
        hub.clearCompleted("x")
        assertFalse(hub.emitFailed("x", "boom"), "Failed must stay once-only across a selection change")
        assertNull(withTimeoutOrNull(200) { received.receive() }, "no second Failed may be delivered")
    }
}
