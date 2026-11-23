// File-level opt-in: the runComposeUiTest harness API is experimental in Compose's test DSL.
@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package com.surgemusic.app.ui.components

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.v2.runComposeUiTest
import com.surgemusic.core.model.MediaInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * [rememberMediaInfo]'s classification path (task FB / plan B2): a cache miss is computed
 * off the caller's (composition) thread — on Dispatchers.Default, never during composition
 * — the parsed value is correct, and a second request for the same title + forum name is
 * served from the process-wide cache without recomputing. Rendered via the Compose UI test
 * harness (`compose.uiTest`) on the desktop JVM target.
 */
class RememberMediaInfoTest {

    @Test
    fun cacheMissComputesOffTheCallerThreadAndASecondRequestHitsTheCache() = runComposeUiTest {
        // Unique to this test — the helper's cache is process-wide and shared across tests.
        val title =
            "(Progressive Rock) [LP] [24/192] FB Test Band - Miss ${System.nanoTime()}, FLAC (tracks+.cue)"
        val forum = "Rock"
        val expected = MediaInfo.fromTitle(title, forum)

        val recompose = mutableStateOf(false)
        var callerThread: Thread? = null
        var computeThread: Thread? = null
        var computeCount = 0
        var compositions = 0
        var captured: MediaInfo? = null

        setContent {
            compositions++
            callerThread = Thread.currentThread()
            recompose.value // read so flipping it below re-runs the request
            val info = rememberMediaInfo(title, forum) { t, f ->
                computeCount++
                computeThread = Thread.currentThread()
                MediaInfo.fromTitle(t, f)
            }
            captured = info
        }

        // The miss computes asynchronously: null until the Dispatchers.Default publish lands.
        waitUntil(timeoutMillis = 5_000) { captured != null }

        assertEquals(1, computeCount)
        assertNotEquals(callerThread, computeThread) // never parsed on the caller's thread
        assertEquals(expected, captured)

        // Second request, same key: a recomposition hits the process-wide cache — no
        // recomputation, the chips-ready value is already there on the first frame.
        recompose.value = true
        awaitIdle()

        assertTrue(compositions >= 2) // the second request really ran
        assertEquals(1, computeCount)
        assertEquals(expected, captured)
    }

    @Test
    fun publicHelperParsesTheTitleThroughMediaInfo() = runComposeUiTest {
        val title = "(Psychedelic Rock) FB Test Band - Public ${System.nanoTime()}, FLAC (image+.cue)"
        var captured: MediaInfo? = null
        setContent {
            captured = rememberMediaInfo(title, "Rock")
        }
        waitUntil(timeoutMillis = 5_000) { captured != null }
        assertEquals(MediaInfo.fromTitle(title, "Rock"), captured)
    }
}
