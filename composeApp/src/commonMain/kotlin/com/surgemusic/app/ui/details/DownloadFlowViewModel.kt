package com.surgemusic.app.ui.details

import com.surgemusic.core.downloads.PreparedTorrent
import com.surgemusic.core.model.SearchResultRow
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Transient download-flow outcome the shell renders as a snackbar (quality pass D2).
 * [DownloadFlowViewModel] stays strings-free — [Failed.detail] is the raw failure text
 * (exception message, else class simple name; null = the shell's unknownError fallback)
 * so the wording resolves against the active language at render time.
 */
sealed interface DownloadFlowEvent {
    /** Enqueue succeeded: a short "added to downloads" snackbar. */
    data object Added : DownloadFlowEvent

    /**
     * Prepare/start failed: a long snackbar with a Retry action
     * ([DownloadFlowViewModel.retry]). [attempt] is the failing attempt's identity token —
     * pass it back to [retry]; the retry is a no-op once a newer attempt was armed (an old
     * Failed snackbar can stay actionable while snackbars queue).
     */
    data class Failed(val detail: String?, val attempt: Long) : DownloadFlowEvent
}

/** A multi-file torrent parked for the chooser: row + parsed files until the user confirms. */
data class PendingSelection(val row: SearchResultRow, val prepared: PreparedTorrent)

/** One arm of the sticky retry: what a Retry action re-runs, captured at attempt start. */
private sealed interface Attempt {
    /** The row the attempt captured; every completion is guarded against it. */
    val row: SearchResultRow

    data class Prepare(override val row: SearchResultRow) : Attempt
    data class Start(
        override val row: SearchResultRow,
        val prepared: PreparedTorrent,
        val wantedFiles: Set<Int>,
    ) : Attempt
}

/**
 * Details-pane download flow as a plain state holder (quality pass D2): prepare → file
 * chooser → start with the sticky retry snackbar — the ~100 lines of recursive local
 * functions that used to live inside `App`. Plain class with [StateFlow]s launched on
 * `Dispatchers.Main`, same shape as the other view models (SearchViewModel & co): not
 * tied to composition lifetime — constructible outside composition, so the shell can
 * lift it to the DI container later — and unit-testable on the JVM
 * (`DownloadFlowViewModelTest`).
 *
 * Sticky retry: the snackbar with Retry can outlive the initial attempt. Every attempt
 * captures its row ([Attempt]); every completion and every retry compares the captured
 * row against [selectedTopicId] — the topic the details pane currently shows — before
 * touching the shared flags, so a slow prepare/start that lands after the user closed
 * the pane or opened another row is dropped instead of clobbering the new row's state.
 * The guard also arms at attempt start: a queued start can no longer park a stuck
 * spinner over a row the user has already moved on from. Retrying re-runs the
 * originally captured attempt — a failed start re-enqueues the captured prepared torrent
 * and file selection without a re-fetch or a chooser round-trip — not whatever is
 * selected now.
 *
 * Snackbars stay in the shell: the holder emits [DownloadFlowEvent]s; `App` renders
 * them through the active language and calls [retry] with the event's attempt token when
 * the user taps Retry (a stale tap — a newer attempt armed since — is a no-op).
 */
class DownloadFlowViewModel(
    private val prepareFn: suspend (SearchResultRow) -> Result<PreparedTorrent>,
    private val startFn: suspend (SearchResultRow, PreparedTorrent, Set<Int>) -> Result<Unit>,
    // Dispatchers.Main by default; tests inject a test dispatcher (the compose-desktop
    // test classpath ships a competing Dispatchers.Main factory, so setMain is unreliable).
    mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
) {
    private val scope = CoroutineScope(SupervisorJob() + mainDispatcher)

    /** An attempt is in flight (the details button is a spinner). */
    private val _downloading = MutableStateFlow(false)
    val downloading: StateFlow<Boolean> = _downloading.asStateFlow()

    /** The last attempt enqueued; the details button becomes "Added — go to Downloads". */
    private val _added = MutableStateFlow(false)
    val added: StateFlow<Boolean> = _added.asStateFlow()

    /** The last attempt's failure text (null = idle); shown inline on the details pane. */
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /** Non-null while the multi-file chooser is up ([PendingSelection]). */
    private val _pendingSelection = MutableStateFlow<PendingSelection?>(null)
    val pendingSelection: StateFlow<PendingSelection?> = _pendingSelection.asStateFlow()

    /** Snackbar events; a small drop-oldest buffer keeps `tryEmit` from back-pressuring the flow. */
    private val _events = MutableSharedFlow<DownloadFlowEvent>(
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<DownloadFlowEvent> = _events.asSharedFlow()

    /** Topic id of the row the details pane shows (null = closed); the staleness guard. */
    private var selectedTopicId: Long? = null

    /** The captured attempt a Retry re-runs (keeps its originally captured row). */
    private var lastAttempt: Attempt? = null

    /** Identity token of [lastAttempt]; a Failed event retrying any other token is stale. */
    private var lastAttemptId = 0L

    /** Monotonic source of attempt identity tokens. */
    private var nextAttemptId = 0L

    /**
     * Details selection changed: [topicId] of the newly opened row, or null when closed.
     * Re-arms the staleness guard and resets the whole flow state — a fresh row opens
     * with a clean pane — so completions of attempts for earlier rows land on the guard
     * and are dropped.
     *
     * Idempotent for the topic already armed (quality pass D1): since the holder moved to
     * the DI container, the shell re-syncs it with a [LaunchedEffect] on the (possibly
     * recreated-and-restored) selection, and a recreation re-arms the SAME topic — a reset
     * there would clobber exactly the in-flight prepare / parked chooser this lift exists
     * to preserve, so the sync is a no-op instead.
     */
    fun showTopic(topicId: Long?) {
        if (topicId == selectedTopicId) return
        selectedTopicId = topicId
        _downloading.value = false
        _added.value = false
        _error.value = null
        _pendingSelection.value = null
    }

    /** Details Download (or its inline Retry) button: fetch + parse the torrent for [row]. */
    fun prepare(row: SearchResultRow) {
        begin(Attempt.Prepare(row))
    }

    /** Chooser confirmed: enqueue with the user's [wantedFiles] (captured for retry). */
    fun confirmSelection(wantedFiles: Set<Int>) {
        val pending = _pendingSelection.value ?: return
        _pendingSelection.value = null
        begin(Attempt.Start(pending.row, pending.prepared, wantedFiles))
    }

    /** Chooser dismissed: drop the parked torrent; the pane returns to idle. */
    fun dismissSelection() {
        _pendingSelection.value = null
    }

    /**
     * The failure snackbar's Retry action for the attempt behind [attempt]'s Failed event:
     * re-run the captured attempt for its row — but only while it is still the latest one
     * armed. An older Failed snackbar can stay actionable while snackbars queue (the shell
     * acts on one at a time); retrying it after a newer begin must not re-run
     * [lastAttempt] — for the same torrent that would double-enqueue, across rows it
     * would run a foreign row's attempt.
     */
    fun retry(attempt: Long) {
        if (attempt != lastAttemptId) return
        lastAttempt?.let(::begin)
    }

    /**
     * Arms an attempt: the guard first (a late-armed attempt must not clobber a newer
     * selection — the flags below are that row's pane state), then reset to in-flight,
     * then run.
     */
    private fun begin(attempt: Attempt) {
        if (stale(attempt.row)) return
        val attemptId = ++nextAttemptId
        lastAttempt = attempt
        lastAttemptId = attemptId
        _downloading.value = true
        _added.value = false
        _error.value = null
        scope.launch { run(attempt, attemptId) }
    }

    private suspend fun run(attempt: Attempt, attemptId: Long) {
        when (attempt) {
            is Attempt.Prepare -> prepareFn(attempt.row).fold(
                onSuccess = { prepared ->
                    if (stale(attempt.row)) return@fold
                    if (prepared.files.size > 1) {
                        _downloading.value = false
                        // Multi-file torrent: let the user pick what to download.
                        _pendingSelection.value = PendingSelection(attempt.row, prepared)
                    } else {
                        // Single file: straight to enqueue (begin re-arms the in-flight
                        // flags and captures the Start attempt for retry).
                        begin(Attempt.Start(attempt.row, prepared, prepared.files.map { it.index }.toSet()))
                    }
                },
                onFailure = { failed(attempt, attemptId, it) },
            )
            is Attempt.Start -> startFn(attempt.row, attempt.prepared, attempt.wantedFiles).fold(
                onSuccess = {
                    if (stale(attempt.row)) return@fold
                    _downloading.value = false
                    _added.value = true
                    _events.tryEmit(DownloadFlowEvent.Added)
                },
                onFailure = { failed(attempt, attemptId, it) },
            )
        }
    }

    /** Guarded failure: inline error on the pane + a Failed event for the retry snackbar. */
    private fun failed(attempt: Attempt, attemptId: Long, e: Throwable) {
        if (stale(attempt.row)) return
        _downloading.value = false
        val detail = e.message ?: e::class.simpleName
        _error.value = detail
        _events.tryEmit(DownloadFlowEvent.Failed(detail, attemptId))
    }

    /** True when [row] is no longer the open details topic: the result lands untouched. */
    private fun stale(row: SearchResultRow): Boolean = selectedTopicId != row.topicId
}
