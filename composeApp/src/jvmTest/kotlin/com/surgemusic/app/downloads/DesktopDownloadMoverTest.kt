package com.surgemusic.app.downloads

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [DesktopDownloadMover] on real temp dirs: whole-album subtree moves, nested sub-path
 * preservation, the skip-and-keep merge rule (colliding files stay put and count as
 * skipped) and the empty-source prune. Both endpoints are passed as explicit custom
 * folders — the blank-value to built-in-default mapping is thin glue over the same root
 * math [DesktopFinalizer] uses (and would touch the real user home in a test).
 */
class DesktopDownloadMoverTest {

    private val root: Path = Files.createTempDirectory("surge-move-test")
    private val mover = DesktopDownloadMover()

    private fun dir(name: String): Path = root.resolve(name)

    /** move() against roots inside the test temp dir (custom folder = exact root). */
    private fun move(from: String, to: String, isVideo: Boolean = false): MoveOutcome =
        kotlinx.coroutines.runBlocking {
            mover.move(isVideo, dir(from).toString(), dir(to).toString()).getOrThrow()
        }

    private fun file(path: String, content: String = "x"): Path {
        val p = root.resolve(path)
        Files.createDirectories(p.parent)
        return Files.writeString(p, content)
    }

    @AfterTest
    fun cleanup() {
        root.toFile().deleteRecursively()
    }

    @Test
    fun movesWholeAlbumDirs() {
        file("from/A1/01.flac")
        file("from/A1/02.flac")
        val outcome = move("from", "to")
        assertEquals(2, outcome.moved)
        assertEquals(0, outcome.skipped)
        assertTrue(dir("to/A1/01.flac").toFile().exists())
        assertFalse(dir("from/A1").toFile().exists(), "emptied source root should be pruned")
    }

    @Test
    fun preservesNestedSubPaths() {
        file("from/A1/CD1/01.flac")
        file("from/A1/CD2/02.flac")
        val outcome = move("from", "to")
        assertEquals(2, outcome.moved)
        assertTrue(dir("to/A1/CD1/01.flac").toFile().exists())
        assertTrue(dir("to/A1/CD2/02.flac").toFile().exists())
    }

    @Test
    fun skipsLooseFileCollision() {
        file("from/loose.txt", "source")
        file("to/loose.txt", "target")
        val outcome = move("from", "to")
        assertEquals(0, outcome.moved)
        assertEquals(1, outcome.skipped)
        assertEquals("target", Files.readString(dir("to/loose.txt")))
        assertEquals("source", Files.readString(dir("from/loose.txt")), "source stays on skip")
    }

    @Test
    fun mergesSameNamedAlbumsSkippingCollisions() {
        file("from/A1/01.flac", "src1")
        file("from/A1/02.flac", "src2")
        file("to/A1/01.flac", "tgt1")
        val outcome = move("from", "to")
        assertEquals(1, outcome.moved)
        assertEquals(1, outcome.skipped)
        assertEquals("tgt1", Files.readString(dir("to/A1/01.flac")), "never overwrite")
        assertEquals("src2", Files.readString(dir("to/A1/02.flac")))
        assertEquals("src1", Files.readString(dir("from/A1/01.flac")), "colliding file kept in source")
        assertFalse(dir("from/A1/02.flac").toFile().exists())
    }

    @Test
    fun missingSourceIsNoop() {
        val outcome = move("missing", "to")
        assertEquals(MoveOutcome(0, 0), outcome)
        assertFalse(dir("to").toFile().exists(), "no target dirs created for a missing source")
    }
}
