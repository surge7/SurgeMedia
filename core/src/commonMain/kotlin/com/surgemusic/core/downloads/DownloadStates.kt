package com.surgemusic.core.downloads

/**
 * Canonical download-state sets shared by queue logic and the Android foreground
 * service — two lenses on the same states:
 * - [ACTIVE]/[TERMINAL] drive queue/slot logic (pump eligibility, persistence,
 *   concurrency accounting).
 * - [FGS] answers "does anything still need the foreground service": it is [ACTIVE]
 *   plus FINALIZING — a finalizing item holds no concurrency slot (the slot is freed
 *   when the engine reports Completed) but its finalize (the MediaStore/file move)
 *   must not outlive the service, so the FGS set deliberately includes it.
 */
object DownloadStates {

    /** QUEUED/DOWNLOADING/PAUSED — holds a concurrency slot (queue/slot logic). */
    val ACTIVE: Set<DownloadState> =
        setOf(DownloadState.QUEUED, DownloadState.DOWNLOADING, DownloadState.PAUSED)

    /** DONE/FAILED/CANCELLED — settled history entries. */
    val TERMINAL: Set<DownloadState> =
        setOf(DownloadState.DONE, DownloadState.FAILED, DownloadState.CANCELLED)

    /** [ACTIVE] plus FINALIZING — the states that still need the foreground service. */
    val FGS: Set<DownloadState> = ACTIVE + DownloadState.FINALIZING

    /** True while any item is in an [FGS] state — the service must stay up. */
    fun needsService(items: List<DownloadItem>): Boolean = items.any { it.state in FGS }
}
