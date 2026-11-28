package com.surgemusic.app.ui.search

import com.surgemusic.core.downloads.DownloadItem
import com.surgemusic.core.downloads.DownloadRequest
import com.surgemusic.core.downloads.DownloadState
import com.surgemusic.core.model.MediaInfo
import com.surgemusic.core.model.MediaKind
import com.surgemusic.core.model.SearchResultPage
import com.surgemusic.core.model.SearchResultRow
import com.surgemusic.core.tracker.TrackerError
import com.surgemusic.core.tracker.TrackerErrorKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * SearchViewModel with a constructor-injected fake search function (plan Task 6 Step 1).
 * The production `Dispatchers.Main` scope is constructor-injected ([SearchViewModel]'s
 * `mainDispatcher`) as an unconfined test dispatcher, so launched work completes
 * synchronously in the test body — the compose-desktop test classpath ships a competing
 * `Dispatchers.Main` factory, so `Dispatchers.setMain` is unavailable here and the
 * dispatcher rides in as a parameter instead (the established
 * `DownloadFlowViewModel` pattern).
 * The B2 classification pipeline runs on the injected [SearchViewModel] classify
 * dispatcher — tests pass `Dispatchers.Unconfined` so classification also completes
 * synchronously (production defaults to `Dispatchers.Default`, off the main thread).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelTest {

    private val mainDispatcher = UnconfinedTestDispatcher()

    private fun row(topicId: Long) = SearchResultRow(
        topicId = topicId,
        title = "Artist — Album $topicId (Lossless)",
        forumId = 1862,
        forumName = "Rock",
        sizeBytes = 1_000 * topicId,
        seeds = 5,
        leechs = 1,
        dateText = "today",
    )

    /** `count` consecutive rows from `fromId` — fills a rutracker page-size (50) page. */
    private fun rows(count: Int, fromId: Long = 1L) = (fromId until fromId + count).map { row(it) }

    @Test
    fun searchLoadsFirstPageIntoResultsAndSetsReady() {
        val page1 = SearchResultPage(rows = listOf(row(1), row(2)), start = 0)
        var calls = 0
        val vm = SearchViewModel(
            searchFn = { _, _ -> calls++; Result.success(page1) },
            classifyDispatcher = Dispatchers.Unconfined,
            mainDispatcher = mainDispatcher,
        )

        vm.onQueryChange("pink floyd")
        vm.search()

        assertEquals(listOf(row(1), row(2)), vm.results.value)
        val state = assertIs<SearchUiState.Ready>(vm.uiState.value)
        assertFalse(
            state.hasMore,
            "a 2-row page is partial (<50) — rutracker rejects the overshoot offset, so it is the last page",
        )

        vm.loadMore()
        assertEquals(
            1,
            calls,
            "no further request after a partial page: start=2 gets a " +
                "\"Ошибочный запрос: недопустимый start\" error page (verified 2026-11-28)",
        )
    }

    @Test
    fun fullFirstPageHasMoreAndLoadMoreStepsTheOffsetByThePageSize() {
        val requested = mutableListOf<Int>()
        val vm = SearchViewModel(
            searchFn = { _, start ->
                requested += start
                Result.success(SearchResultPage(rows = rows(50, fromId = start + 1L), start = start))
            },
            classifyDispatcher = Dispatchers.Unconfined,
            mainDispatcher = mainDispatcher,
        )

        vm.onQueryChange("pink floyd")
        vm.search()
        val state = assertIs<SearchUiState.Ready>(vm.uiState.value)
        assertTrue(state.hasMore, "a full 50-row page admits a successor")

        vm.loadMore()
        vm.loadMore()

        assertEquals(
            listOf(0, 50, 100),
            requested,
            "each full page advances the offset by rutracker's fixed page size (50), not the row count",
        )
        assertIs<SearchUiState.Ready>(vm.uiState.value)
        assertTrue((vm.uiState.value as SearchUiState.Ready).hasMore, "full pages keep hasMore true")
    }

    @Test
    fun loadMoreAppendsNextPageAndPartialPageStopsPagination() {
        val pages = mapOf(
            0 to SearchResultPage(rows = rows(50), start = 0),
            50 to SearchResultPage(rows = listOf(row(51), row(52)), start = 50),
        )
        val requested = mutableListOf<Int>()
        val vm = SearchViewModel(
            searchFn = { _, start ->
                requested += start
                Result.success(pages.getValue(start))
            },
            classifyDispatcher = Dispatchers.Unconfined,
            mainDispatcher = mainDispatcher,
        )

        vm.onQueryChange("pink floyd")
        vm.search()
        assertIs<SearchUiState.Ready>(vm.uiState.value) // full page: still Ready with hasMore=true

        vm.loadMore()

        assertEquals(rows(50) + listOf(row(51), row(52)), vm.results.value)
        assertEquals(listOf(0, 50), requested, "the offset advances by the page size (50), not the 50 returned rows")

        vm.loadMore()
        val state = assertIs<SearchUiState.Ready>(vm.uiState.value)
        assertFalse(state.hasMore, "a page with fewer than 50 rows is the last page — no overshoot request")
        assertEquals(2, requested.size)
    }

    @Test
    fun authErrorSetsNeedsLogin() {
        val vm = SearchViewModel(
            searchFn = { _, _ -> Result.failure(TrackerError("session expired", TrackerErrorKind.AUTH)) },
            classifyDispatcher = Dispatchers.Unconfined,
            mainDispatcher = mainDispatcher,
        )

        vm.onQueryChange("pink floyd")
        vm.search()

        val state = assertIs<SearchUiState.Error>(vm.uiState.value)
        assertTrue(state.needsLogin, "AUTH errors must ask the user to log in")
        assertEquals("session expired", state.message)
    }

    @Test
    fun nonAuthErrorDoesNotAskForLogin() {
        val vm = SearchViewModel(
            searchFn = { _, _ -> Result.failure(TrackerError("connection reset", TrackerErrorKind.NETWORK)) },
            classifyDispatcher = Dispatchers.Unconfined,
            mainDispatcher = mainDispatcher,
        )

        vm.onQueryChange("pink floyd")
        vm.search()

        val state = assertIs<SearchUiState.Error>(vm.uiState.value)
        assertFalse(state.needsLogin)
    }

    @Test
    fun emptyFirstPageMeansNoMoreResults() {
        val vm = SearchViewModel(
            searchFn = { _, _ -> Result.success(SearchResultPage(rows = emptyList(), start = 0)) },
            classifyDispatcher = Dispatchers.Unconfined,
            mainDispatcher = mainDispatcher,
        )

        vm.onQueryChange("nothing matches this")
        vm.search()

        assertEquals(emptyList(), vm.results.value)
        val state = assertIs<SearchUiState.Ready>(vm.uiState.value)
        assertFalse(state.hasMore)
    }

    @Test
    fun loadMoreKeepsListReadyAndReportsInFlightWhilePageLoads() {
        val gate = CompletableDeferred<Unit>()
        val vm = SearchViewModel(
            searchFn = { _, start ->
                if (start == 0) Result.success(SearchResultPage(rows = rows(50), start = 0))
                else {
                    gate.await() // hold the load-more in flight until the test releases it
                    Result.success(SearchResultPage(rows = listOf(row(51)), start = start))
                }
            },
            classifyDispatcher = Dispatchers.Unconfined,
            mainDispatcher = mainDispatcher,
        )

        vm.onQueryChange("pink floyd")
        vm.search()
        vm.loadMore() // runs unconfined until gate.await() suspends

        // B1: the loaded list must stay on screen while the next page loads.
        assertIs<SearchUiState.Ready>(vm.uiState.value)
        assertTrue(vm.loadMoreState.value.inFlight, "the footer shows inline progress while the page loads")

        gate.complete(Unit)

        assertIs<SearchUiState.Ready>(vm.uiState.value)
        assertEquals(rows(50) + listOf(row(51)), vm.results.value)
        assertFalse(vm.loadMoreState.value.inFlight)
        assertNull(vm.loadMoreState.value.error)
    }

    @Test
    fun failedLoadMoreKeepsResultsAndRetriesSamePageStart() {
        var calls = 0
        val goodPage = SearchResultPage(rows = rows(50), start = 0)
        val vm = SearchViewModel(
            searchFn = { _, start ->
                calls++
                if (calls == 2) Result.failure(TrackerError("timeout", TrackerErrorKind.NETWORK))
                else Result.success(if (start == 0) goodPage else SearchResultPage(rows = listOf(row(51)), start = start))
            },
            classifyDispatcher = Dispatchers.Unconfined,
            mainDispatcher = mainDispatcher,
        )

        vm.onQueryChange("pink floyd")
        vm.search()
        vm.loadMore() // fails

        // B1: a failed load-more must not swap the list for the error banner — results stay
        // Ready and the failure lands in the inline footer state instead.
        val state = assertIs<SearchUiState.Ready>(vm.uiState.value)
        assertTrue(state.hasMore)
        assertEquals(rows(50), vm.results.value)
        val error = assertNotNull(vm.loadMoreState.value.error)
        assertEquals("timeout", error.message)
        assertFalse(error.needsLogin)

        vm.retry()

        assertNull(vm.loadMoreState.value.error, "a successful retry clears the inline footer error")
        assertFalse(vm.loadMoreState.value.inFlight)
        assertEquals(rows(50) + listOf(row(51)), vm.results.value)
    }

    @Test
    fun freshSearchResetsInlineLoadMoreState() {
        var calls = 0
        val vm = SearchViewModel(
            searchFn = { _, _ ->
                calls++
                if (calls == 1) Result.success(SearchResultPage(rows = rows(50), start = 0))
                else if (calls == 2) Result.failure(TrackerError("timeout", TrackerErrorKind.NETWORK))
                else Result.success(SearchResultPage(rows = listOf(row(2)), start = 0))
            },
            classifyDispatcher = Dispatchers.Unconfined,
            mainDispatcher = mainDispatcher,
        )

        vm.onQueryChange("pink floyd")
        vm.search()
        vm.loadMore() // fails, inline footer error set
        assertNotNull(vm.loadMoreState.value.error)

        vm.onQueryChange("dark side")
        vm.search() // a fresh search must retire the stale load-more progress/error

        assertEquals(LoadMoreState(), vm.loadMoreState.value)
        assertIs<SearchUiState.Ready>(vm.uiState.value)
        assertEquals(listOf(row(2)), vm.results.value, "a fresh search replaces the results")
    }

    @Test
    fun seedsSortReordersVisibleResultsWhileRawResultsKeepTrackerOrder() {
        val page = SearchResultPage(
            rows = listOf(row(1).copy(seeds = 3), row(2).copy(seeds = 30), row(3).copy(seeds = 10)),
            start = 0,
        )
        val vm = SearchViewModel(
            searchFn = { _, _ -> Result.success(page) },
            classifyDispatcher = Dispatchers.Unconfined,
            mainDispatcher = mainDispatcher,
        )

        vm.onQueryChange("pink floyd")
        vm.search()
        vm.setSort(SearchSort.SEEDS)

        assertEquals(listOf(2L, 3L, 1L), vm.visibleResults.value.map { it.row.topicId })
        assertEquals(listOf(1L, 2L, 3L), vm.results.value.map { it.topicId }, "raw results stay in tracker order")
    }

    @Test
    fun relevanceSortPreservesTrackerOrder() {
        val page = SearchResultPage(rows = listOf(row(2).copy(seeds = 1), row(1).copy(seeds = 9)), start = 0)
        val vm = SearchViewModel(
            searchFn = { _, _ -> Result.success(page) },
            classifyDispatcher = Dispatchers.Unconfined,
            mainDispatcher = mainDispatcher,
        )

        vm.onQueryChange("pink floyd")
        vm.search()

        assertEquals(listOf(2L, 1L), vm.visibleResults.value.map { it.row.topicId }, "default sort is tracker order")

        vm.setSort(SearchSort.SEEDS) // toggle away and back: RELEVANCE must restore original order
        vm.setSort(SearchSort.RELEVANCE)
        assertEquals(listOf(2L, 1L), vm.visibleResults.value.map { it.row.topicId })
    }

    @Test
    fun seedsSortPersistsAcrossLoadMore() {
        // a full first page (50 rows) so hasMore stays true and loadMore actually fetches;
        // fillers get seeds 0 so the two seeded rows pin the expected sort order
        val pages = mapOf(
            0 to SearchResultPage(
                rows = listOf(row(1).copy(seeds = 3), row(2).copy(seeds = 10)) +
                    rows(48, fromId = 3).map { it.copy(seeds = 0) },
                start = 0,
            ),
            50 to SearchResultPage(rows = listOf(row(51).copy(seeds = 30)), start = 50),
        )
        val vm = SearchViewModel(
            searchFn = { _, start -> Result.success(pages.getValue(start)) },
            classifyDispatcher = Dispatchers.Unconfined,
            mainDispatcher = mainDispatcher,
        )

        vm.onQueryChange("pink floyd")
        vm.search()
        vm.setSort(SearchSort.SEEDS)
        assertEquals(listOf(2L, 1L) + (3L..50L).toList(), vm.visibleResults.value.map { it.row.topicId })

        vm.loadMore()

        assertIs<SearchUiState.Ready>(vm.uiState.value)
        assertEquals((1L..51L).toList(), vm.results.value.map { it.topicId }, "raw pages append in tracker order")
        assertEquals(
            listOf(51L, 2L, 1L) + (3L..50L).toList(),
            vm.visibleResults.value.map { it.row.topicId },
            "appended page is merged and re-sorted: its high-seed row comes first",
        )
    }

    @Test
    fun dateSortParsesRutrackerDatesAndSinksUnparseableLast() {
        assertEquals(2_026_1002L, parseRutrackerDate("2-Окт-26"))
        assertEquals(2_026_0228L, parseRutrackerDate("28-Фев-26"))
        assertEquals(2_026_0228L, parseRutrackerDate("28-feb-26"), "Latin month aliases are case-insensitive")
        assertEquals(Long.MAX_VALUE, parseRutrackerDate("Сегодня"))
        assertEquals(Long.MAX_VALUE - 1, parseRutrackerDate("Вчера"))
        assertNull(parseRutrackerDate("soon"))

        val page = SearchResultPage(
            rows = listOf(
                row(1).copy(dateText = "2-Окт-26"),
                row(2).copy(dateText = "28-Фев-26"),
                row(3).copy(dateText = "soon"),
            ),
            start = 0,
        )
        val vm = SearchViewModel(
            searchFn = { _, _ -> Result.success(page) },
            classifyDispatcher = Dispatchers.Unconfined,
            mainDispatcher = mainDispatcher,
        )

        vm.onQueryChange("pink floyd")
        vm.search()
        vm.setSort(SearchSort.DATE)

        assertEquals(
            listOf(1L, 2L, 3L),
            vm.visibleResults.value.map { it.row.topicId },
            "2-Окт-26 sorts above 28-Фев-26; the unparseable dateText sinks last",
        )
    }

    @Test
    fun titleSortUsesThePrecomputedLowercaseKey() {
        val page = SearchResultPage(
            rows = listOf(
                row(3).copy(title = "beta album"),
                row(1).copy(title = "Alpha Album"),
                row(2).copy(title = "ALPHA ALBUM II"),
            ),
            start = 0,
        )
        val vm = SearchViewModel(
            searchFn = { _, _ -> Result.success(page) },
            classifyDispatcher = Dispatchers.Unconfined,
            mainDispatcher = mainDispatcher,
        )

        vm.onQueryChange("pink floyd")
        vm.search()
        vm.setSort(SearchSort.TITLE)

        assertEquals(
            listOf(1L, 2L, 3L),
            vm.visibleResults.value.map { it.row.topicId },
            "titles sort case-insensitively from the key derived at classification time",
        )
    }

    @Test
    fun setSortDuringLoadingDoesNotBreakSubsequentReadyState() {
        val gate = CompletableDeferred<Unit>()
        val vm = SearchViewModel(
            searchFn = { _, _ ->
                gate.await() // hold the search in Loading until the test releases it
                Result.success(SearchResultPage(rows = listOf(row(1).copy(seeds = 99)), start = 0))
            },
            classifyDispatcher = Dispatchers.Unconfined,
            mainDispatcher = mainDispatcher,
        )

        vm.onQueryChange("pink floyd")
        vm.search() // runs unconfined until gate.await() suspends

        assertIs<SearchUiState.Loading>(vm.uiState.value)
        vm.setSort(SearchSort.SEEDS) // safe mid-flight: visibleResults just re-sorts the empty list

        gate.complete(Unit)

        assertIs<SearchUiState.Ready>(vm.uiState.value)
        assertEquals(listOf(1L), vm.visibleResults.value.map { it.row.topicId }, "visibleResults updates once results land")
    }

    @Test
    fun loadMoreUsesOriginalQueryAfterFieldEdit() {
        val requested = mutableListOf<Pair<String, Int>>()
        val pages = mapOf(
            0 to SearchResultPage(rows = rows(50), start = 0),
            50 to SearchResultPage(rows = listOf(row(51)), start = 50),
        )
        val vm = SearchViewModel(
            searchFn = { q, start ->
                requested += q to start
                Result.success(pages.getValue(start))
            },
            classifyDispatcher = Dispatchers.Unconfined,
            mainDispatcher = mainDispatcher,
        )

        vm.onQueryChange("pink floyd")
        vm.search()
        vm.onQueryChange("pink floyd wall") // edit the field without pressing Search again
        vm.loadMore()

        assertEquals(
            listOf("pink floyd" to 0, "pink floyd" to 50),
            requested,
            "load-more must paginate the query that was searched, not the edited field text",
        )
        assertEquals(rows(50) + listOf(row(51)), vm.results.value)
    }

    @Test
    fun retryUsesOriginalQueryAfterFieldEdit() {
        val requested = mutableListOf<String>()
        var calls = 0
        val vm = SearchViewModel(
            searchFn = { q, _ ->
                requested += q
                calls++
                if (calls == 1) {
                    Result.failure(TrackerError("timeout", TrackerErrorKind.NETWORK))
                } else {
                    Result.success(SearchResultPage(rows = listOf(row(1)), start = 0))
                }
            },
            classifyDispatcher = Dispatchers.Unconfined,
            mainDispatcher = mainDispatcher,
        )

        vm.onQueryChange("pink floyd")
        vm.search() // fails
        vm.onQueryChange("something else") // edit the field without pressing Search again
        vm.retry()

        assertEquals(listOf("pink floyd", "pink floyd"), requested, "retry must re-run the searched query")
    }

    @Test
    fun loadMoreSkipsRowsAlreadyLoaded() {
        val pages = mapOf(
            0 to SearchResultPage(rows = rows(50), start = 0), // ids 1..50
            50 to SearchResultPage(rows = listOf(row(2), row(51)), start = 50), // row(2) duplicated server-side
        )
        val vm = SearchViewModel(
            searchFn = { _, start -> Result.success(pages.getValue(start)) },
            classifyDispatcher = Dispatchers.Unconfined,
            mainDispatcher = mainDispatcher,
        )

        vm.onQueryChange("pink floyd")
        vm.search()
        vm.loadMore()

        assertEquals(
            (1L..51L).toList(),
            vm.results.value.map { it.topicId },
            "a row whose topicId is already loaded must not be appended (LazyColumn keys crash on dupes)",
        )
    }

    @Test
    fun newSearchCancelsInFlightSearchAndOnlyFreshResultsLand() {
        val staleGate = CompletableDeferred<Unit>()
        val vm = SearchViewModel(
            searchFn = { q, _ ->
                if (q == "first") {
                    staleGate.await() // hold the stale search in-flight until the test cancels it
                }
                Result.success(SearchResultPage(rows = listOf(row(if (q == "first") 99 else 7)), start = 0))
            },
            classifyDispatcher = Dispatchers.Unconfined,
            mainDispatcher = mainDispatcher,
        )

        vm.onQueryChange("first")
        vm.search() // runs unconfined until staleGate.await() suspends
        assertIs<SearchUiState.Loading>(vm.uiState.value)

        vm.onQueryChange("second")
        vm.search() // cancels the stale search and starts the fresh one

        val state = assertIs<SearchUiState.Ready>(vm.uiState.value)
        assertFalse(state.hasMore, "a 1-row page is partial (<50) — the last page")
        assertEquals(
            listOf(7L),
            vm.results.value.map { it.topicId },
            "the cancelled stale search must never overwrite the fresh one's results",
        )
    }

    // --- B2: classification happens once per page arrival, not per filter/sort change ---

    /** Rows with distinct media: 1=video, 2=lossless audio (FLAC), 3=lossy audio (MP3). */
    private fun mediaRow(topicId: Long) = when (topicId) {
        1L -> row(topicId).copy(title = "Смешарики [2026, Фантастика], WEB-DL 1080p", forumName = "Наше кино")
        2L -> row(topicId).copy(title = "Pink Floyd - WYWH, FLAC (tracks+.cue), lossless", forumName = "Rock (lossless)")
        else -> row(topicId).copy(title = "Kino - Collection, MP3, 320 kbps", forumName = "Rock (lossy)")
    }

    private fun filterVm() = SearchViewModel(
        searchFn = { _, _ ->
            Result.success(SearchResultPage(rows = listOf(mediaRow(1), mediaRow(2), mediaRow(3)), start = 0))
        },
        classifyDispatcher = Dispatchers.Unconfined,
        mainDispatcher = mainDispatcher,
    ).apply {
        onQueryChange("floyd")
        search()
    }

    @Test
    fun classificationDerivesInfoLosslessAndSortKeysOnce() {
        val page = SearchResultPage(
            rows = listOf(
                row(1).copy(title = "Pink Floyd - WYWH, FLAC (tracks+.cue), lossless", dateText = "2-Окт-26"),
                row(2).copy(title = "Kino - Collection, MP3, 320 kbps", dateText = "soon"),
            ),
            start = 0,
        )
        val vm = SearchViewModel(
            searchFn = { _, _ -> Result.success(page) },
            classifyDispatcher = Dispatchers.Unconfined,
            mainDispatcher = mainDispatcher,
        )

        vm.onQueryChange("x")
        vm.search()

        val flac = vm.visibleResults.value.first { it.row.topicId == 1L }
        assertEquals(MediaInfo.fromTitle(flac.row.title, flac.row.forumName), flac.info)
        assertEquals(MediaKind.AUDIO, flac.info.kind)
        assertEquals(true, flac.lossless, "the lossless bit is captured at classification time")
        assertEquals(2_026_1002L, flac.dateKey, "the date sort key is derived once from dateText")
        assertEquals(flac.row.title.lowercase(), flac.titleKey, "the title sort key is lowercased once")

        val mp3 = vm.visibleResults.value.first { it.row.topicId == 2L }
        assertEquals(false, mp3.lossless)
        assertNull(mp3.dateKey, "unparseable dateText yields no date key (sinks last under the date sort)")
    }

    @Test
    fun rowsAreClassifiedOncePerPageNotPerFilterOrSortChange() {
        val pages = mapOf(
            0 to SearchResultPage(rows = rows(50), start = 0),
            50 to SearchResultPage(rows = listOf(row(51)), start = 50),
        )
        val vm = SearchViewModel(
            searchFn = { _, start -> Result.success(pages.getValue(start)) },
            classifyDispatcher = Dispatchers.Unconfined,
            mainDispatcher = mainDispatcher,
        )

        vm.onQueryChange("pink floyd")
        vm.search()
        assertEquals(50, vm.rowsClassified, "each loaded row is classified exactly once at page arrival")

        vm.setSort(SearchSort.SEEDS)
        vm.setSort(SearchSort.TITLE)
        vm.setFilterFormat(MediaKind.AUDIO)
        vm.setFilterAudioQuality(AudioQuality.LOSSLESS)
        vm.setFilterFormat(null)
        assertEquals(
            50,
            vm.rowsClassified,
            "filter and sort changes must reuse the page-arrival classification, not re-parse rows",
        )

        vm.loadMore()
        assertEquals(51, vm.rowsClassified, "only the newly appended rows get classified")
    }

    // --- filter pipeline (format + audio quality) ---

    @Test
    fun noFilterShowsAllRows() {
        val vm = filterVm()
        assertEquals(listOf(1L, 2L, 3L), vm.visibleResults.value.map { it.row.topicId })
    }

    @Test
    fun formatFilterKeepsOnlyMatchingKind() {
        val vm = filterVm()
        vm.setFilterFormat(MediaKind.AUDIO)
        assertEquals(listOf(2L, 3L), vm.visibleResults.value.map { it.row.topicId }, "audio rows only")
        vm.setFilterFormat(MediaKind.VIDEO)
        assertEquals(listOf(1L), vm.visibleResults.value.map { it.row.topicId }, "video rows only")
        vm.setFilterFormat(null)
        assertEquals(listOf(1L, 2L, 3L), vm.visibleResults.value.map { it.row.topicId }, "null = all")
    }

    @Test
    fun qualityFilterKeepsOnlyMatchingAudio() {
        val vm = filterVm()
        vm.setFilterAudioQuality(AudioQuality.LOSSLESS)
        assertEquals(listOf(2L), vm.visibleResults.value.map { it.row.topicId }, "quality set without format still implies audio")
        vm.setFilterAudioQuality(null)
        vm.setFilterFormat(MediaKind.AUDIO)
        vm.setFilterAudioQuality(AudioQuality.LOSSY)
        assertEquals(listOf(3L), vm.visibleResults.value.map { it.row.topicId })
    }

    @Test
    fun filterHidingEverythingLeavesVisibleEmptyButResultsLoaded() {
        val vm = filterVm()
        vm.setFilterFormat(MediaKind.BOOK) // none of the three rows is a book

        assertEquals(emptyList(), vm.visibleResults.value.map { it.row.topicId })
        assertEquals(
            3,
            vm.results.value.size,
            "the loaded results stay loaded behind the filter — the screen derives its B3 " +
                "all-hidden state from visibleResults being empty while results are not",
        )
    }

    @Test
    fun filterAndSortCompose() {
        val vm = filterVm()
        vm.setFilterFormat(MediaKind.AUDIO)
        vm.setSort(SearchSort.SEEDS) // mediaRow seeds default to 5, tie → topicId ascending
        assertEquals(listOf(2L, 3L), vm.visibleResults.value.map { it.row.topicId })
    }

    @Test
    fun unclassifiableAudioStaysVisibleUnderQualityFilter() {
        val vm = SearchViewModel(
            searchFn = { _, _ ->
                Result.success(SearchResultPage(rows = listOf(row(9).copy(title = "Artist - Album (tracks)")), start = 0))
            },
            classifyDispatcher = Dispatchers.Unconfined,
            mainDispatcher = mainDispatcher,
        ).apply { onQueryChange("x"); search() }
        vm.setFilterAudioQuality(AudioQuality.LOSSLESS)
        assertEquals(
            listOf(9L),
            vm.visibleResults.value.map { it.row.topicId },
            "audio rows whose losslessness can't be parsed must not vanish under a quality filter",
        )
    }

    @Test
    fun leavingAudioFormatResetsQuality() {
        val vm = filterVm()
        vm.setFilterFormat(MediaKind.AUDIO)
        vm.setFilterAudioQuality(AudioQuality.LOSSLESS)
        vm.setFilterFormat(MediaKind.VIDEO)
        assertNull(vm.audioQualityFilter.value, "quality must reset when the format filter leaves AUDIO")
        // Re-selecting audio starts fresh at Any (null), not the stale LOSSLESS.
        vm.setFilterFormat(MediaKind.AUDIO)
        assertEquals(listOf(2L, 3L), vm.visibleResults.value.map { it.row.topicId })
    }

    // --- B5: queue feed for the already-queued/downloaded row marks ---

    private fun queueItem(topicId: Long, state: DownloadState) = DownloadItem(
        request = DownloadRequest(
            id = "t-$topicId",
            topicId = topicId,
            title = "Artist — Album $topicId",
            forumName = "Rock",
            sizeBytes = 1_000,
        ),
        state = state,
    )

    @Test
    fun downloadStatusMapsQueueItemsByTopicIdAndFollowsTheQueue() {
        val queue = MutableStateFlow(
            listOf(
                queueItem(7L, DownloadState.QUEUED),
                queueItem(8L, DownloadState.DONE),
                queueItem(9L, DownloadState.FAILED),
            ),
        )
        val vm = SearchViewModel(
            searchFn = { _, _ -> Result.success(SearchResultPage(rows = emptyList(), start = 0)) },
            classifyDispatcher = Dispatchers.Unconfined,
            mainDispatcher = mainDispatcher,
            downloads = queue,
        )

        assertEquals(DownloadState.QUEUED, vm.downloadStatus.value[7L])
        assertEquals(DownloadState.DONE, vm.downloadStatus.value[8L])
        assertEquals(DownloadState.FAILED, vm.downloadStatus.value[9L])

        queue.value = listOf(queueItem(7L, DownloadState.DONE)) // the download finished meanwhile
        assertEquals(
            DownloadState.DONE,
            vm.downloadStatus.value[7L],
            "the row mark follows the queue live: queued → downloaded",
        )
    }

    @Test
    fun noQueueWiringMeansEmptyDownloadStatus() {
        val vm = SearchViewModel(
            searchFn = { _, _ -> Result.success(SearchResultPage(rows = emptyList(), start = 0)) },
            classifyDispatcher = Dispatchers.Unconfined,
            mainDispatcher = mainDispatcher,
        )

        assertTrue(vm.downloadStatus.value.isEmpty(), "no downloads feed → no row marks")
    }
}
