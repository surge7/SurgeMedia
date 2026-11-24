package com.surgemusic.app.ui.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.surgemusic.app.ui.components.SurgeButton
import com.surgemusic.app.ui.components.SurgePanel
import com.surgemusic.app.ui.components.SurgeTextButton
import com.surgemusic.app.ui.components.SurgeTextField
import com.surgemusic.app.ui.components.MediaFormatChips
import com.surgemusic.app.ui.components.SurgeChip
import com.surgemusic.app.ui.components.surgeGlow
import com.surgemusic.app.ui.components.surgePanel
import com.surgemusic.app.ui.strings.LocalStrings
import com.surgemusic.core.downloads.DownloadState
import com.surgemusic.core.downloads.DownloadStates
import com.surgemusic.core.model.MediaKind
import com.surgemusic.core.model.SearchResultRow
import com.surgemusic.core.model.SizeParser
import kotlinx.coroutines.flow.collect

/**
 * Search tab (plan Task 6): query field + results list with "Load more" pagination.
 *
 * - Tapping a row calls [onShowDetails] — the parent (`App`) lifts the row into a details
 *     overlay screen where the user can review the topic and tap "Download".
 * - Auth-expired errors (`needsLogin`) show a "Log in" button calling [onLogin]; `App` renders
 *     the platform `WebViewLoginScreen` over the tab while the login flow is active.
 * - When no session is saved, a "Log in to rutracker" hero offers login before searching.
 * - Pagination (B1): only a fresh search swaps the pane for the full-pane spinner/error —
 *     loading more pages keeps the list composed, showing inline footer progress and an
 *     explicit Retry on failure; the next page also auto-loads when the list end scrolls
 *     into view ([AutoLoadMoreThreshold] rows from the bottom).
 * - Rows render from the view model's [ClassifiedRow]s (B2): the media classification was
 *     computed once at page arrival, off the main thread — nothing re-parses titles during
 *     composition.
 * - The sort bar states its scope (B4): sorting reorders the pages loaded so far only.
 * - Rows marked "In downloads"/"Downloaded" (B5): topics already in the download queue
 *     ([SearchViewModel.downloadStatus]); the query field gets a clear button, the list a
 *     result count, and the meta line a spoken seeds/leechs description.
 * - Pull-to-refresh is not required (plan).
 * - [selectedTopicId] highlights the row currently open in the details pane — the tablet
 *     list-detail layout keeps the list visible beside Details, so the selection must
 *     stay legible (cyan glow border); null (compact/medium overlay mode) highlights nothing.
 * - [requestQueryFocus] (quality pass D5): armed by `App` on each Cmd/Ctrl+K; once this
 *     screen composes the query field takes focus and the flag is consumed through
 *     [onQueryFocusHandled], so re-entering the tab later never re-focuses it.
 */
/** How many rows from the loaded list's end trigger the automatic next-page load (B1). */
private val AutoLoadMoreThreshold = 6

@Composable
fun SearchScreen(
    viewModel: SearchViewModel,
    loggedIn: Boolean,
    modifier: Modifier = Modifier,
    selectedTopicId: Long? = null,
    onShowDetails: (SearchResultRow) -> Unit = {},
    onLogin: () -> Unit = {},
    requestQueryFocus: Boolean = false,
    onQueryFocusHandled: () -> Unit = {},
) {
    val query by viewModel.query.collectAsState()
    val results by viewModel.results.collectAsState()
    val sort by viewModel.sort.collectAsState()
    val filterFormat by viewModel.formatFilter.collectAsState()
    val filterQuality by viewModel.audioQualityFilter.collectAsState()
    val sorted by viewModel.visibleResults.collectAsState()
    val downloadStatus by viewModel.downloadStatus.collectAsState()
    val uiState by viewModel.uiState.collectAsState()
    val loadMoreState by viewModel.loadMoreState.collectAsState()
    val strings = LocalStrings.current

    // Focus-search (quality pass D5): `App` arms [requestQueryFocus] on each Cmd/Ctrl+K —
    // possibly while the shell is still switching to this tab, so the field may not exist
    // yet — and the request therefore waits for this effect (running right after
    // composition) to land. The effect keys on the flag, never the tick itself: a
    // StateFlow replays its last value on every recomposition. Consuming the flag through
    // [onQueryFocusHandled] keeps a later return to the tab from re-focusing the field.
    val queryFocusRequester = remember { FocusRequester() }
    LaunchedEffect(requestQueryFocus) {
        if (requestQueryFocus) {
            queryFocusRequester.requestFocus()
            onQueryFocusHandled()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        if (!loggedIn) LoginHero(onLogin = onLogin)

        Row(verticalAlignment = Alignment.CenterVertically) {
            SurgeTextField(
                value = query,
                onValueChange = viewModel::onQueryChange,
                label = strings.searchFieldLabel,
                modifier = Modifier.focusRequester(queryFocusRequester).weight(1f),
                singleLine = true,
                imeAction = ImeAction.Search,
                keyboardActions = KeyboardActions(
                    onSearch = { if (query.isNotBlank()) viewModel.search() },
                ),
            )
            // B5: clear the query field without going through the keyboard.
            if (query.isNotEmpty()) {
                IconButton(onClick = { viewModel.onQueryChange("") }) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = strings.clearQuery,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            SurgeButton(
                text = strings.searchButton,
                onClick = viewModel::search,
                enabled = query.isNotBlank() && uiState !is SearchUiState.Loading,
            )
        }

        if (uiState is SearchUiState.Ready && results.isNotEmpty()) {
            FilterBar(
                currentFormat = filterFormat,
                currentQuality = filterQuality,
                onFormat = viewModel::setFilterFormat,
                onQuality = viewModel::setFilterAudioQuality,
                modifier = Modifier.padding(top = 8.dp),
            )
            SortBar(
                current = sort,
                onSelect = viewModel::setSort,
                modifier = Modifier.padding(top = 8.dp),
            )
            // B4 (owner decision: sorting stays client-side): say what it covers — only the
            // pages loaded so far, newest pages included as they arrive.
            Text(
                text = strings.sortScopeHint,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            // B5: result count — how many rows are shown (and of how many loaded, when a
            // filter is active; the all-hidden case gets its own state below).
            if (sorted.isNotEmpty()) {
                val countText = if (filterFormat != null || filterQuality != null) {
                    strings.resultCountFiltered(sorted.size, results.size)
                } else {
                    strings.resultCount(sorted.size)
                }
                Text(
                    text = countText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }

        when (val state = uiState) {
            SearchUiState.Idle -> Hint(strings.searchIdleHint)
            // Full-pane progress/error are for a fresh search only; load-more keeps the list
            // composed and reports through [loadMoreState] in the inline footer (B1).
            SearchUiState.Loading -> CircularProgressIndicator(Modifier.padding(top = 16.dp))
            is SearchUiState.Error -> ErrorBanner(state, onRetry = viewModel::retry, onLogin = onLogin)
            is SearchUiState.Ready -> {
                if (results.isEmpty()) {
                    Hint(strings.noResults(query))
                } else if (sorted.isEmpty()) {
                    // B3: the filter hides every loaded result — say so (with the visible
                    // count) and offer a way out instead of a lone "Load more" button.
                    FilteredOutState(
                        loadedCount = results.size,
                        hasMore = state.hasMore,
                        status = loadMoreState,
                        onClearFilter = { viewModel.setFilterFormat(null) },
                        onLoadMore = viewModel::loadMore,
                        onRetry = viewModel::retry,
                        onLogin = onLogin,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                } else {
                    // Kept composed across load-more (uiState stays Ready), so rows and the
                    // scroll position survive each page.
                    val listState = rememberLazyListState()
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .padding(top = 8.dp)
                            .weight(1f)
                            .imePadding(),
                    ) {
                        items(sorted, key = { it.row.topicId }) { classified ->
                            ResultRowItem(
                                item = classified,
                                selected = classified.row.topicId == selectedTopicId,
                                downloadState = downloadStatus[classified.row.topicId],
                                onShowDetails = onShowDetails,
                            )
                        }
                        if (state.hasMore) {
                            item(key = "load-more-footer") {
                                LoadMoreFooter(
                                    status = loadMoreState,
                                    onLoadMore = viewModel::loadMore,
                                    onRetry = viewModel::retry,
                                    onLogin = onLogin,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 8.dp),
                                )
                            }
                        }
                    }
                    AutoLoadMoreEffect(
                        listState = listState,
                        visibleCount = sorted.size,
                        hasMore = state.hasMore,
                        status = loadMoreState,
                        onLoadMore = viewModel::loadMore,
                    )
                }
            }
        }
    }
}

@Composable
private fun LoginHero(onLogin: () -> Unit) {
    val strings = LocalStrings.current
    SurgePanel(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp),
    ) {
        Text(
            text = strings.loginHeroTitle,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            strings.loginHeroBody,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
        SurgeButton(
            text = strings.logIn,
            onClick = onLogin,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text = text,
        modifier = Modifier.padding(top = 16.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun ResultRowItem(
    item: ClassifiedRow,
    selected: Boolean,
    downloadState: DownloadState?,
    onShowDetails: (SearchResultRow) -> Unit,
) {
    val row = item.row
    val strings = LocalStrings.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .surgePanel()
            // Selected (details pane open): cyan neon edge replaces the resting grid border.
            .then(
                if (selected) {
                    Modifier.surgeGlow(color = MaterialTheme.colorScheme.primary, alpha = 0.8f)
                } else {
                    Modifier
                },
            )
            .clickable { onShowDetails(row) }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = row.title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val size = SizeParser.formatBytes(row.sizeBytes)
            Text(
                text = "${row.forumName} · $size · ↑${row.seeds} ↓${row.leechs} · ${row.dateText}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // B5: the bare ↑/↓ arrows are not meaningful to screen readers — speak the
                // whole meta line with the seed/leech counts spelled out.
                modifier = Modifier.semantics {
                    contentDescription = strings.rowMetaDescription(
                        row.forumName, size, row.seeds, row.leechs, row.dateText,
                    )
                },
            )
            val mark = queueMark(downloadState)
            if (item.info.kind != MediaKind.UNKNOWN || mark != null) {
                Row(
                    modifier = Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MediaFormatChips(item.info) // classification from page arrival — no re-parse (B2)
                    mark?.let { (text, color) -> SurgeChip(text = text, color = color) }
                }
            }
        }
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
    }
}

/**
 * B5 row mark for a topic's queue state: "Downloaded" (tertiary, matching the Downloads
 * tab's DONE chip) once finished, "In downloads" (primary) while queued/paused/running;
 * null for not-queued, failed and cancelled topics — nothing to announce there.
 *
 * The "in downloads" set is [DownloadStates.FGS] verbatim: the UI chip set coincides with
 * the foreground-service lifecycle set (ACTIVE + FINALIZING — the states the service must
 * stay up for), so the core set is reused instead of restating its members here.
 */
@Composable
private fun queueMark(state: DownloadState?): Pair<String, Color>? {
    val strings = LocalStrings.current
    return when (state) {
        DownloadState.DONE -> strings.alreadyDownloaded to MaterialTheme.colorScheme.tertiary
        in DownloadStates.FGS -> strings.inDownloads to MaterialTheme.colorScheme.primary
        else -> null
    }
}

@Composable
private fun ErrorBanner(state: SearchUiState.Error, onRetry: () -> Unit, onLogin: () -> Unit) {
    val strings = LocalStrings.current
    Row(
        modifier = Modifier.padding(top = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Warning,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
        )
        Text(
            text = strings.searchFailed(state.message),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp),
        )
        SurgeTextButton(text = strings.actionRetry, onClick = onRetry)
        if (state.needsLogin) {
            SurgeTextButton(
                text = strings.logIn,
                onClick = onLogin,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

/**
 * Inline pagination footer (B1): the "Load more" button at rest, a small spinner while the
 * next page is in flight, or the failure with an explicit Retry — the loaded list itself
 * never leaves the screen. Auth-expired failures mirror [ErrorBanner]'s "Log in" escape.
 */
@Composable
private fun LoadMoreFooter(
    status: LoadMoreState,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onLogin: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalStrings.current
    when {
        status.inFlight -> Row(
            modifier = modifier,
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(Modifier.size(20.dp))
            Text(
                text = strings.loadingMore,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        status.error != null -> Row(
            modifier = modifier,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
            )
            Text(
                text = strings.loadMoreFailed(status.error.message),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp),
            )
            SurgeTextButton(text = strings.actionRetry, onClick = onRetry)
            if (status.error.needsLogin) {
                SurgeTextButton(
                    text = strings.logIn,
                    onClick = onLogin,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
        else -> SurgeButton(text = strings.loadMore, onClick = onLoadMore, modifier = modifier)
    }
}

/**
 * The format/quality filter hides every loaded result (B3): states that none of the loaded
 * pages matches and how many of the loaded results are visible (0), then offers to clear
 * the filter or load more pages — with the same inline progress/retry as the list footer.
 */
@Composable
private fun FilteredOutState(
    loadedCount: Int,
    hasMore: Boolean,
    status: LoadMoreState,
    onClearFilter: () -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onLogin: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalStrings.current
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = strings.filterHidesAll(loadedCount),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SurgeButton(
            text = strings.clearFilter,
            onClick = onClearFilter,
            modifier = Modifier.padding(top = 8.dp),
        )
        if (hasMore || status.inFlight || status.error != null) {
            LoadMoreFooter(
                status = status,
                onLoadMore = onLoadMore,
                onRetry = onRetry,
                onLogin = onLogin,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
            )
        }
    }
}

/**
 * Auto-loads the next page once the end of the loaded list scrolls into view (B1) — the
 * footer button stays for short lists and the explicit Retry for failures: the effect
 * stands down while a page is in flight or after a failure, so retrying stays a user
 * action. Duplicate triggers are harmless ([SearchViewModel.loadMore] ignores them).
 */
@Composable
private fun AutoLoadMoreEffect(
    listState: LazyListState,
    visibleCount: Int,
    hasMore: Boolean,
    status: LoadMoreState,
    onLoadMore: () -> Unit,
) {
    LaunchedEffect(listState, visibleCount, hasMore, status) {
        if (!hasMore || visibleCount == 0 || status.inFlight || status.error != null) return@LaunchedEffect
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .collect { lastVisible ->
                if (lastVisible >= 0 && lastVisible >= visibleCount - AutoLoadMoreThreshold) {
                    onLoadMore()
                }
            }
    }
}
