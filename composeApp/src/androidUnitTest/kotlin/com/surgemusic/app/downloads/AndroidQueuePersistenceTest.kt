package com.surgemusic.app.downloads

import com.surgemusic.core.downloads.PersistedDownload
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/**
 * [AndroidQueuePersistence] corruption + sweep behavior against temp dirs, via the
 * directory (Context-free) constructor — no Android framework involved, so it runs in
 * plain JVM unit tests (same pattern as [LibraryGroupingTest]).
 *
 * Mirror of the desktop store's guarantees: a failed decode quarantines the file as
 * `queue.json.corrupt-<epochMillis>` and skips the orphan sweep entirely (zero decoded
 * entries must never delete real staging data), while a successful decode still sweeps
 * unreferenced staging dirs.
 */
class AndroidQueuePersistenceTest {

    private fun persisted(id: String, stagingPath: String, state: String = "QUEUED") =
        PersistedDownload(
            id = id,
            topicId = 6918211L,
            title = "Artist - Album",
            forumName = "Rock",
            torrentBytesBase64 = null,
            stagingPath = stagingPath,
            wantedFiles = emptyList(),
            state = state,
        )

    /** Writes [content] to the raw queue.json path (bypassing save — it must stay corrupt). */
    private fun writeCorruptQueue(queueFile: File, content: String) {
        queueFile.parentFile?.mkdirs()
        queueFile.writeText(content)
    }

    /** Existing `queue.json.corrupt-*` quarantine files, sorted by name. */
    private fun quarantines(queueFile: File): List<File> =
        queueFile.parentFile?.listFiles { f -> f.name.startsWith("queue.json.corrupt-") }
            .orEmpty()
            .sortedBy { it.name }

    @Test
    fun corruptQueueQuarantinesAndKeepsStagingTree() = runTest {
        val dir = createTempDirectory("surge-queue-test")
        try {
            val queueFile = File(dir, "queue.json")
            // the audit's repro layout: staging/<topicId>/<Album>/ with a file inside
            val albumDir = File(dir, "staging/6918211/Album").apply { mkdirs() }
            val track = File(albumDir, "01 - Song.flac").apply { writeText("audio bytes") }
            writeCorruptQueue(queueFile, "{ truncated")

            val loaded = AndroidQueuePersistence(queueFile, File(dir, "staging")).load()

            // zero decoded entries — and no sweep may have run over the staging tree
            assertEquals(emptyList(), loaded)
            assertTrue(track.exists(), "staged file must survive a corrupt queue file")
            assertTrue(albumDir.exists(), "staged album dir must survive a corrupt queue file")
            val quarantines = quarantines(queueFile)
            assertEquals(1, quarantines.size, "corrupt file must be kept aside, not deleted")
            assertEquals("{ truncated", quarantines.single().readText())
            assertFalse(queueFile.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun successfulDecodeStillSweepsOrphans() = runTest {
        val dir = createTempDirectory("surge-queue-test")
        try {
            val queueFile = File(dir, "queue.json")
            val stagingRoot = File(dir, "staging")
            val liveDir = File(stagingRoot, "t-live").apply { mkdirs() }
            val orphanDir = File(stagingRoot, "t-orphan").apply { mkdirs() }
            AndroidQueuePersistence(queueFile, stagingRoot)
                .save(listOf(persisted("t-live", liveDir.absolutePath)))

            val loaded = AndroidQueuePersistence(queueFile, stagingRoot).load()

            assertEquals(listOf("t-live"), loaded.map { it.id })
            assertTrue(liveDir.exists(), "referenced staging survives")
            assertFalse(
                orphanDir.exists(),
                "a successful decode must still sweep unreferenced staging dirs",
            )
        } finally {
            dir.deleteRecursively()
        }
    }
}

/** Throwaway dir under java.io.tmpdir (no java.nio.file — keeps the test framework-free). */
private fun createTempDirectory(prefix: String): File =
    File.createTempFile(prefix, "").apply {
        delete()
        mkdirs()
    }
