package com.surgemusic.app.ui.search

import com.surgemusic.core.downloads.DownloadItem
import com.surgemusic.core.downloads.DownloadState
import com.surgemusic.core.model.MediaInfo
import com.surgemusic.core.model.MediaKind
import com.surgemusic.core.model.SearchResultPage
import com.surgemusic.core.model.SearchResultRow
import com.surgemusic.core.tracker.TrackerError
import com.surgemusic.core.tracker.TrackerErrorKind
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

/**
 * rutracker's tracker.php serves 50 topics per page and rejects any other `start` step with
 * an error page instead of results — verified 2026-11-28 against rutracker.org:
 * start=2/25 → "Ошибочный запрос: недопустимый start" (40-byte error body), start=50/100 →
 * OK. Pagination must step the offset by this size and treat a page with fewer rows than
 * this as the last one (a further request would overshoot into the error page).
 */
private const val RUTRACKER_PAGE_SIZE = 50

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
 * One loaded row plus everything derived from it, computed exactly once when the row's
 * page arrives (B2): the media classification [info] (shared by the format/quality filter
 * and the row chips), its audio-quality bit [lossless], and the sort keys [dateKey] /
 * [titleKey]. Before B2 the filter re-ran `MediaInfo.fromTitle` (~50 regex scans) per row
 * on every change and the sort comparators re-parsed dates / re-lowercased titles inside
 * the comparator — all recomputed work on the main thread. Raw `SearchResultRow`s stay
 * byte-identical in [SearchViewModel.results] (tracker order).
 */
data class ClassifiedRow(
    val row: SearchResultRow,
    val info: MediaInfo,
    val lossless: Boolean?,
    val dateKey: Long?,
    val titleKey: String,
)

/**
 * Search view model: query, accumulated results and the [SearchUiState] machine.
 *
 * The search function is constructor-injected (`(query, start) -> Result<SearchResultPage>`)
 * so tests run against a fake (plan Task 6 Step 1); production wires
 * `RutrackerClient.search`. Plain class with `StateFlow`s, no lifecycle-viewmodel dependency.
 *
 * Pagination: rutracker's `start=` offset grows by the fixed page size
 * ([RUTRACKER_PAGE_SIZE] = 50 — rutracker rejects any other step with a
 * "Ошибочный запрос: недопустимый start" error page); a page with fewer than 50 rows is
 * the last page (no further request, no overshoot), an empty page confirms nothing more.
 * Loading more pages never leaves [SearchUiState.Ready] — [loadMoreState] carries the
 * inline footer progress/failure instead (B1). `retry()` re-runs the last attempted
 * operation (first search or load-more).
 *
 * Row classification pipeline (B2): each page is classified into [ClassifiedRow]s once,
 * off the main thread ([classifyDispatcher]) — [results] projects the raw rows back out,
 * [visibleResults] filters/sorts the classified rows using the precomputed keys.
 * [downloads] (production: the download queue's `items`) feeds [downloadStatus] so rows
 * can show an already-queued/downloaded mark (B5).
 */
class SearchViewModel(
    query: String = "",
    private val searchFn: suspend (query: String, start: Int) -> Result<SearchResultPage>,
    private val classifyDispatcher: CoroutineDispatcher = Dispatchers.Default,
    downloads: StateFlow<List<DownloadItem>>? = null,
    // Dispatchers.Main by default; tests inject a test dispatcher (the compose-desktop
    // test classpath ships a competing Dispatchers.Main factory, so setMain is unreliable).
    mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
) {
    private val scope = CoroutineScope(SupervisorJob() + mainDispatcher)

    private val _query = MutableStateFlow(query)
    val query: StateFlow<String> = _query.asStateFlow()

    /** Classified rows in tracker (relevance) order as pages append — the single source of truth. */
    private val _classifiedRows = MutableStateFlow<List<ClassifiedRow>>(emptyList())

    /**
     * Raw rows in tracker (relevance) order as pages append — the projection of the
     * classified list (B2); classification never mutates or reorders the raw rows.
     */
    val results: StateFlow<List<SearchResultRow>> = _classifiedRows
        .map { classified -> classified.map { it.row } }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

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
     * the sort (which the UI says: B4). Filtering and sorting run over [ClassifiedRow]s
     * whose classification and sort keys were computed once at page arrival (B2) — no
     * per-change re-parsing — and the transform itself runs off the main thread
     * ([classifyDispatcher]); the screen reads only the result.
     */
    val visibleResults: StateFlow<List<ClassifiedRow>> =
        combine(_classifiedRows, _sort, _filterFormat, _filterAudioQuality) { rows, sort, format, audio ->
            rows
                .filter { it.matches(format, audio) }
                .sortedWith(comparatorFor(sort))
        }
            .flowOn(classifyDispatcher)
            .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /**
     * topicId → [DownloadState] for everything currently in the download queue (B5: the
     * search rows mark topics already queued/downloaded). Null [downloads] (tests without
     * queue wiring) keeps this permanently empty.
     */
    val downloadStatus: StateFlow<Map<Long, DownloadState>> =
        downloads?.map { items -> items.associate { it.request.topicId to it.state } }
            ?.stateIn(scope, SharingStarted.Eagerly, emptyMap())
            ?: MutableStateFlow(emptyMap())

    private val _uiState = MutableStateFlow<SearchUiState>(SearchUiState.Idle)
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    /** Load-more progress shown inline in the list footer; reset by a fresh search. */
    private val _loadMoreState = MutableStateFlow(LoadMoreState())
    val loadMoreState: StateFlow<LoadMoreState> = _loadMoreState.asStateFlow()

    /**
     * Regression guard for B2 (cheap, test-visible): total rows classified since
     * construction — exactly one per loaded row. Filter/sort changes must not move it.
     */
    internal var rowsClassified: Int = 0
        private set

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
                    _classifiedRows.value = classify(page.rows)
                    // Step by rutracker's fixed page size: a step by the returned row count
                    // (start=2 after a 2-row page) is rejected with
                    // "Ошибочный запрос: недопустимый start" (verified 2026-11-28).
                    nextStart = page.start + RUTRACKER_PAGE_SIZE
                    // A partial page (<50 rows) is the last one — no further request, no
                    // overshoot error page; an empty page is also <50 → no more.
                    _uiState.value = SearchUiState.Ready(hasMore = page.rows.size >= RUTRACKER_PAGE_SIZE)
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
                    val known = _classifiedRows.value.mapTo(mutableSetOf()) { it.row.topicId }
                    val fresh = page.rows.filter { it.topicId !in known }
                    _classifiedRows.value = _classifiedRows.value + classify(fresh)
                    // Same fixed-step contract as startSearch: a non-multiple-of-50 offset
                    // gets rutracker's "Ошибочный запрос: недопустимый start" error page.
                    nextStart = page.start + RUTRACKER_PAGE_SIZE
                    _uiState.value = SearchUiState.Ready(hasMore = page.rows.size >= RUTRACKER_PAGE_SIZE)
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

    /**
     * Classify [rows] into [ClassifiedRow]s once (B2): [MediaInfo.fromTitle], its lossless
     * bit and the sort keys all run here, on [classifyDispatcher] — never per filter/sort
     * change and never during composition.
     */
    private suspend fun classify(rows: List<SearchResultRow>): List<ClassifiedRow> =
        withContext(classifyDispatcher) {
            rows.map { row ->
                val info = MediaInfo.fromTitle(row.title, row.forumName)
                ClassifiedRow(
                    row = row,
                    info = info,
                    lossless = info.lossless,
                    dateKey = parseRutrackerDate(row.dateText),
                    titleKey = row.title.lowercase(),
                )
            }.also { rowsClassified += it.size }
        }

    /** Stable comparators over precomputed keys; equal keys fall back to topic id ascending. */
    private fun comparatorFor(sort: SearchSort): Comparator<ClassifiedRow> = when (sort) {
        // All-equal comparator: `sortedWith` is stable, so the tracker (relevance) order survives.
        SearchSort.RELEVANCE -> Comparator { _, _ -> 0 }
        SearchSort.SEEDS -> compareByDescending<ClassifiedRow> { it.row.seeds }.thenBy { it.row.topicId }
        SearchSort.SIZE -> compareByDescending<ClassifiedRow> { it.row.sizeBytes }.thenBy { it.row.topicId }
        SearchSort.DATE -> compareByDescending<ClassifiedRow> { it.dateKey ?: Long.MIN_VALUE }
            .thenBy { it.row.topicId }
        SearchSort.TITLE -> compareBy<ClassifiedRow> { it.titleKey }.thenBy { it.row.topicId }
    }

    /**
     * Client-side row predicate over the precomputed classification (B2 — no re-parse):
     * format compares [MediaKind]s, quality applies to audio rows only — unclassifiable
     * audio ([ClassifiedRow.lossless] == null) stays visible rather than silently vanishing
     * under a quality filter.
     */
    private fun ClassifiedRow.matches(format: MediaKind?, audio: AudioQuality?): Boolean {
        if (format == null && audio == null) return true
        if (format != null && info.kind != format) return false
        if (audio != null) {
            if (info.kind != MediaKind.AUDIO) return false
            val lossless = lossless ?: return true
            return lossless == (audio == AudioQuality.LOSSLESS)
        }
        return true
    }
}
