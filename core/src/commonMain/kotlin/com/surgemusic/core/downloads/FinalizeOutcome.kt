package com.surgemusic.core.downloads

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Structured outcome of one finalize round (audit C8): the note/error a finalize leaves
 * on a [DownloadItem] as structured data instead of a pre-rendered English sentence —
 * the Downloads screen renders it through the active language (Russian pluralizes the
 * file count; the sentence frames differ). The destination labels ride along verbatim:
 * filesystem/MediaStore paths are locale-neutral data, never translated.
 *
 * [DownloadManager]'s finalize seam speaks `Result<String>` (kept untouched), so an
 * outcome travels as a compact JSON wire string: the platform finalizers [encode] it
 * (success returns it directly; a failure rides `exception.message`, which the manager
 * copies onto the item verbatim) and the screen [decode]s it back. Anything [decode]
 * cannot parse — legacy persisted history, engine/tracker failure messages — is shown
 * as the raw string, exactly as before.
 */
@Serializable
sealed interface FinalizeOutcome {

    /** A finalize that moved at least one file into the libraries. */
    @Serializable
    @SerialName("done")
    data class Done(
        /** Media files actually moved/copied into a library. */
        val fileCount: Int,
        /** Where the files landed, as the platform labels it (`~/Music/SurgeMedia/Album`,
         *  `Music/SurgeMedia/Album`, a SAF tree id) — shown verbatim. */
        val destinations: List<String>,
        /** Files auto-renamed on name collisions (`name (1).ext`). */
        val renamed: Int = 0,
        /** Per-file skip details (`"name: cause"`) — files left in staging. */
        val skipped: List<String> = emptyList(),
    ) : FinalizeOutcome

    /** A finalize that moved nothing — the item fails with this outcome as its error. */
    @Serializable
    @SerialName("failed")
    data class Failed(
        val cause: FailureCause,
        /** Per-file causes (`"name: cause"`) for [FailureCause.NO_FILES]; the raw platform
         *  message for [FailureCause.PLATFORM]. Rendered raw after the localized headline. */
        val detail: List<String> = emptyList(),
    ) : FinalizeOutcome

    /** Why a finalize moved nothing. */
    @Serializable
    enum class FailureCause {
        /** Every media file failed individually (per-file isolation exhausted the batch). */
        @SerialName("no-files")
        NO_FILES,

        /** An unexpected platform failure (storage IO, security, …) aborted the round. */
        @SerialName("platform")
        PLATFORM,
    }

    /** The compact JSON wire string carried by the item's note/error field. */
    fun encode(): String = json.encodeToString(this)

    companion object {
        private val json = Json { ignoreUnknownKeys = true } // forward-compatible round trips

        /**
         * Parses a stored note/error back into an outcome; null when the string is not
         * one (legacy history entries, engine/tracker messages) — callers render it raw.
         */
        fun decode(raw: String?): FinalizeOutcome? = raw?.let { value ->
            runCatching { json.decodeFromString<FinalizeOutcome>(value) }.getOrNull()
        }
    }
}
