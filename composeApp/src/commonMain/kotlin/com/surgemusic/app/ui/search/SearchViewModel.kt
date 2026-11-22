package com.surgemusic.app.ui.search

import com.surgemusic.core.model.MediaInfo
import com.surgemusic.core.model.MediaKind
import com.surgemusic.core.model.SearchResultPage
import com.surgemusic.core.model.SearchResultRow
import com.surgemusic.core.tracker.TrackerError
import com.surgemusic.core.tracker.TrackerErrorKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Search screen state machine (plan Task 6). [Loading]/[Error] cover the *first* search of a
 * query only — while more pages load the state stays [Ready] and the outcome travels in
 * [SearchViewModel.loadMoreState] so the loaded list never leaves the screen (B1).
 */
sealed interface SearchUiState {
    data object Idle : SearchUiState
    data object Loading : SearchUiState
    data class Ready(val hasMore: Boolean) : SearchUiState
    data class Error(val message: String, val needsLogin: Boolean) : SearchUiState
}

/**
 * Inline "load more" progress, kept beside [SearchUiState.Ready] (B1): while a page is in
 * flight [inFlight] drives the footer spinner; a failure lands in [error] for the footer's
 * inline retry instead of replacing the whole list with the error banner.
 */
data class LoadMoreState(
    val inFlight: Boolean = false,
    val error: LoadMoreError? = null,
)

/** A failed load-more, mirroring [SearchUiState.Error]'s fields for the inline footer. */
data class LoadMoreError(val message: String, val needsLogin: Boolean)

/** Client-side sort modes for loaded search results (no server-side `o=`/`s=` params); labels live in the UI. */
enum class SearchSort { RELEVANCE, SEEDS, SIZE, DATE, TITLE }

/** Audio-quality filter arm; only meaningful when the format filter is [MediaKind.AUDIO]. */
enum class AudioQuality { LOSSLESS, LOSSY }

/** 3-letter month abbreviations (Russian first, Latin aliases) → month number; matched lowercased. */
private val MONTHS: Map<String, Int> = buildMap {
    listOf("Янв", "Фев", "Мар", "Апр", "Май", "Июн", "Июл", "Авг", "Сен", "Окт", "Ноя", "Дек")
        .forEachIndexed { i, m -> put(m.lowercase(), i + 1) }
    listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
        .forEachIndexed { i, m -> put(m.lowercase(), i + 1) }
}

/**
 * Pure commonMain date key for rutracker's `dateText` column (`d-MMM-yy`, Russian 3-letter
 * months like `2-Окт-26`; Latin `Jan`..`Dec` accepted case-insensitively; 2-digit year → 20yy).
 * Returns a comparable `y*10000 + m*100 + d` Long, with `Сегодня`/`Вчера` pinned above every
 * real date, or `null` when nothing parses (callers sink those rows to the bottom).
 */
internal fun parseRutrackerDate(text: String): Long? {
    val t = text.trim()
    return when (t.lowercase()) {
        "сегодня" -> Long.MAX_VALUE
        "вчера" -> Long.MAX_VALUE - 1
        else -> {
            val parts = t.split("-")
            if (parts.size != 3) return null
            val day = parts[0].toIntOrNull() ?: return null
            val month = MONTHS[parts[1].lowercase()] ?: return null
            val rawYear = parts[2].toIntOrNull() ?: return null
            if (day !in 1..31 || rawYear < 0) return null
            val year = if (rawYear < 100) 2000 + rawYear else rawYear
            year * 10_000L + month * 100L + day
        }
    }
}

/**
 * Search view model: query, accumulated results and the [SearchUiState] machine.
 *
 * The search function is constructor-injected (`(query, start) -> Result<SearchResultPage>`)
 * so tests run against a fake (plan Task 6 Step 1); production wires
 * `RutrackerClient.search`. Launched on `Dispatchers.Main` — tests override it via
 * `Dispatchers.setMain`. Plain class with `StateFlow`s, no lifecycle-viewmodel dependency.
 *
 * Pagination: rutracker's `start=` offset grows by the returned row count; a page that
 * comes back empty means there is nothing more (`Ready(hasMore = rows.isNotEmpty())`).
 * Loading more pages never leaves [SearchUiState.Ready] — [loadMoreState] carries the
 * inline footer progress/failure instead (B1). `retry()` re-runs the last attempted
 * operation (first search or load-more).
 */
class SearchViewModel(
    query: String = "",
    private val searchFn: suspend (query: String, start: Int) -> Result<SearchResultPage>,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val _query = MutableStateFlow(query)
    val query: StateFlow<String> = _query.asStateFlow()

    private val _results = MutableStateFlow<List<SearchResultRow>>(emptyList())
    val results: StateFlow<List<SearchResultRow>> = _results.asStateFlow()

    private val _sort = MutableStateFlow(SearchSort.RELEVANCE)
    val sort: StateFlow<SearchSort> = _sort.asStateFlow()

    /** `null` = show every format (the All chip). */
    private val _filterFormat = MutableStateFlow<MediaKind?>(null)
    val formatFilter: StateFlow<MediaKind?> = _filterFormat.asStateFlow()

    /** `null` = any audio quality (the Any chip). Only surfaced when the format filter is AUDIO. */
    private val _filterAudioQuality = MutableStateFlow<AudioQuality?>(null)
    val audioQualityFilter: StateFlow<AudioQuality?> = _filterAudioQuality.asStateFlow()

    /**
     * [results] filtered client-side by the current format/quality filters, then sorted by
     * the current [SearchSort]; [results] itself stays in raw tracker (relevance) order as
     * pages append. RELEVANCE keeps that original order because `sortedWith` is stable and
     * its comparator reports all rows equal. No re-fetches — same client-side trade-off as
     * the sort.
     */
    val visibleResults: StateFlow<List<SearchResultRow>> =
        combine(results, _sort, _filterFormat, _filterAudioQuality) { rows, sort, format, audio ->
            rows
                .filter { matchesFilter(it, format, audio) }
                .sortedWith(comparatorFor(sort))
        }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    /**
     * [results] re-sorted client-side by the current [SearchSort]; [results] itself stays in
     * raw tracker (relevance) order as pages append. RELEVANCE keeps that original order
     * because `sortedWith` is stable and its comparator reports all rows equal.
     */
    val sortedResults: StateFlow<List<SearchResultRow>> =
        combine(results, _sort) { rows, sort -> rows.sortedWith(comparatorFor(sort)) }
            .stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val _uiState = MutableStateFlow<SearchUiState>(SearchUiState.Idle)
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    /** Load-more progress shown inline in the list footer; reset by a fresh search. */
    private val _loadMoreState = MutableStateFlow(LoadMoreState())
    val loadMoreState: StateFlow<LoadMoreState> = _loadMoreState.asStateFlow()

    /** Start offset for the next loadMore; grows with each successful page. */
    private var nextStart: Int = 0

    /**
     * The query the current/last search actually ran against. Pagination and retry stay
     * pinned to it, so editing the field text without pressing Search again never makes
     * load-more fetch pages of a foreign query.
     */
    private var currentSearchQuery: String = ""

    /** In-flight fetch (search or load-more); a new search cancels it so stale results never land. */
    private var searchJob: Job? = null

    private enum class Pending { NONE, SEARCH, LOAD_MORE }

    private var pending: Pending = Pending.NONE

    fun onQueryChange(value: String) {
        _query.value = value
    }

    /** Switch the client-side sort; [visibleResults] recomputes over already-loaded pages, no re-fetch. */
    fun setSort(s: SearchSort) {
        _sort.value = s
    }

    /**
     * Set the format filter (`null` = All). Leaving AUDIO clears the audio-quality arm so a
     * stale Lossless/Lossy pick never silently re-applies when Audio is re-selected.
     */
    fun setFilterFormat(kind: MediaKind?) {
        _filterFormat.value = kind
        if (kind != MediaKind.AUDIO) _filterAudioQuality.value = null
    }

    /** Set the audio-quality filter arm (`null` = Any). */
    fun setFilterAudioQuality(quality: AudioQuality?) {
        _filterAudioQuality.value = quality
    }

    fun search() {
        val q = _query.value.trim()
        if (q.isEmpty()) return
        currentSearchQuery = q
        startSearch(q)
    }

    private fun startSearch(q: String) {
        // Cancel-and-restart: a search started mid-flight (IME Search re-press) must not
        // leave the stale query's completion free to overwrite the fresh one's results.
        searchJob?.cancel()
        pending = Pending.SEARCH
        _loadMoreState.value = LoadMoreState() // a fresh search retires any inline load-more progress/error
        _uiState.value = SearchUiState.Loading
        searchJob = scope.launch {
            searchFn(q, 0).fold(
                onSuccess = { page ->
                    _results.value = page.rows
                    nextStart = page.start + page.rows.size
                    _uiState.value = SearchUiState.Ready(hasMore = page.rows.isNotEmpty())
                },
                onFailure = { e -> _uiState.value = e.toErrorState() },
            )
        }
    }

    fun loadMore() = loadMoreInternal(force = false)

    fun retry() {
        when (pending) {
            Pending.SEARCH -> if (currentSearchQuery.isNotEmpty()) startSearch(currentSearchQuery)
            Pending.LOAD_MORE -> loadMoreInternal(force = true) // bypass the Ready-only guard after a failure
            Pending.NONE -> Unit
        }
    }

    /**
     * Fetch the next page without disturbing the loaded list (B1): the UI state stays
     * [SearchUiState.Ready] — in-flight progress and failures surface through
     * [loadMoreState] in the list footer, so results and scroll position survive.
     */
    private fun loadMoreInternal(force: Boolean) {
        val state = _uiState.value
        if (state is SearchUiState.Loading) return
        if (_loadMoreState.value.inFlight) return
        if (!force) {
            val ready = state as? SearchUiState.Ready ?: return
            if (!ready.hasMore) return
        }
        val q = currentSearchQuery
        if (q.isEmpty()) return
        pending = Pending.LOAD_MORE
        _loadMoreState.value = LoadMoreState(inFlight = true)
        searchJob = scope.launch {
            searchFn(q, nextStart).fold(
                onSuccess = { page ->
                    // Pages occasionally re-serve rows already loaded; LazyColumn keys rows by
                    // topicId, so a duplicate would crash recomposition — append only unseen ones.
                    val known = _results.value.mapTo(mutableSetOf()) { it.topicId }
                    _results.value = _results.value + page.rows.filter { it.topicId !in known }
                    nextStart = page.start + page.rows.size
                    _uiState.value = SearchUiState.Ready(hasMore = page.rows.isNotEmpty())
                    _loadMoreState.value = LoadMoreState()
                },
                onFailure = { e ->
                    // Keep the results on screen: record the failure for the inline footer
                    // instead of swapping the whole list for the error banner.
                    _loadMoreState.value = LoadMoreState(
                        inFlight = false,
                        error = LoadMoreError(
                            message = e.message ?: "search failed",
                            needsLogin = e.isAuthError(),
                        ),
                    )
                },
            )
        }
    }

    /** Auth-expired sessions (spec §4) surface as a login prompt; everything else is a plain error. */
    private fun Throwable.toErrorState(): SearchUiState.Error {
        return SearchUiState.Error(message = message ?: "search failed", needsLogin = isAuthError())
    }

    private fun Throwable.isAuthError(): Boolean =
        this is TrackerError && kind == TrackerErrorKind.AUTH

    /** Stable comparators; equal keys fall back to [SearchResultRow.topicId] ascending. */
    private fun comparatorFor(sort: SearchSort): Comparator<SearchResultRow> = when (sort) {
        // All-equal comparator: `sortedWith` is stable, so the tracker (relevance) order survives.
        SearchSort.RELEVANCE -> Comparator { _, _ -> 0 }
        SearchSort.SEEDS -> compareByDescending<SearchResultRow> { it.seeds }.thenBy { it.topicId }
        SearchSort.SIZE -> compareByDescending<SearchResultRow> { it.sizeBytes }.thenBy { it.topicId }
        SearchSort.DATE -> compareByDescending<SearchResultRow> { parseRutrackerDate(it.dateText) ?: Long.MIN_VALUE }
            .thenBy { it.topicId }
        SearchSort.TITLE -> compareBy<SearchResultRow> { it.title.lowercase() }.thenBy { it.topicId }
    }

    /**
     * Client-side row predicate: [MediaInfo.fromTitle] classifies each row (the same
     * classification the row chips display), format compares [MediaKind]s, quality applies
     * to audio rows only — unclassifiable audio (`MediaInfo.lossless == null`) stays visible
     * rather than silently vanishing under a quality filter.
     */
    private fun matchesFilter(row: SearchResultRow, format: MediaKind?, audio: AudioQuality?): Boolean {
        if (format == null && audio == null) return true
        val info = MediaInfo.fromTitle(row.title, row.forumName)
        if (format != null && info.kind != format) return false
        if (audio != null) {
            if (info.kind != MediaKind.AUDIO) return false
            val lossless = info.lossless ?: return true
            return lossless == (audio == AudioQuality.LOSSLESS)
        }
        return true
    }
}
