package com.surgemusic.app.window

import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * [DesktopWindowStateStore] round-trip and fallback behaviour against a throwaway home
 * dir (the window-geometry twin of [com.surgemusic.app.settings.DesktopSettingsStoreTest]).
 * The Properties flush is async on a daemon thread, so the reload assertion polls until
 * the snapshot lands on disk.
 */
class DesktopWindowStateStoreTest {

    @Test
    fun missingFileLoadsAsNull() {
        val home = createTempDirectory("surge-window-state-test")
        try {
            assertNull(DesktopWindowStateStore(home).load())
        } finally {
            home.toFile().deleteRecursively()
        }
    }

    @Test
    fun saveRoundTripsToAFreshInstance() {
        val home = createTempDirectory("surge-window-state-test")
        try {
            val snapshot = WindowSnapshot(widthDp = 1280f, heightDp = 800f, xDp = 120f, yDp = 96f, maximized = false)
            DesktopWindowStateStore(home).save(snapshot)

            // Async flush: poll a fresh instance over the same home until the write lands
            // (15s — slow CI disks).
            var reloaded: WindowSnapshot?
            val deadline = System.currentTimeMillis() + 15_000
            do {
                reloaded = DesktopWindowStateStore(home).load()
                if (reloaded == snapshot) break
                Thread.sleep(25)
            } while (System.currentTimeMillis() < deadline)
            assertEquals(snapshot, reloaded)
        } finally {
            home.toFile().deleteRecursively()
        }
    }

    @Test
    fun maximizedRoundTripsAndPositionlessSnapshotOmitsXY() {
        val home = createTempDirectory("surge-window-state-test")
        try {
            val store = DesktopWindowStateStore(home)
            store.save(WindowSnapshot(widthDp = 1080f, heightDp = 720f, xDp = null, yDp = null, maximized = true))

            var reloaded: WindowSnapshot?
            val deadline = System.currentTimeMillis() + 15_000
            do {
                reloaded = store.load()
                if (reloaded != null) break
                Thread.sleep(25)
            } while (System.currentTimeMillis() < deadline)
            assertEquals(WindowSnapshot(1080f, 720f, null, null, true), reloaded)
        } finally {
            home.toFile().deleteRecursively()
        }
    }

    @Test
    fun corruptValuesFallBackToNull() {
        val home = createTempDirectory("surge-window-state-test")
        try {
            val dir = home.resolve(".surgemusic")
            Files.createDirectories(dir)
            Files.writeString(dir.resolve("window-state.properties"), "width=banana\nheight=720\n")

            assertNull(DesktopWindowStateStore(home).load())
        } finally {
            home.toFile().deleteRecursively()
        }
    }
}
