package com.surgemusic.app.subprocess

import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Shared bounded subprocess runner for the desktop poll loops (network gate, OS-language
 * watch): [command] runs with [timeoutMs] bounding the WHOLE call, and its stdout is
 * returned — `null` on any failure (spawn error, non-zero exit, timeout), which callers
 * already treat as "probe unknown, skip this poll".
 *
 * The reason this exists: a naive `process.inputStream.readText()` before
 * `waitFor(timeout)` reads to end-of-stream first, so a child that hangs with stdout open
 * blocks forever and the timeout never fires — one hung probe kills the poll loop for the
 * rest of the process. Here stdout is drained on a helper daemon thread and collected via
 * a time-bounded [Future.get]; on [TimeoutException] the child is destroyed forcibly and
 * null is returned at the deadline. The remaining budget (if any) bounds the exit wait,
 * so the deadline covers the whole call, not just the read.
 */
internal fun runSubprocess(command: List<String>, timeoutMs: Long): String? {
    val process = runCatching { ProcessBuilder(command).start() }.getOrNull() ?: return null
    val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    // Drain stdout on a helper thread: the bounded get below is what turns a hung child
    // (stdout open forever) into a null at the deadline instead of a blocked read.
    val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "SurgeSubprocessReader").apply { isDaemon = true }
    }
    val output: String = try {
        executor.submit<String> { process.inputStream.bufferedReader().readText() }
            .get(timeoutMs, TimeUnit.MILLISECONDS)
    } catch (e: TimeoutException) {
        process.destroyForcibly()
        return null
    } catch (_: Exception) {
        // ExecutionException (stream died under us) or an interrupt — give up this poll.
        process.destroyForcibly()
        return null
    } finally {
        executor.shutdown()
    }
    // EOF seen — the child usually already exited; spend whatever budget is left on it.
    val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime())
    return when {
        remainingMs < 0 || !process.waitFor(remainingMs, TimeUnit.MILLISECONDS) -> {
            process.destroyForcibly()
            null
        }
        process.exitValue() != 0 -> null
        else -> output
    }
}
