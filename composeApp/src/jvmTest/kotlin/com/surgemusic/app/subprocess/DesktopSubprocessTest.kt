package com.surgemusic.app.subprocess

import com.surgemusic.app.IsWindows
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before

/**
 * [runSubprocess] against real POSIX children (`sleep`, `echo`, `false`), skipped on
 * Windows where those commands don't exist (assumeFalse guard in [assumePosixCommands] —
 * jvmTest runs wherever the build runs). The hung-child test is the regression case for
 * the audit finding: the monitors used to read stdout to EOF *before* `waitFor(timeout)`,
 * so a child hanging with stdout open blocked the call (and the poll loop) for the
 * child's full lifetime instead of the configured timeout.
 */
class DesktopSubprocessTest {

    @Before
    fun assumePosixCommands() {
        assumeFalse("sleep/echo/false are POSIX commands — skipping on Windows", IsWindows)
    }

    @Test
    fun hungChildIsDestroyedAtDeadline() {
        val startNanos = System.nanoTime()
        assertNull(runSubprocess(command = listOf("sleep", "5"), timeoutMs = 300))
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
        // The old code blocked the full 5s (stdout never closed, timeout unreachable).
        assertTrue(elapsedMs < 4_000, "hung child outlived its timeout: ${elapsedMs}ms")
    }

    @Test
    fun stdoutOfCleanExitIsReturned() {
        assertEquals("hi\n", runSubprocess(listOf("echo", "hi"), timeoutMs = 5_000))
    }

    @Test
    fun nonZeroExitIsNull() {
        assertNull(runSubprocess(listOf("false"), timeoutMs = 5_000))
    }
}
