package com.surgemusic.app.downloads

import android.content.Context
import com.surgemusic.core.downloads.PersistedDownload
import com.surgemusic.core.downloads.QueuePersistence
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * QueuePersistence on android (twin of desktopMain's `DesktopQueuePersistence`): one
 * JSON file at `context.filesDir/queue.json`; staging lives on the app-private external
 * dir (`getExternalFilesDir("staging")` — the same root AppContainer hands the
 * manager as stagingDir).
 *
 * Saves go through a tmp sibling + rename (POSIX rename is atomic) so a crash mid-write
 * can never corrupt the store; a missing file loads as empty. A corrupt file never
 * loads as empty-and-sweep: its bytes are quarantined to `queue.json.corrupt-<epochMillis>`
 * beside the original (an existing quarantine is never overwritten — another timestamp
 * is appended) and the orphan sweep is skipped, because with zero decoded entries every
 * staging dir looks unreferenced and sweeping would delete real partial downloads.
 *
 * Load also prunes dead weight: non-terminal entries whose staging dir vanished are
 * dropped (their torrent cannot resume), while terminal entries
 * ([PersistedDownload.isTerminal]) are exempt — their staging is legitimately deleted
 * after finalize, and they carry the download history. Staging dirs under the staging
 * root that no non-terminal entry references anymore are deleted so they don't
 * accumulate forever.
 */
class AndroidQueuePersistence(
    private val queueFile: File,
    private val stagingRoot: File?,
) : QueuePersistence {

    /** Context wiring: filesDir store + external staging, exactly what AppContainer hands over. */
    constructor(context: Context) : this(File(context.filesDir, FILE), context.getExternalFilesDir(STAGING))

    override suspend fun load(): List<PersistedDownload> = withContext(Dispatchers.IO) {
        val text = runCatching { queueFile.readText() }.getOrNull()
            ?: return@withContext emptyList() // missing (or unreadable) file → clean start
        val entries = runCatching {
            json.decodeFromString(SERIALIZER, text)
        }.getOrElse {
            // corrupt JSON → quarantine the bytes aside and skip the sweep: with zero
            // decoded entries every staging dir looks unreferenced and sweeping would
            // delete real partial downloads
            quarantineCorrupt()
            return@withContext emptyList()
        }
        val live = entries.filter { it.isTerminal || File(it.stagingPath).exists() }
        sweepOrphans(live)
        live
    }

    /**
     * Renames the corrupt queue file to `queue.json.corrupt-<epochMillis>` beside the
     * original, appending another timestamp while the name is taken (two corruptions
     * both survive); best-effort — load has already decided to return empty.
     */
    private fun quarantineCorrupt() {
        runCatching {
            var target = File(queueFile.parentFile, "$FILE.corrupt-${System.currentTimeMillis()}")
            while (target.exists()) {
                target = File(queueFile.parentFile, "${target.name}-${System.currentTimeMillis()}")
            }
            queueFile.renameTo(target)
        }
    }

    override suspend fun save(items: List<PersistedDownload>) {
        withContext(Dispatchers.IO) {
            runCatching {
                queueFile.parentFile?.mkdirs()
                val tmp = File.createTempFile(PREFIX, SUFFIX, queueFile.parentFile)
                tmp.writeText(json.encodeToString(SERIALIZER, items))
                if (!tmp.renameTo(queueFile)) {
                    queueFile.delete()
                    if (!tmp.renameTo(queueFile)) tmp.delete()
                }
            } // failed save is swallowed — the queue re-persists on the next transition
        }
    }

    /**
     * Deletes staging dirs under the staging root no surviving NON-terminal entry
     * references (terminal entries' staging is legitimately gone after finalize).
     */
    private fun sweepOrphans(live: List<PersistedDownload>) {
        val root = stagingRoot ?: return
        runCatching {
            val referenced = live.filterNot { it.isTerminal }
                .mapTo(mutableSetOf()) { File(it.stagingPath).absolutePath }
            root.listFiles().orEmpty()
                .filter { it.absolutePath !in referenced }
                .forEach { it.deleteRecursively() }
        } // orphan sweep is best-effort
    }

    private companion object {
        const val FILE = "queue.json"
        const val STAGING = "staging"
        const val PREFIX = "queue"
        const val SUFFIX = ".json.tmp"

        /** ignoreUnknownKeys: older builds' extra fields stay loadable after an upgrade. */
        val json = Json { ignoreUnknownKeys = true }
        val SERIALIZER = ListSerializer(PersistedDownload.serializer())
    }
}
