package com.surgemusic.app.downloads

import com.surgemusic.core.downloads.PersistedDownload
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createTempDirectory
import kotlin.io.path.exists
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/**
 * [DesktopQueuePersistence] load-side prune against a throwaway home dir: terminal
 * entries (DONE/FAILED/CANCELLED) must survive the staging-path prune and the orphan
 * sweep (their staging is legitimately deleted after finalize), non-terminal entries
 * with vanished staging still drop, and pre-history files (no state/bytesTotal/note
 * fields) load with their defaults.
 *
 * Corruption handling: a failed decode must quarantine the file as
 * `queue.json.corrupt-<epochMillis>` (never overwriting an earlier quarantine) and skip
 * the orphan sweep entirely — zero decoded entries must never sweep real staging data.
 */
class DesktopQueuePersistenceTest {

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

    /** Writes the store file via the real store — the same JSON a save produces. */
    private suspend fun writeQueue(home: Path, entries: List<PersistedDownload>) {
        DesktopQueuePersistence(home).save(entries)
    }

    /** The audit's repro layout: staging/<topicId>/<Album>/ under the throwaway home. */
    private fun stagedTrack(home: Path): Path =
        home.resolve(".surgemusic").resolve("staging").resolve("6918211").resolve("Album")

    /** Creates [stagedTrack] with one file inside, so a sweep would delete it. */
    private fun populateStaging(home: Path): Path {
        val albumDir = stagedTrack(home)
        Files.createDirectories(albumDir)
        Files.writeString(albumDir.resolve("01 - Song.flac"), "audio bytes")
        return albumDir
    }

    /** Writes [content] to the raw queue.json path (bypassing save — it must stay corrupt). */
    private fun writeCorruptQueue(home: Path, content: String = "{ truncated") {
        Files.createDirectories(home.resolve(".surgemusic"))
        Files.writeString(home.resolve(".surgemusic").resolve("queue.json"), content)
    }

    /** Existing `queue.json.corrupt-*` quarantine files, sorted by name. */
    private fun quarantines(home: Path): List<Path> =
        Files.list(home.resolve(".surgemusic")).use { stream ->
            stream.filter { it.fileName.toString().startsWith("queue.json.corrupt-") }
                .sorted()
                .toList()
        }

    private val CORRUPT = "{ truncated"

    @Test
    fun corruptQueueQuarantinesAndKeepsStagingTree() = runTest {
        val home = createTempDirectory("surge-queue-test")
        try {
            val albumDir = populateStaging(home)
            val track = albumDir.resolve("01 - Song.flac")
            writeCorruptQueue(home, CORRUPT)

            val loaded = DesktopQueuePersistence(home).load()

            // zero decoded entries — and no sweep may have run over the staging tree
            assertEquals(emptyList(), loaded)
            assertTrue(track.exists(), "staged file must survive a corrupt queue file")
            assertTrue(albumDir.exists(), "staged album dir must survive a corrupt queue file")
            val quarantines = quarantines(home)
            assertEquals(1, quarantines.size, "corrupt file must be kept aside, not deleted")
            assertTrue(quarantines.first().fileName.toString().startsWith("queue.json.corrupt-"))
            assertEquals(CORRUPT, Files.readString(quarantines.first()))
            assertFalse(Files.exists(home.resolve(".surgemusic").resolve("queue.json")))
        } finally {
            home.toFile().deleteRecursively()
        }
    }

    @Test
    fun twoCorruptionsKeepBothQuarantines() = runTest {
        val home = createTempDirectory("surge-queue-test")
        try {
            writeCorruptQueue(home, CORRUPT)
            DesktopQueuePersistence(home).load()
            writeCorruptQueue(home, "{ second corruption")
            DesktopQueuePersistence(home).load()

            val quarantines = quarantines(home)
            assertEquals(
                2,
                quarantines.size,
                "a second corruption must never overwrite the first quarantine",
            )
            // distinct timestamped names, each holding its own corrupt bytes
            assertEquals(listOf(CORRUPT, "{ second corruption"), quarantines.map { Files.readString(it) })
        } finally {
            home.toFile().deleteRecursively()
        }
    }

    @Test
    fun saveAfterCorruptionKeepsQuarantine() = runTest {
        val home = createTempDirectory("surge-queue-test")
        try {
            writeCorruptQueue(home, CORRUPT)
            DesktopQueuePersistence(home).load()
            val quarantines = quarantines(home)
            assertEquals(1, quarantines.size)

            // the next queue transition re-persists the store — the quarantine must live on
            DesktopQueuePersistence(home).save(emptyList())

            assertEquals(1, quarantines(home).size, "save must not touch the quarantine")
            assertEquals(CORRUPT, Files.readString(quarantines.first()))
        } finally {
            home.toFile().deleteRecursively()
        }
    }

    @Test
    fun successfulDecodeStillSweepsOrphans() = runTest {
        val home = createTempDirectory("surge-queue-test")
        try {
            val stagingRoot = home.resolve(".surgemusic").resolve("staging")
            val liveDir = stagingRoot.resolve("t-live")
            val orphanDir = stagingRoot.resolve("t-orphan")
            Files.createDirectories(liveDir)
            Files.createDirectories(orphanDir)
            writeQueue(home, listOf(persisted("t-live", liveDir.toString())))

            val loaded = DesktopQueuePersistence(home).load()

            assertEquals(listOf("t-live"), loaded.map { it.id })
            assertTrue(liveDir.exists(), "referenced staging survives")
            assertFalse(
                orphanDir.exists(),
                "a successful decode must still sweep unreferenced staging dirs",
            )
        } finally {
            home.toFile().deleteRecursively()
        }
    }

    @Test
    fun terminalEntriesSurviveStagingPruneAndOrphanSweep() = runTest {
        val home = createTempDirectory("surge-queue-test")
        try {
            val stagingRoot = home.resolve(".surgemusic").resolve("staging")
            val liveDir = stagingRoot.resolve("t-live")
            val historyDir = stagingRoot.resolve("t-cancelled")
            Files.createDirectories(liveDir)
            Files.createDirectories(historyDir)
            writeQueue(
                home,
                listOf(
                    persisted("t-live", liveDir.toString()),
                    persisted("t-dead", stagingRoot.resolve("t-dead").toString()), // staging gone
                    persisted("t-done", stagingRoot.resolve("t-done").toString(), state = "DONE"),
                    persisted("t-cancelled", historyDir.toString(), state = "CANCELLED"),
                ),
            )

            val loaded = DesktopQueuePersistence(home).load()

            // non-terminal with missing staging dropped; terminal entries survive the prune
            assertEquals(listOf("t-live", "t-done", "t-cancelled"), loaded.map { it.id })
            // orphan sweep: a dir referenced only by a terminal entry is swept, the
            // non-terminal entry's staging survives
            assertTrue(liveDir.exists(), "live entry's staging must survive")
            assertFalse(historyDir.exists(), "staging referenced only by history must be swept")
        } finally {
            home.toFile().deleteRecursively()
        }
    }

    @Test
    fun legacyQueueFileLoadsWithDefaultsAndKeepsNonTerminalPrune() = runTest {
        val home = createTempDirectory("surge-queue-test")
        try {
            val stagingRoot = home.resolve(".surgemusic").resolve("staging")
            val liveDir = stagingRoot.resolve("t-old")
            Files.createDirectories(liveDir)
            // pre-history format: no state/bytesTotal/note fields (paths need JSON escaping)
            val liveJsonPath = liveDir.toString().replace("\\", "\\\\")
            val goneJsonPath = stagingRoot.resolve("t-gone").toString().replace("\\", "\\\\")
            Files.createDirectories(home.resolve(".surgemusic"))
            Files.writeString(
                home.resolve(".surgemusic").resolve("queue.json"),
                """
                [
                  {"id":"t-old","topicId":6918211,"title":"Old","forumName":"Rock",
                   "torrentBytesBase64":null,"stagingPath":"$liveJsonPath","wantedFiles":[0,2]},
                  {"id":"t-gone","topicId":6918212,"title":"Gone","forumName":"Pop",
                   "torrentBytesBase64":null,"stagingPath":"$goneJsonPath","wantedFiles":[]}
                ]
                """.trimIndent(),
            )

            val loaded = DesktopQueuePersistence(home).load()

            assertEquals(
                listOf("t-old"),
                loaded.map { it.id },
                "vanished staging still prunes legacy (non-terminal) entries",
            )
            val entry = loaded.single()
            assertEquals("QUEUED", entry.state, "legacy entries default to the resumable queue")
            assertEquals(0L, entry.bytesTotal)
            assertEquals(null, entry.note)
            assertEquals(listOf(0, 2), entry.wantedFiles)
            assertFalse(entry.isTerminal)
        } finally {
            home.toFile().deleteRecursively()
        }
    }
}
