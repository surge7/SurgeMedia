package com.surgemusic.core.diag

/**
 * The app's logging seam: everything that wants to be diagnosable in a packaged build
 * (stdout is discarded on desktop) routes through [info]/[warn]/[error], which forward to
 * [sink] — the platform installs one at startup (desktop: an append file under
 * `~/.surgemusic/logs/`, see Main.kt's `installLogSink`; Android: the sink stays null and
 * the println fallback lands in logcat under System.out, which IS logcat-visible).
 *
 * Redaction is part of the contract: private-tracker announce URLs carry the user's
 * passkey in the query string, so no query string may ever reach a log line. Callers
 * pre-clean with [redactUrlQuery] / [redactUrls] — the helpers are part of the public
 * seam and unit-tested in jvmSharedTest; the engine's alert path and the app's
 * download-error sink (both AppContainers' logError) both route through [redactUrls].
 */
object SurgeLog {

    /**
     * Pluggable sink `(level, tag, message) -> Unit`, installed by the platform at startup.
     * Null (tests, dev builds before install, Android) → `println("$tag: $message")`
     * fallback — keeps test runs quiet and stdout visible for dev builds.
     */
    @Volatile
    var sink: ((level: String, tag: String, message: String) -> Unit)? = null

    /** Informational (announce results, gate transitions) — routes through [sink] or println. */
    fun info(tag: String, message: String) = log("info", tag, message)

    /** Recoverable trouble (libtorrent error alerts) — routes through [sink] or println. */
    fun warn(tag: String, message: String) = log("warn", tag, message)

    /** Contained failures (download event/finalize errors) — routes through [sink] or println. */
    fun error(tag: String, message: String) = log("error", tag, message)

    /** Reads the volatile sink once, so a concurrent reinstall can't split tag from message. */
    private fun log(level: String, tag: String, message: String) {
        val s = sink
        if (s != null) s(level, tag, message) else println("$tag: $message")
    }
}

/**
 * Everything from the first `?` on is cut (the URL sans query); a URL without a query
 * comes back unchanged. Private-tracker announce URLs carry the passkey in the query —
 * this is the drop-the-query half of the redaction contract (see [SurgeLog]). The app's
 * download-error sink rides on the composed [redactUrls] (both AppContainers' logError).
 */
fun redactUrlQuery(url: String): String {
    val queryAt = url.indexOf('?')
    return if (queryAt >= 0) url.substring(0, queryAt) else url
}

/**
 * Replaces every `https?://\S+` match in [text] with its query-less form ([redactUrlQuery]),
 * preserving the surrounding text — libtorrent alert messages embed announce URLs verbatim,
 * so the alert path runs its `message()` through this before logging; the app's
 * download-error sink (both AppContainers' logError) routes its composed message through
 * this too.
 */
fun redactUrls(text: String): String =
    URL_WITH_QUERY.replace(text) { match -> redactUrlQuery(match.value) }

private val URL_WITH_QUERY = Regex("https?://\\S+")
