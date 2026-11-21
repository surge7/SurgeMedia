package com.surgemusic.app.downloads

import com.surgemusic.app.VideoLibraryParent
import com.surgemusic.app.settings.SettingKeys
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Desktop mover behind the folder-change dialog's move checkbox (Settings ▸ Storage):
 * relocates what [DesktopFinalizer] wrote under the old root — album directories and the
 * rare loose files — into the new root, kind-scoped (a music-folder change moves the music
 * root's content, video untouched). The roots mirror [DesktopFinalizer] and
 * [DesktopLibrary]: a custom folder IS the root (no SurgeMedia subdir), a blank value is
 * the built-in default `~/Music` (or `~/Movies|Videos`) `/SurgeMedia`.
 *
 * Merge rule (skip-and-keep): a target file that already exists is never overwritten —
 * its source copy stays behind and counts as skipped; a same-named album dir merges
 * file-by-file preserving the torrent's sub-paths. Whole subtrees move with a single
 * `Files.move` when the target name is free (ATOMIC_MOVE when the volume supports it,
 * plain move = copy+delete across volumes otherwise), so a big library relocates fast.
 * Afterwards every directory the move emptied is pruned bottom-up — files left behind by
 * skipped collisions keep their parent dirs alive, and the emptied source root goes too.
 */
class DesktopDownloadMover {

    /** Root the finalizer writes to for one kind: a custom folder or the built-in default. */
    private fun rootOf(isVideo: Boolean, custom: String): Path =
        if (custom.isBlank()) {
            val parent = if (isVideo) VideoLibraryParent else "Music"
            Path.of(System.getProperty("user.home"), parent, SettingKeys.BRAND_DIR)
        } else {
            Path.of(custom)
        }

    /** The optional move behind the confirm dialog; a no-op when the root does not exist. */
    suspend fun move(isVideo: Boolean, from: String, to: String): Result<MoveOutcome> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (from == to) return@runCatching MoveOutcome(0, 0)
                val source = rootOf(isVideo, from)
                if (source == rootOf(isVideo, to)) return@runCatching MoveOutcome(0, 0)
                if (!Files.exists(source)) return@runCatching MoveOutcome(0, 0)
                val target = rootOf(isVideo, to)
                Files.createDirectories(target)
                var moved = 0
                var skipped = 0
                source.toFile().listFiles().orEmpty().sortedBy { it.name }.forEach { child ->
                    val dest = target.resolve(child.name).toFile()
                    when {
                        child.isFile && dest.exists() -> skipped++ // loose-file collision: keep both
                        child.isDirectory && dest.exists() -> {
                            // Same-named album: merge file-by-file, skipping name collisions.
                            child.walkTopDown().filter { it.isFile }.sortedBy { it.absolutePath }
                                .forEach { f ->
                                    val rel = f.parentFile.toRelativeString(child)
                                    val destFile = dest.resolve(rel).resolve(f.name)
                                    if (destFile.exists()) {
                                        skipped++
                                    } else {
                                        Files.createDirectories(destFile.parentFile.toPath())
                                        moveTree(f.toPath(), destFile.toPath())
                                        moved++
                                    }
                                }
                            pruneEmpty(child)
                        }
                        else -> {
                            // Free target name: the whole subtree goes in one move.
                            val files = countFiles(child)
                            moveTree(child.toPath(), dest.toPath())
                            moved += files
                        }
                    }
                }
                pruneEmpty(source.toFile())
                MoveOutcome(moved, skipped)
            }
        }

    /** Preserves the torrent's sub-path under the album dir; ATOMIC_MOVE, copy+delete fallback. */
    private fun moveTree(source: Path, target: Path) {
        Files.createDirectories(target.parent)
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            // No ATOMIC_MOVE (staging and target on different volumes): plain move — the
            // JVM implements it as copy+delete, same as DesktopFinalizer's fallback.
            Files.move(source, target)
        }
    }

    /** Files under [dir] (recursive) — the moved-count for a whole-subtree move. `Files.move`. */
    private fun countFiles(dir: File): Int = dir.walkTopDown().count { it.isFile }

    /** Removes directories the move emptied (bottom-up); files left behind keep their parents. */
    private fun pruneEmpty(root: File) {
        root.walkBottomUp().filter { it.isDirectory }.toList()
            .forEach { dir -> dir.listFiles()?.takeIf { it.isEmpty() }?.let { dir.delete() } }
    }
}
