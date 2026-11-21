package com.surgemusic.app.downloads

import com.surgemusic.app.IsMacOs
import com.surgemusic.app.IsWindows
import java.awt.Desktop
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Desktop "Open folder" (Downloaded tab): opens a release's directory in the OS file
 * manager — macOS `open -R` reveals and selects the folder in Finder, Windows
 * `explorer /select,` highlights it, Linux `xdg-open` opens it; on Linux (and as the
 * last-resort fallback everywhere) `java.awt.Desktop.open` hands the directory to the
 * default file manager. All of it runs off the main thread.
 *
 * A release's directory comes from [DesktopLibrary.directoryOf] — the same roots [list]
 * enumerates, so the button always opens what the card describes, including custom
 * folders and the legacy root.
 */
class DesktopRevealer(private val library: DesktopLibrary) {

    suspend fun reveal(release: DownloadedRelease): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = library.directoryOf(release)
                ?: error("unknown library root ${release.rootId}")
            if (!Files.exists(dir)) error("folder is gone: $dir")
            when {
                IsMacOs -> ProcessBuilder("open", "-R", dir.toString()).start().waitFor() == 0
                    || error("Finder could not reveal $dir")
                IsWindows -> ProcessBuilder("explorer", "/select,$dir").start()
                // explorer returns 1 even on success — its exit code proves nothing; the
                // only real failure this seam can report is an IOException (no shell).
                else -> openLinux(dir)
            }
            Unit
        }
    }

    /**
     * Linux: `xdg-open` first (the desktop's file manager association), then the AWT
     * Desktop API as the fallback when xdg-open is missing or refuses the directory.
     */
    private fun openLinux(dir: Path) {
        val viaXdg = runCatching {
            ProcessBuilder("xdg-open", dir.toString()).start().waitFor() == 0
        }.getOrDefault(false)
        if (viaXdg) return
        if (Desktop.isDesktopSupported()) {
            Desktop.getDesktop().open(dir.toFile())
        } else {
            error("no file manager: xdg-open failed and AWT Desktop is unsupported")
        }
    }
}
