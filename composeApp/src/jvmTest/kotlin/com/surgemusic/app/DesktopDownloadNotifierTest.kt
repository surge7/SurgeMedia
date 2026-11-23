package com.surgemusic.app

import com.surgemusic.core.downloads.DownloadItem
import com.surgemusic.core.downloads.DownloadRequest
import com.surgemusic.core.downloads.DownloadState
import java.awt.Taskbar
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * [DesktopDownloadNotifier]'s decision logic against a recording [TaskbarSurface] fake —
 * the real AWT dock/taskbar is never touched from a test (it cannot be observed from
 * inside the JVM): the fake records exactly what the notifier would hand to
 * `java.awt.Taskbar` (progress percentages and attention requests), plus the probe
 * behaviour each scenario needs (unsupported features, a throwing probe).
 *
 * Not covered here, by construction: the real dock progress bar and the bounce — seeing
 * those requires running the packaged app with an active download.
 */
class DesktopDownloadNotifierTest {

    /** Recording fake; capability answers are mutable so each test flips just what it needs. */
    private class FakeSurface(
        var progressSupported: Boolean = true,
        var attentionSupported: Boolean = true,
        var probeThrows: Boolean = false,
    ) : TaskbarSurface {
        val progressValues = mutableListOf<Int>()
        var attentionCalls = 0

        override fun isSupported(feature: Taskbar.Feature): Boolean {
            if (probeThrows) throw IllegalStateException("probe boom")
            return when (feature) {
                Taskbar.Feature.PROGRESS_VALUE -> progressSupported
                Taskbar.Feature.USER_ATTENTION -> attentionSupported
                else -> false
            }
        }

        override fun setProgress(percent: Int) {
            progressValues += percent
        }

        override fun requestAttention() {
            attentionCalls += 1
        }
    }

    private lateinit var fake: FakeSurface

    @BeforeTest
    fun setUp() {
        fake = FakeSurface()
        DesktopDownloadNotifier.surfaceForTest = fake
        DesktopDownloadNotifier.macOsForTest = true
        DesktopDownloadNotifier.resetForTest()
    }

    @AfterTest
    fun tearDown() {
        DesktopDownloadNotifier.surfaceForTest = null
        DesktopDownloadNotifier.macOsForTest = null
        DesktopDownloadNotifier.resetForTest()
    }

    private fun item(state: DownloadState, done: Long, total: Long, id: String) = DownloadItem(
        request = DownloadRequest(id = id, topicId = 1, title = "T", forumName = "f", sizeBytes = total),
        state = state,
        bytesDone = done,
        bytesTotal = total,
    )

    @Test
    fun progressIsTheSumOverActiveItemsOnly() {
        // Active per DownloadStates.FGS: 50+0+50+80 done of 100+100+200+80 total
        // → 180/480 → 37.5% → 37 (whole percent). History items carry values that would
        // skew the result if they leaked in (900+40+10 done), so they must be excluded.
        DesktopDownloadNotifier.onQueueChanged(
            listOf(
                item(DownloadState.DOWNLOADING, done = 50, total = 100, id = "dl"),
                item(DownloadState.QUEUED, done = 0, total = 100, id = "qd"),
                item(DownloadState.PAUSED, done = 50, total = 200, id = "pa"),
                item(DownloadState.FINALIZING, done = 80, total = 80, id = "fi"),
                item(DownloadState.DONE, done = 900, total = 900, id = "dn"),
                item(DownloadState.FAILED, done = 40, total = 100, id = "fa"),
                item(DownloadState.CANCELLED, done = 10, total = 100, id = "ca"),
            ),
        )
        assertEquals(listOf(37), fake.progressValues)
    }

    @Test
    fun historyOnlyQueueClearsProgressOnce() {
        DesktopDownloadNotifier.onQueueChanged(listOf(item(DownloadState.DONE, done = 100, total = 100, id = "d")))
        DesktopDownloadNotifier.onQueueChanged(emptyList())
        DesktopDownloadNotifier.onQueueChanged(emptyList())
        // One disable call (-1, Taskbar's own clear value); the idle repeats are deduped.
        assertEquals(listOf(-1), fake.progressValues)
    }

    @Test
    fun activeToIdleClearsProgressExactlyOnce() {
        DesktopDownloadNotifier.onQueueChanged(listOf(item(DownloadState.DOWNLOADING, done = 10, total = 100, id = "a")))
        DesktopDownloadNotifier.onQueueChanged(listOf(item(DownloadState.DOWNLOADING, done = 40, total = 100, id = "a")))
        DesktopDownloadNotifier.onQueueChanged(emptyList())
        DesktopDownloadNotifier.onQueueChanged(emptyList())
        assertEquals(listOf(10, 40, -1), fake.progressValues)
    }

    @Test
    fun unchangedPercentageIsNotPushedAgainButAWholePercentChangeIs() {
        fun queue(done: Long) = listOf(item(DownloadState.DOWNLOADING, done = done, total = 1000, id = "a"))
        DesktopDownloadNotifier.onQueueChanged(queue(100)) // 10% — first push
        DesktopDownloadNotifier.onQueueChanged(queue(140)) // 14% — a real change, one push
        DesktopDownloadNotifier.onQueueChanged(queue(144)) // 14.4% → 14, same whole percent, no push
        DesktopDownloadNotifier.onQueueChanged(queue(145)) // 14.5% → still 14 (truncated), no push
        assertEquals(listOf(10, 14), fake.progressValues)
        DesktopDownloadNotifier.onQueueChanged(queue(150)) // 15% — one whole percent up, one push
        assertEquals(listOf(10, 14, 15), fake.progressValues)
    }

    @Test
    fun unsupportedProgressFeatureNeverCallsSetProgress() {
        fake.progressSupported = false
        DesktopDownloadNotifier.onQueueChanged(listOf(item(DownloadState.DOWNLOADING, done = 50, total = 100, id = "a")))
        assertEquals(emptyList(), fake.progressValues)
    }

    @Test
    fun completionRequestsDockAttentionOncePerCompletion() {
        DesktopDownloadNotifier.notifyDownloadDone("t", "b")
        DesktopDownloadNotifier.notifyDownloadDone("t", "b")
        assertEquals(2, fake.attentionCalls)
    }

    @Test
    fun completionWithoutAttentionSupportStaysQuiet() {
        fake.attentionSupported = false
        DesktopDownloadNotifier.notifyDownloadDone("t", "b")
        assertEquals(0, fake.attentionCalls)
    }

    @Test
    fun throwingProbeLeavesTheNotifierInert() {
        fake.probeThrows = true
        DesktopDownloadNotifier.onQueueChanged(listOf(item(DownloadState.DOWNLOADING, done = 50, total = 100, id = "a")))
        DesktopDownloadNotifier.notifyDownloadDone("t", "b")
        assertEquals(emptyList(), fake.progressValues)
        assertEquals(0, fake.attentionCalls)
    }
}
