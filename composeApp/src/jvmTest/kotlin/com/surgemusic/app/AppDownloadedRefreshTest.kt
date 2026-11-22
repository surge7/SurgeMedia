package com.surgemusic.app

import com.surgemusic.core.downloads.DownloadItem
import com.surgemusic.core.downloads.DownloadRequest
import com.surgemusic.core.downloads.DownloadState
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The Downloaded tab's live-refresh diff (quality pass D7c): the trigger is a download
 * NEWLY landing in DONE while the tab observes the queue. Restored DONE history is
 * seeded into the seen-set and never counts; a re-download that completes again counts
 * once more; non-DONE states never trigger.
 */
class AppDownloadedRefreshTest {

    private fun item(id: String, state: DownloadState) = DownloadItem(
        request = DownloadRequest(id = id, topicId = 0, title = id, forumName = "f", sizeBytes = 1),
        state = state,
    )

    @Test
    fun onlyDoneItemsCount() {
        val items = listOf(
            item("a", DownloadState.DOWNLOADING),
            item("b", DownloadState.FINALIZING),
            item("c", DownloadState.DONE),
            item("d", DownloadState.PAUSED),
        )
        assertEquals(setOf("c"), doneIds(items))
    }

    @Test
    fun seededSeenSuppressesRestoredHistory_newCompletionTriggers() {
        // The collector seeds its seen-set from the restored queue before observing:
        val restored = listOf(item("a", DownloadState.DONE), item("b", DownloadState.DONE))
        var seen = doneIds(restored)
        // A download finishing while the tab is open is fresh — exactly one trigger:
        val now = restored + item("c", DownloadState.DONE)
        assertEquals(setOf("c"), newlyDone(seen, now))
        // ... and re-seeding collapses it (the collector runs on every emission):
        seen = doneIds(now)
        assertEquals(emptySet(), newlyDone(seen, now))
    }

    @Test
    fun reDownloadCompletingAgainTriggersOnceMore() {
        var seen = doneIds(listOf(item("a", DownloadState.DONE)))
        // The user re-enqueues: the item leaves DONE, the seen-set drops it,
        seen = doneIds(listOf(item("a", DownloadState.QUEUED)))
        // ... and the new round completing is a completion again:
        assertEquals(setOf("a"), newlyDone(seen, listOf(item("a", DownloadState.DONE))))
    }
}
