package com.surgemusic.app.ui.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.surgemusic.app.downloads.DownloadFilesCleaner
import com.surgemusic.app.downloads.NoopDownloadFilesCleaner
import com.surgemusic.app.ui.components.SurgeChip
import com.surgemusic.app.ui.components.SurgeConfirmDialog
import com.surgemusic.app.ui.components.SurgePanel
import com.surgemusic.app.ui.components.SurgeSectionHeader
import com.surgemusic.app.ui.components.SurgeTextButton
import com.surgemusic.app.ui.components.MediaFormatChips
import com.surgemusic.app.ui.components.SurgeResultBanner
import com.surgemusic.app.ui.components.rememberMediaInfo
import com.surgemusic.app.ui.strings.AppStrings
import com.surgemusic.app.ui.strings.LocalStrings
import com.surgemusic.app.ui.theme.surgeControlBorder
import com.surgemusic.core.downloads.DownloadItem
import com.surgemusic.core.downloads.DownloadManager
import com.surgemusic.core.downloads.DownloadState
import com.surgemusic.core.downloads.DownloadStates
import com.surgemusic.core.downloads.FinalizeOutcome
import com.surgemusic.core.engine.TorrentFileInfo
import com.surgemusic.core.model.SizeParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Banner outcome of a delete/cleanup action — structured so the screen renders it through
 * the active language ([DeleteFailed.detail] stays the raw exception message).
 */
sealed interface DownloadsMessage {
    data class DeletedFiles(val count: Int) : DownloadsMessage
    data class DeleteFailed(val detail: String?) : DownloadsMessage
}

/**
 * Downloads view model (plan Task 8): a thin wrapper over [DownloadManager]'s item
 * state with pause/resume/cancel pass-through, plus history management — [remove] /
 * [clearCompleted] trim the list, and [deleteFiles] / [deleteAllFiles] run the platform
 * [DownloadFilesCleaner] and flash the result into [message] (consumed by the screen's
 * banner). Plain class with `StateFlow`s on `Dispatchers.Main`, same shape as
 * SearchViewModel; tests/previews use [NoopDownloadFilesCleaner].
 */
class DownloadsViewModel(
    private val manager: DownloadManager,
    private val cleaner: DownloadFilesCleaner = NoopDownloadFilesCleaner,
) {
    val items: StateFlow<List<DownloadItem>> = manager.items

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val _message = MutableStateFlow<DownloadsMessage?>(null)

    /** Last delete/cleanup outcome; null = nothing to banner. Dismiss via [consumeMessage]. */
    val message: StateFlow<DownloadsMessage?> = _message.asStateFlow()

    fun consumeMessage() {
        _message.value = null
    }

    fun pause(id: String) = manager.pause(id)

    /** Pauses every DOWNLOADING item (audit C8 — the action used to live only in the Android notification). */
    fun pauseAll() = manager.pauseAll()

    fun resume(id: String) = manager.resume(id)

    fun cancel(id: String) = manager.cancel(id)

    /** Parsed file list of the item's staged torrent (chooser data source; empty = unparsable). */
    fun torrentFiles(id: String): List<TorrentFileInfo> = manager.torrentFiles(id)

    /** The item's wanted file set (empty set = every file, engine semantics). */
    fun wantedFiles(id: String): Set<Int> = manager.wantedFiles(id)

    /** Extends the item's selection with [newFileIndices] — the "Add files" flow. */
    fun addFiles(item: DownloadItem, newFileIndices: Set<Int>): Boolean =
        manager.addFiles(item.request.id, newFileIndices)

    fun remove(id: String) = manager.remove(id)

    fun clearCompleted() = manager.clearCompleted()

    /** Deletes this item's finalized files, then drops it from the history. */
    fun deleteFiles(item: DownloadItem) {
        scope.launch {
            cleaner.deleteFor(item).onSuccess { n ->
                manager.remove(item.request.id)
                flash(DownloadsMessage.DeletedFiles(n))
            }.onFailure {
                flash(DownloadsMessage.DeleteFailed(it.message))
            }
        }
    }

    /** Deletes every file the app finalized and clears the finished history. */
    fun deleteAllFiles() {
        scope.launch {
            cleaner.deleteAll().onSuccess { n ->
                manager.clearCompleted()
                flash(DownloadsMessage.DeletedFiles(n))
            }.onFailure {
                flash(DownloadsMessage.DeleteFailed(it.message))
            }
        }
    }

    private fun flash(text: DownloadsMessage) {
        _message.value = text
    }
}

/** Centered content cap for wide windows — beyond this the card grid just widens margins. */
private val MaxContentWidth = 1080.dp

/** Localized text for the transient result banner (delete succeeded / failed). */
private fun bannerText(msg: DownloadsMessage, strings: AppStrings): String = when (msg) {
    is DownloadsMessage.DeletedFiles -> strings.deletedFiles(msg.count)
    is DownloadsMessage.DeleteFailed -> strings.deleteFailed(msg.detail)
}

/**
 * Downloads tab (plan Task 8): one card per queue item — title, forum, progress bar
 * (only where progress means something — no bar for queued/failed/cancelled, audit C8),
 * status chip, counters + percentage (and a time-remaining estimate while a real transfer
 * rate exists), Pause/Resume toggle and Cancel; terminal cards add Remove (and Delete
 * files when DONE). The header offers Pause all, Clear history (behind a confirmation,
 * audit C8) and Delete all files (the latter behind a confirmation). Empty state:
 * "No downloads yet — find a movie, album or show".
 *
 * Active and history items are split into two sections (audit C8) instead of interleaved:
 * headers render only when both exist, so a screen full of one kind keeps today's look.
 *
 * A card's finalize note/error is [FinalizeOutcome] wire data (audit C8): the screen
 * decodes and renders it through the active language; strings that don't decode (legacy
 * history, deep-plumbing engine/tracker failures) render raw behind a localized prefix.
 *
 * Tablet/desktop: the cards flow into an adaptive grid (one ~340dp+ card per column, so
 * phones stay single-column while tablets get two or three), and the whole column is
 * capped at [MaxContentWidth] and centered so cards don't stretch absurdly on wide windows.
 */
@Composable
fun DownloadsScreen(
    viewModel: DownloadsViewModel,
    modifier: Modifier = Modifier,
) {
    val items by viewModel.items.collectAsState()
    // Collected before the empty-state early return so the result banner ("Deleted N files")
    // stays visible even when a delete emptied the list — previously the banner died with it.
    val message by viewModel.message.collectAsState()
    val strings = LocalStrings.current

    if (items.isEmpty()) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                message?.let { msg ->
                    SurgeResultBanner(
                        text = bannerText(msg, strings),
                        onDismiss = viewModel::consumeMessage,
                    )
                }
                SurgePanel(modifier = Modifier.padding(24.dp)) {
                    Column(
                        modifier = Modifier.padding(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(48.dp),
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = strings.emptyDownloads,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
        return
    }

    var pendingDeleteItem by remember { mutableStateOf<DownloadItem?>(null) }
    var pendingAddItem by remember { mutableStateOf<DownloadItem?>(null) }
    var showClearHistory by remember { mutableStateOf(false) }
    var showDeleteAll by remember { mutableStateOf(false) }

    // Active items first, settled history after (audit C8): the terminal entries no longer
    // interleave with in-flight ones. Headers only when both sections exist — a screen of
    // one kind alone keeps the old unheadered look.
    val active = items.filterNot { it.state in DownloadStates.TERMINAL }
    val history = items.filter { it.state in DownloadStates.TERMINAL }

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(modifier = Modifier.fillMaxSize().widthIn(max = MaxContentWidth)) {
            message?.let { msg ->
                SurgeResultBanner(
                    text = bannerText(msg, strings),
                    onDismiss = viewModel::consumeMessage,
                )
            }

            // The header actions wrap as WHOLE buttons, end-aligned so the look is unchanged
            // when they fit one line. A plain Row with a weighted spacer squeezed the last
            // button into whatever width was left — at phone width in Russian that broke
            // "Удалить все файлы" inside a word. Each action is its own flow item, and the
            // destructive pair is one item, so its rule is never orphaned at a line end.
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.End,
                verticalArrangement = Arrangement.spacedBy(2.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                // Pause all (audit C8) — offered while something is actually downloading;
                // only the Android notification had it before. Its 16dp trailing gap rides
                // on the button so the header has no bare spacer flow item (should Pause all
                // ever end a line, that gap simply trails it).
                if (items.any { it.state == DownloadState.DOWNLOADING }) {
                    SurgeTextButton(
                        text = strings.pauseAll,
                        onClick = viewModel::pauseAll,
                        modifier = Modifier.padding(end = 16.dp),
                    )
                }
                SurgeTextButton(text = strings.clearHistory, onClick = { showClearHistory = true })
                DestructiveAction(text = strings.deleteAllFiles, onClick = { showDeleteAll = true })
            }

            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 340.dp),
                modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (history.isNotEmpty() && active.isNotEmpty()) {
                    item(key = "active-header", span = { GridItemSpan(maxLineSpan) }) {
                        SurgeSectionHeader(
                            title = strings.downloadsActiveHeader,
                            modifier = Modifier.padding(top = 4.dp, start = 4.dp),
                        )
                    }
                }
                items(active, key = { it.request.id }) { item ->
                    GridCard(
                        item = item,
                        viewModel = viewModel,
                        onAddFiles = { pendingAddItem = item },
                        onDeleteFiles = { pendingDeleteItem = item },
                    )
                }
                if (history.isNotEmpty() && active.isNotEmpty()) {
                    item(key = "history-header", span = { GridItemSpan(maxLineSpan) }) {
                        SurgeSectionHeader(
                            title = strings.downloadsHistoryHeader,
                            modifier = Modifier.padding(top = 8.dp, start = 4.dp),
                        )
                    }
                }
                items(history, key = { it.request.id }) { item ->
                    GridCard(
                        item = item,
                        viewModel = viewModel,
                        onAddFiles = { pendingAddItem = item },
                        onDeleteFiles = { pendingDeleteItem = item },
                    )
                }
            }
        }
    }

    pendingDeleteItem?.let { item ->
        SurgeConfirmDialog(
            text = strings.confirmDeleteItemFiles,
            onConfirm = {
                pendingDeleteItem = null
                viewModel.deleteFiles(item)
            },
            onDismiss = { pendingDeleteItem = null },
        )
    }

    pendingAddItem?.let { item ->
        // The button gate (canAddFiles) guarantees a parsed multi-file torrent here.
        TorrentFilesDialog(
            files = viewModel.torrentFiles(item.request.id),
            title = strings.addFilesTitle,
            confirmLabel = strings.addFiles,
            lockedIndices = viewModel.wantedFiles(item.request.id),
            onConfirm = { newFileIndices ->
                pendingAddItem = null
                viewModel.addFiles(item, newFileIndices)
            },
            onDismiss = { pendingAddItem = null },
        )
    }

    // Clear history now confirms like the single-item deletes do (audit C8) — it drops
    // every settled entry at once. Downloaded files stay in the library either way.
    if (showClearHistory) {
        SurgeConfirmDialog(
            text = strings.confirmClearHistory,
            onConfirm = {
                showClearHistory = false
                viewModel.clearCompleted()
            },
            onDismiss = { showClearHistory = false },
            title = strings.clearHistory,
            confirmLabel = strings.clear,
        )
    }

    if (showDeleteAll) {
        SurgeConfirmDialog(
            text = strings.confirmDeleteAllFiles,
            onConfirm = {
                showDeleteAll = false
                viewModel.deleteAllFiles()
            },
            onDismiss = { showDeleteAll = false },
        )
    }
}

/**
 * One grid cell in either section: resolves the chooser gates for [item] and forwards the
 * pending-dialog requests ([onAddFiles] fires only when [canAddFiles] allows it).
 */
@Composable
private fun LazyGridItemScope.GridCard(
    item: DownloadItem,
    viewModel: DownloadsViewModel,
    onAddFiles: () -> Unit,
    onDeleteFiles: () -> Unit,
) {
    val files = viewModel.torrentFiles(item.request.id)
    val wanted = viewModel.wantedFiles(item.request.id)
    DownloadCard(
        item = item,
        onAddFiles = if (canAddFiles(item, files, wanted)) onAddFiles else null,
        onPause = { viewModel.pause(item.request.id) },
        onResume = { viewModel.resume(item.request.id) },
        onCancel = { viewModel.cancel(item.request.id) },
        onRemove = { viewModel.remove(item.request.id) },
        onDeleteFiles = onDeleteFiles,
    )
}

@Composable
private fun DownloadCard(
    item: DownloadItem,
    onAddFiles: (() -> Unit)?,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onRemove: () -> Unit,
    onDeleteFiles: () -> Unit,
) {
    val strings = LocalStrings.current
    val active = item.state in DownloadStates.ACTIVE
    SurgePanel(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
    ) {
        Text(
            text = item.request.title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = item.request.forumName,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp),
        )
        // Chips render once the classification lands (FB): parsed off the main thread via
        // rememberMediaInfo — synchronous on a cache hit, nothing until a miss computes.
        val mediaInfo = rememberMediaInfo(item.request.title, item.request.forumName)
        mediaInfo?.let { MediaFormatChips(it, Modifier.padding(top = 4.dp)) }

        // The bar only renders where progress means something (audit C8): a queued item
        // has transferred nothing yet, and failed/cancelled rounds have no progress at all.
        if (item.state in PROGRESS_STATES) {
            LinearProgressIndicator(
                progress = { progressFraction(item) },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                color = MaterialTheme.colorScheme.primary,
                // The track is the control's boundary — strong control token, not the faint outline.
                trackColor = MaterialTheme.colorScheme.surgeControlBorder,
            )
        }

        Row(
            modifier = Modifier.padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SurgeChip(text = statusText(item.state, strings), color = statusColor(item.state))
            // The actions wrap (audit C7 — the row used to be a single Row that clipped):
            // up to four text actions plus the chip don't fit one 340dp card line with the
            // longer Russian labels, so overflow folds onto a further right-aligned line.
            FlowRow(
                modifier = Modifier.weight(1f).padding(start = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                // Ordinary actions first, destructive (error-tinted) last behind a hairline gap
                // (audit C4) so Cancel/Delete files can't be mis-tapped from the benign cluster.
                if (item.state == DownloadState.DOWNLOADING) {
                    SurgeTextButton(text = strings.pause, onClick = onPause)
                }
                if (item.state == DownloadState.PAUSED) {
                    SurgeTextButton(text = strings.resume, onClick = onResume)
                }
                onAddFiles?.let { addFiles ->
                    SurgeTextButton(
                        text = strings.addFiles,
                        onClick = addFiles,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
                if (item.state in DownloadStates.TERMINAL) {
                    SurgeTextButton(
                        text = strings.remove,
                        onClick = onRemove,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
                if (active) {
                    DestructiveAction(text = strings.cancel, onClick = onCancel, trailing = 16.dp)
                }
                if (item.state == DownloadState.DONE) {
                    DestructiveAction(text = strings.deleteFiles, onClick = onDeleteFiles, trailing = 16.dp)
                }
            }
        }

        val detail = statusLine(item, strings)
        if (detail.isNotEmpty()) {
            Text(
                text = detail,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }

        errorText(item, strings)?.let { error ->
            Text(
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        noteText(item, strings)?.let { note ->
            Text(
                text = note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * The destructive (error-tinted) action and the hairline rule that separates it from the
 * ordinary actions before it (audit C4): ~8dp of air on each side of a 1dp outline rule.
 * Rule and button are ONE flow item, so when a row wraps the rule is never left dangling
 * at a line end without its button. [trailing] widens in rows whose items are spaced apart
 * (the card row's 8dp item spacing plus 16dp keeps the rule centered as before).
 */
@Composable
private fun DestructiveAction(text: String, onClick: () -> Unit, trailing: Dp = 8.dp) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .padding(start = 8.dp, end = trailing)
                .width(1.dp)
                .height(18.dp)
                .background(MaterialTheme.colorScheme.outline),
        )
        SurgeTextButton(text = text, onClick = onClick, tint = MaterialTheme.colorScheme.error)
    }
}

/**
 * Speed + peers are shown while downloading — with a percentage once the total is known
 * and a time-remaining estimate when a real transfer rate exists (audit C8: never invent
 * an estimate, so a stalled 0 B/s download shows no ETA); else just the byte counters.
 */
private fun statusLine(item: DownloadItem, strings: AppStrings): String {
    val parts = mutableListOf<String>()
    if (item.bytesDone > 0 && item.state != DownloadState.DONE) {
        parts += "${SizeParser.formatBytes(item.bytesDone)} / ${SizeParser.formatBytes(item.bytesTotal)}"
        progressPercent(item)?.let { parts += strings.downloadProgress(it) }
    }
    if (item.state == DownloadState.DOWNLOADING) {
        parts += strings.speedPerSecond(SizeParser.formatBytes(item.downloadSpeed)) + " · " +
            strings.peersCount(item.peers)
        etaText(item, strings)?.let { parts += it }
    }
    return parts.joinToString(" · ")
}

/** Percent done when the total is known; null when it is not (no invented numbers). */
private fun progressPercent(item: DownloadItem): Int? =
    if (item.bytesTotal > 0) {
        ((item.bytesDone * 100) / item.bytesTotal).toInt().coerceIn(0, 100)
    } else {
        null
    }

/** Remaining bytes at the current speed, rounded to minutes/hours; null without a rate. */
private fun etaText(item: DownloadItem, strings: AppStrings): String? {
    if (item.downloadSpeed <= 0 || item.bytesTotal <= 0) return null
    val seconds = (item.bytesTotal - item.bytesDone) / item.downloadSpeed
    return when {
        seconds <= 0 -> null
        seconds < 60 -> strings.etaUnderMinute
        seconds < 3600 -> strings.etaMinutes(((seconds + 30) / 60).toInt())
        else -> strings.etaHours(((seconds + 1800) / 3600).toInt())
    }
}

/**
 * Localized finalize note (audit C8): a decoded [FinalizeOutcome.Done] renders through the
 * active language (count pluralized in Russian); destination labels stay verbatim (paths
 * are locale-neutral data). Anything that doesn't decode — legacy persisted history —
 * renders raw, exactly as before.
 */
private fun noteText(item: DownloadItem, strings: AppStrings): String? =
    when (val outcome = FinalizeOutcome.decode(item.outputNote)) {
        is FinalizeOutcome.Done -> buildString {
            append(strings.finalizedFiles(outcome.fileCount, outcome.destinations.joinToString(", ")))
            if (outcome.renamed > 0) append(" " + strings.finalizeRenamed(outcome.renamed))
            if (outcome.skipped.isNotEmpty()) {
                append(" " + strings.finalizeSkipped(outcome.skipped.joinToString()))
            }
        }
        else -> item.outputNote
    }

/**
 * libtorrent torrent errors surface as `"torrent error <code>: <libtorrent message>"` —
 * the one engine failure family with a stable shape, so it renders through a localized
 * prefix (audit C8); the libtorrent text after the code stays raw.
 */
private val TorrentErrorPattern = Regex("^torrent error (\\d+): (.*)$", RegexOption.DOT_MATCHES_ALL)

/**
 * Localized failure line (audit C8): a decoded [FinalizeOutcome.Failed] renders its
 * localized headline with the raw per-file/platform detail; a torrent error renders
 * through the localized code prefix; anything else — deep-plumbing engine/tracker
 * messages, legacy persisted history — keeps the raw message behind the existing
 * localized failure prefix.
 */
private fun errorText(item: DownloadItem, strings: AppStrings): String? {
    val raw = item.error ?: return null
    return when (val outcome = FinalizeOutcome.decode(raw)) {
        is FinalizeOutcome.Failed -> {
            val detail = outcome.detail.takeIf { it.isNotEmpty() }?.joinToString()
            when (outcome.cause) {
                FinalizeOutcome.FailureCause.NO_FILES -> strings.finalizeNoFilesFailed(detail)
                FinalizeOutcome.FailureCause.PLATFORM -> strings.finalizeFailed(detail)
            }
        }
        else -> TorrentErrorPattern.find(raw)?.let { match ->
            strings.torrentErrorCode(match.groupValues[1].toInt(), match.groupValues[2])
        } ?: strings.downloadFailed(raw)
    }
}

private fun progressFraction(item: DownloadItem): Float = when {
    item.state == DownloadState.DONE -> 1f
    item.bytesTotal > 0 -> (item.bytesDone.toFloat() / item.bytesTotal).coerceIn(0f, 1f)
    else -> 0f
}

private fun statusText(state: DownloadState, strings: AppStrings): String = when (state) {
    DownloadState.QUEUED -> strings.stateQueued
    DownloadState.DOWNLOADING -> strings.stateDownloading
    DownloadState.PAUSED -> strings.statePaused
    DownloadState.FINALIZING -> strings.stateFinalizing
    DownloadState.DONE -> strings.stateDone
    DownloadState.FAILED -> strings.stateFailed
    DownloadState.CANCELLED -> strings.stateCancelled
}

@Composable
private fun statusColor(state: DownloadState) = when (state) {
    DownloadState.DOWNLOADING -> MaterialTheme.colorScheme.primary
    DownloadState.PAUSED -> MaterialTheme.colorScheme.onSurfaceVariant
    DownloadState.DONE -> MaterialTheme.colorScheme.tertiary
    DownloadState.FAILED -> MaterialTheme.colorScheme.error
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

/** States where drawing the progress bar means something — not queued/failed/cancelled (audit C8). */
private val PROGRESS_STATES =
    setOf(DownloadState.DOWNLOADING, DownloadState.PAUSED, DownloadState.FINALIZING, DownloadState.DONE)

/** States the "Add files" flow can extend (QUEUED starts fresh; FINALIZING is in flight). */
private val ADDABLE_STATES =
    setOf(DownloadState.DOWNLOADING, DownloadState.PAUSED, DownloadState.DONE)

/**
 * "Add files" availability: a parsed multi-file torrent with something not yet selected.
 * `wanted` empty means every file was selected (engine semantics), and a full explicit
 * selection leaves nothing to add either.
 */
private fun canAddFiles(item: DownloadItem, files: List<TorrentFileInfo>, wanted: Set<Int>): Boolean =
    item.state in ADDABLE_STATES && files.size > 1 && wanted.isNotEmpty() && wanted.size < files.size
