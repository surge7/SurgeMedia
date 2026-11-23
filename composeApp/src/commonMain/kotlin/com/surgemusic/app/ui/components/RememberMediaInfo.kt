// File-level opt-in: the multiplatform atomics API (the process-wide cache below) is still
// experimental in the Kotlin stdlib.
@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package com.surgemusic.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import com.surgemusic.core.model.MediaInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.concurrent.atomics.AtomicReference

/**
 * Cache cap for [MediaInfoCache], in entries (task FB / plan B2). One classification is a
 * `title + forum name` pair; a search page is a few dozen rows and the downloads /
 * details views show a subset of those, so 512 comfortably covers everything a session
 * revisits. Overflow is handled the simple way: when full, the next publish keeps only the
 * newest entry (the cache resets and refills from whatever is on screen).
 */
private const val MEDIA_INFO_CACHE_MAX = 512

/** Cache key — a `data class` over the two inputs [MediaInfo.fromTitle] is a pure function of. */
private data class MediaInfoKey(val title: String, val forumName: String)

/**
 * Process-wide bounded cache of parsed classifications: an immutable snapshot map behind
 * an atomic reference, so composition reads are lock-free and publishes (from whichever
 * thread a `Dispatchers.Default` computation resumes on) copy-on-write and CAS the new
 * snapshot in. `commonMain` cannot see `java.util.concurrent`, and the atomics API is
 * multiplatform — hence this shape rather than a `ConcurrentHashMap`.
 */
private val MediaInfoCache = AtomicReference<Map<MediaInfoKey, MediaInfo>>(emptyMap())

/**
 * The card/row media classification for [title] + [forumName] (plan B2): caches
 * [MediaInfo.fromTitle] process-wide and computes misses off the main thread, so list
 * rows stop running its ~50 regex scans during composition.
 *
 * - Cache hit (a row seen before): returns synchronously, so its chips render with no
 *   layout pop.
 * - Cache miss: [MediaInfo] is `null` until the `Dispatchers.Default` computation lands;
 *   callers render the chips row only when the value is non-null.
 */
@Composable
fun rememberMediaInfo(title: String, forumName: String): MediaInfo? =
    rememberMediaInfo(title, forumName, compute = MediaInfo::fromTitle)

/**
 * [rememberMediaInfo] with the pure classification function injected — the seam the
 * jvmTest uses to record which thread the computation ran on.
 */
@Composable
internal fun rememberMediaInfo(
    title: String,
    forumName: String,
    compute: (title: String, forumName: String) -> MediaInfo,
): MediaInfo? {
    val key = MediaInfoKey(title, forumName)
    // Hit: serve synchronously and skip the producer entirely — no recompute, no pop.
    MediaInfoCache.load()[key]?.let { return it }
    // Miss: compute on Dispatchers.Default, publish into the cache, report null until then.
    val info by produceState<MediaInfo?>(initialValue = null, key) {
        value = withContext(Dispatchers.Default) { compute(title, forumName) }
        MediaInfoCache.publish(key, requireNotNull(value))
    }
    return info
}

/** Copy-on-write publish into [MediaInfoCache], resetting it when [MEDIA_INFO_CACHE_MAX] is exceeded. */
private fun AtomicReference<Map<MediaInfoKey, MediaInfo>>.publish(key: MediaInfoKey, info: MediaInfo) {
    while (true) {
        val current = load()
        val next =
            if (current.size >= MEDIA_INFO_CACHE_MAX) mapOf(key to info) else current + (key to info)
        if (compareAndSet(current, next)) return
    }
}
