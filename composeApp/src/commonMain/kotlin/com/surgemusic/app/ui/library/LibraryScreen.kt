package com.surgemusic.app.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.surgemusic.app.downloads.DownloadedRelease
import com.surgemusic.app.downloads.LibraryKind
import com.surgemusic.app.ui.components.SurgeChip
import com.surgemusic.app.ui.components.SurgeConfirmDialog
import com.surgemusic.app.ui.components.SurgePanel
import com.surgemusic.app.ui.components.SurgeResultBanner
import com.surgemusic.app.ui.components.SurgeSectionHeader
import com.surgemusic.app.ui.components.SurgeTextButton
import com.surgemusic.app.ui.strings.AppStrings
import com.surgemusic.app.ui.strings.LocalStrings
import com.surgemusic.core.model.SizeParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Centered content cap for wide windows — beyond this the list just widens margins. */
private val MaxContentWidth = 1080.dp

/** No-op refresh tick for callers without the DONE observer (tests, previews). */
private val NoRefreshTick: StateFlow<Int> = MutableStateFlow(0)

/**
 * Downloaded tab — the always-available control surface for finished downloads: one card
 * per finalized release (title, library location, kind chip, file count, total size),
 * with per-release Delete (behind a confirmation) and a header Delete all. The list is
 * read from the device libraries on every entry, so it survives restarts, reinstalls and
 * an emptied transfer history. Empty state distinguishes "still checking" from "nothing
 * downloaded yet".
 *
 * [refreshTick] is the live refresh (quality pass D7c): App observes the download queue
 * while this tab is visible and bumps the tick once per download newly landing in DONE —
 * the list re-reads without a manual Refresh or a tab switch. (Concurrent refreshes are
 * already collapsed by [LibraryViewModel.refresh]'s in-flight guard.)
 */
@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel,
    modifier: Modifier = Modifier,
    refreshTick: StateFlow<Int> = NoRefreshTick,
) {
    LaunchedEffect(Unit) { viewModel.refresh() }
    LaunchedEffect(refreshTick) { refreshTick.collect { viewModel.refresh() } }

    val releases by viewModel.releases.collectAsState()
    val loading by viewModel.loading.collectAsState()
    val message by viewModel.message.collectAsState()
    var pendingDelete by remember { mutableStateOf<DownloadedRelease?>(null) }
    var showDeleteAll by remember { mutableStateOf(false) }
    val strings = LocalStrings.current

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(modifier = Modifier.fillMaxSize().widthIn(max = MaxContentWidth)) {
            message?.let { msg ->
                SurgeResultBanner(
                    text = when (msg) {
                        is LibraryMessage.DeletedFiles -> strings.deletedFiles(msg.count)
                        is LibraryMessage.DeletedRelease -> strings.deletedFilesFor(msg.count, msg.title)
                is LibraryMessage.DeleteFailed -> strings.deleteFailed(msg.detail)
                is LibraryMessage.RefreshFailed -> strings.libraryReadFailed(msg.detail)
                is LibraryMessage.OpenFolderFailed -> strings.openFolderFailed(msg.detail)
            },
                    onDismiss = viewModel::consumeMessage,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SurgeSectionHeader(strings.libraryHeader, modifier = Modifier.padding(end = 8.dp))
                Spacer(Modifier.weight(1f))
                SurgeTextButton(text = strings.refresh, onClick = viewModel::refresh)
                SurgeTextButton(
                    text = strings.deleteAll,
                    onClick = { showDeleteAll = true },
                    tint = MaterialTheme.colorScheme.error,
                    enabled = releases.isNotEmpty(),
                    modifier = Modifier.padding(start = 16.dp),
                )
            }

            when {
                loading && releases.isEmpty() -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }

                releases.isEmpty() -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    SurgePanel(modifier = Modifier.padding(24.dp)) {
                        Column(
                            modifier = Modifier.padding(8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.VideoLibrary,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(48.dp),
                            )
                            Text(
                                text = strings.emptyLibrary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(top = 12.dp),
                            )
                        }
                    }
                }

                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(releases, key = { "${it.rootId}:${it.title}" }) { release ->
                        ReleaseCard(
                            release = release,
                            onOpenFolder = { viewModel.open(release) },
                            onDelete = { pendingDelete = release },
                        )
                    }
                }
            }
        }
    }

    pendingDelete?.let { release ->
        SurgeConfirmDialog(
            text = strings.confirmDeleteRelease(
                title = release.title,
                files = release.filesCount,
                size = SizeParser.formatBytes(release.totalBytes),
            ),
            onConfirm = {
                pendingDelete = null
                viewModel.delete(release)
            },
            onDismiss = { pendingDelete = null },
        )
    }

    if (showDeleteAll) {
        SurgeConfirmDialog(
            text = strings.confirmDeleteAllLibrary,
            onConfirm = {
                showDeleteAll = false
                viewModel.deleteAll()
            },
            onDismiss = { showDeleteAll = false },
        )
    }
}

/**
 * Localized display name for a library kind/location label. The raw values are platform
 * data keys matched through [LibraryKind] (audit C10: the screen used to compare them
 * with string equality directly); anything unrecognized (e.g. "Pictures", desktop paths)
 * shows as-is.
 */
private fun libraryKindDisplay(label: String, strings: AppStrings): String =
    when (LibraryKind.fromLabel(label)) {
        LibraryKind.MUSIC -> strings.libraryMusic
        LibraryKind.MOVIES -> strings.libraryMovies
        LibraryKind.OTHER -> label
    }

/** Card for one finalized release: title, kind chip, location · files · size, Open folder / Delete. */
@Composable
private fun ReleaseCard(
    release: DownloadedRelease,
    onOpenFolder: () -> Unit,
    onDelete: () -> Unit,
) {
    val strings = LocalStrings.current
    SurgePanel(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
    ) {
        Text(
            text = release.title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            modifier = Modifier.padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SurgeChip(
                text = libraryKindDisplay(release.kindLabel, strings),
                color = kindColor(LibraryKind.fromLabel(release.kindLabel)),
            )
            Text(
                text = "${libraryKindDisplay(release.locationLabel, strings)} · " +
                    "${strings.fileCount(release.filesCount)} · " +
                    SizeParser.formatBytes(release.totalBytes),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        Row(modifier = Modifier.padding(top = 8.dp)) {
            Spacer(Modifier.weight(1f))
            SurgeTextButton(
                text = strings.openFolder,
                onClick = onOpenFolder,
            )
            SurgeTextButton(
                text = strings.delete,
                onClick = onDelete,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(start = 16.dp),
            )
        }
    }
}

/** Same kind→accent mapping as MediaFormatChips: audio=primary, video=tertiary, other=secondary. */
@Composable
private fun kindColor(kind: LibraryKind) = when (kind) {
    LibraryKind.MUSIC -> MaterialTheme.colorScheme.primary
    LibraryKind.MOVIES -> MaterialTheme.colorScheme.tertiary
    LibraryKind.OTHER -> MaterialTheme.colorScheme.secondary
}
