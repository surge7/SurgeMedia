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
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.surgemusic.app.ui.components.SurgeButton
import com.surgemusic.app.ui.components.SurgePanel
import com.surgemusic.app.ui.components.SurgeTextButton
import com.surgemusic.app.ui.components.SurgeTextField
import com.surgemusic.app.ui.components.MediaFormatChips
import com.surgemusic.app.ui.components.surgeGlow
import com.surgemusic.app.ui.components.surgePanel
import com.surgemusic.app.ui.strings.LocalStrings
import com.surgemusic.core.model.MediaInfo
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
 * - Pull-to-refresh is not required (plan).
 * - [selectedTopicId] highlights the row currently open in the details pane — the tablet
 *     list-detail layout keeps the list visible beside Details, so the selection must
 *     stay legible (cyan glow border); null (compact/medium overlay mode) highlights nothing.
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
) {
    val query by viewModel.query.collectAsState()
    val results by viewModel.results.collectAsState()
    val sort by viewModel.sort.collectAsState()
    val filterFormat by viewModel.formatFilter.collectAsState()
    val filterQuality by viewModel.audioQualityFilter.collectAsState()
    val sorted by viewModel.visibleResults.collectAsState()
    val uiState by viewModel.uiState.collectAsState()
    val loadMoreState by viewModel.loadMoreState.collectAsState()
    val strings = LocalStrings.current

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
                modifier = Modifier.weight(1f),
                singleLine = true,
                imeAction = ImeAction.Search,
                keyboardActions = KeyboardActions(
                    onSearch = { if (query.isNotBlank()) viewModel.search() },
                ),
            )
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
                        items(sorted, key = { it.topicId }) { row ->
                            ResultRowItem(
                                row = row,
                                selected = row.topicId == selectedTopicId,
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
    row: SearchResultRow,
    selected: Boolean,
    onShowDetails: (SearchResultRow) -> Unit,
) {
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
            Text(
                text = "${row.forumName} · ${SizeParser.formatBytes(row.sizeBytes)} · " +
                    "↑${row.seeds} ↓${row.leechs} · ${row.dateText}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val mediaInfo = remember(row.topicId) { MediaInfo.fromTitle(row.title, row.forumName) }
            MediaFormatChips(mediaInfo, Modifier.padding(top = 4.dp))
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
