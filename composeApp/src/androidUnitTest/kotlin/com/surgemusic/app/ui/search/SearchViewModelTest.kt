package com.surgemusic.app.ui.search

import com.surgemusic.core.model.MediaKind
import com.surgemusic.core.model.SearchResultPage
import com.surgemusic.core.model.SearchResultRow
import com.surgemusic.core.tracker.TrackerError
import com.surgemusic.core.tracker.TrackerErrorKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * SearchViewModel with a constructor-injected fake search function (plan Task 6 Step 1).
 * `Dispatchers.setMain` overrides the production `Dispatchers.Main` scope with an
 * unconfined test dispatcher, so launched work completes synchronously in the test body.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelTest {

    private val mainDispatcher = UnconfinedTestDispatcher()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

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

    @Test
    fun searchLoadsFirstPageIntoResultsAndSetsReady() {
        val page1 = SearchResultPage(rows = listOf(row(1), row(2)), start = 0)
        val vm = SearchViewModel(searchFn = { _, _ -> Result.success(page1) })

        vm.onQueryChange("pink floyd")
        vm.search()

        assertEquals(listOf(row(1), row(2)), vm.results.value)
        val state = assertIs<SearchUiState.Ready>(vm.uiState.value)
        assertTrue(state.hasMore, "a non-empty page means more pages may exist")
    }

    @Test
    fun loadMoreAppendsNextPageAndEmptyPageStopsPagination() {
        val pages = mapOf(
            0 to SearchResultPage(rows = listOf(row(1), row(2)), start = 0),
            2 to SearchResultPage(rows = listOf(row(3)), start = 2),
            3 to SearchResultPage(rows = emptyList(), start = 3),
        )
        val vm = SearchViewModel(searchFn = { _, start -> Result.success(pages.getValue(start)) })

        vm.onQueryChange("pink floyd")
        vm.search()
        vm.loadMore()

        assertEquals(listOf(row(1), row(2), row(3)), vm.results.value)
        assertIs<SearchUiState.Ready>(vm.uiState.value) // still Ready with hasMore=true

        vm.loadMore()
        val state = assertIs<SearchUiState.Ready>(vm.uiState.value)
        assertFalse(state.hasMore, "an empty page means no more results")
        assertEquals(3, vm.results.value.size)
    }

    @Test
    fun authErrorSetsNeedsLogin() {
        val vm = SearchViewModel(
            searchFn = { _, _ -> Result.failure(TrackerError("session expired", TrackerErrorKind.AUTH)) },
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
        )

        vm.onQueryChange("pink floyd")
        vm.search()

        val state = assertIs<SearchUiState.Error>(vm.uiState.value)
        assertFalse(state.needsLogin)
    }

    @Test
    fun emptyFirstPageMeansNoMoreResults() {
        val vm = SearchViewModel(searchFn = { _, _ -> Result.success(SearchResultPage(rows = emptyList(), start = 0)) })

        vm.onQueryChange("nothing matches this")
        vm.search()

        assertEquals(emptyList(), vm.results.value)
        val state = assertIs<SearchUiState.Ready>(vm.uiState.value)
        assertFalse(state.hasMore)
    }

    @Test
    fun loadMoreKeepsListReadyAndReportsInFlightWhilePageLoads() {
        val gate = CompletableDeferred<Unit>()
        val vm = SearchViewModel(searchFn = { _, start ->
            if (start == 0) Result.success(SearchResultPage(rows = listOf(row(1)), start = 0))
            else {
                gate.await() // hold the load-more in flight until the test releases it
                Result.success(SearchResultPage(rows = listOf(row(2)), start = start))
            }
        })

        vm.onQueryChange("pink floyd")
        vm.search()
        vm.loadMore() // runs unconfined until gate.await() suspends

        // B1: the loaded list must stay on screen while the next page loads.
        assertIs<SearchUiState.Ready>(vm.uiState.value)
        assertTrue(vm.loadMoreState.value.inFlight, "the footer shows inline progress while the page loads")

        gate.complete(Unit)

        assertIs<SearchUiState.Ready>(vm.uiState.value)
        assertEquals(listOf(row(1), row(2)), vm.results.value)
        assertFalse(vm.loadMoreState.value.inFlight)
        assertNull(vm.loadMoreState.value.error)
    }

    @Test
    fun failedLoadMoreKeepsResultsAndRetriesSamePageStart() {
        var calls = 0
        val goodPage = SearchResultPage(rows = listOf(row(1)), start = 0)
        val vm = SearchViewModel(searchFn = { _, start ->
            calls++
            if (calls == 2) Result.failure(TrackerError("timeout", TrackerErrorKind.NETWORK))
            else Result.success(if (start == 0) goodPage else SearchResultPage(rows = listOf(row(2)), start = start))
        })

        vm.onQueryChange("pink floyd")
        vm.search()
        vm.loadMore() // fails

        // B1: a failed load-more must not swap the list for the error banner — results stay
        // Ready and the failure lands in the inline footer state instead.
        val state = assertIs<SearchUiState.Ready>(vm.uiState.value)
        assertTrue(state.hasMore)
        assertEquals(listOf(row(1)), vm.results.value)
        val error = assertNotNull(vm.loadMoreState.value.error)
        assertEquals("timeout", error.message)
        assertFalse(error.needsLogin)

        vm.retry()

        assertNull(vm.loadMoreState.value.error, "a successful retry clears the inline footer error")
        assertFalse(vm.loadMoreState.value.inFlight)
        assertEquals(listOf(row(1), row(2)), vm.results.value)
    }

    @Test
    fun freshSearchResetsInlineLoadMoreState() {
        var calls = 0
        val vm = SearchViewModel(searchFn = { _, _ ->
            calls++
            if (calls == 1) Result.success(SearchResultPage(rows = listOf(row(1)), start = 0))
            else if (calls == 2) Result.failure(TrackerError("timeout", TrackerErrorKind.NETWORK))
            else Result.success(SearchResultPage(rows = listOf(row(2)), start = 0))
        })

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
    fun seedsSortReordersSortedResultsWhileRawResultsKeepTrackerOrder() {
        val page = SearchResultPage(
            rows = listOf(row(1).copy(seeds = 3), row(2).copy(seeds = 30), row(3).copy(seeds = 10)),
            start = 0,
        )
        val vm = SearchViewModel(searchFn = { _, _ -> Result.success(page) })

        vm.onQueryChange("pink floyd")
        vm.search()
        vm.setSort(SearchSort.SEEDS)

        assertEquals(listOf(2L, 3L, 1L), vm.sortedResults.value.map { it.topicId })
        assertEquals(listOf(1L, 2L, 3L), vm.results.value.map { it.topicId }, "raw results stay in tracker order")
    }

    @Test
    fun relevanceSortPreservesTrackerOrder() {
        val page = SearchResultPage(rows = listOf(row(2).copy(seeds = 1), row(1).copy(seeds = 9)), start = 0)
        val vm = SearchViewModel(searchFn = { _, _ -> Result.success(page) })

        vm.onQueryChange("pink floyd")
        vm.search()

        assertEquals(listOf(2L, 1L), vm.sortedResults.value.map { it.topicId }, "default sort is tracker order")

        vm.setSort(SearchSort.SEEDS) // toggle away and back: RELEVANCE must restore original order
        vm.setSort(SearchSort.RELEVANCE)
        assertEquals(listOf(2L, 1L), vm.sortedResults.value.map { it.topicId })
    }

    @Test
    fun seedsSortPersistsAcrossLoadMore() {
        val pages = mapOf(
            0 to SearchResultPage(rows = listOf(row(1).copy(seeds = 3), row(2).copy(seeds = 10)), start = 0),
            2 to SearchResultPage(rows = listOf(row(3).copy(seeds = 30)), start = 2),
        )
        val vm = SearchViewModel(searchFn = { _, start -> Result.success(pages.getValue(start)) })

        vm.onQueryChange("pink floyd")
        vm.search()
        vm.setSort(SearchSort.SEEDS)
        assertEquals(listOf(2L, 1L), vm.sortedResults.value.map { it.topicId })

        vm.loadMore()

        assertIs<SearchUiState.Ready>(vm.uiState.value)
        assertEquals(listOf(1L, 2L, 3L), vm.results.value.map { it.topicId }, "raw pages append in tracker order")
        assertEquals(
            listOf(3L, 2L, 1L),
            vm.sortedResults.value.map { it.topicId },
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
        val vm = SearchViewModel(searchFn = { _, _ -> Result.success(page) })

        vm.onQueryChange("pink floyd")
        vm.search()
        vm.setSort(SearchSort.DATE)

        assertEquals(
            listOf(1L, 2L, 3L),
            vm.sortedResults.value.map { it.topicId },
            "2-Окт-26 sorts above 28-Фев-26; the unparseable dateText sinks last",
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
        )

        vm.onQueryChange("pink floyd")
        vm.search() // runs unconfined until gate.await() suspends

        assertIs<SearchUiState.Loading>(vm.uiState.value)
        vm.setSort(SearchSort.SEEDS) // safe mid-flight: sortedResults just re-sorts the empty list

        gate.complete(Unit)

        assertIs<SearchUiState.Ready>(vm.uiState.value)
        assertEquals(listOf(1L), vm.sortedResults.value.map { it.topicId }, "sortedResults updates once results land")
    }

    @Test
    fun loadMoreUsesOriginalQueryAfterFieldEdit() {
        val requested = mutableListOf<Pair<String, Int>>()
        val pages = mapOf(
            0 to SearchResultPage(rows = listOf(row(1)), start = 0),
            1 to SearchResultPage(rows = listOf(row(2)), start = 1),
        )
        val vm = SearchViewModel(searchFn = { q, start ->
            requested += q to start
            Result.success(pages.getValue(start))
        })

        vm.onQueryChange("pink floyd")
        vm.search()
        vm.onQueryChange("pink floyd wall") // edit the field without pressing Search again
        vm.loadMore()

        assertEquals(
            listOf("pink floyd" to 0, "pink floyd" to 1),
            requested,
            "load-more must paginate the query that was searched, not the edited field text",
        )
        assertEquals(listOf(row(1), row(2)), vm.results.value)
    }

    @Test
    fun retryUsesOriginalQueryAfterFieldEdit() {
        val requested = mutableListOf<String>()
        var calls = 0
        val vm = SearchViewModel(searchFn = { q, _ ->
            requested += q
            calls++
            if (calls == 1) {
                Result.failure(TrackerError("timeout", TrackerErrorKind.NETWORK))
            } else {
                Result.success(SearchResultPage(rows = listOf(row(1)), start = 0))
            }
        })

        vm.onQueryChange("pink floyd")
        vm.search() // fails
        vm.onQueryChange("something else") // edit the field without pressing Search again
        vm.retry()

        assertEquals(listOf("pink floyd", "pink floyd"), requested, "retry must re-run the searched query")
    }

    @Test
    fun loadMoreSkipsRowsAlreadyLoaded() {
        val pages = mapOf(
            0 to SearchResultPage(rows = listOf(row(1), row(2)), start = 0),
            2 to SearchResultPage(rows = listOf(row(2), row(3)), start = 2), // row(2) duplicated server-side
        )
        val vm = SearchViewModel(searchFn = { _, start -> Result.success(pages.getValue(start)) })

        vm.onQueryChange("pink floyd")
        vm.search()
        vm.loadMore()

        assertEquals(
            listOf(row(1), row(2), row(3)),
            vm.results.value,
            "a row whose topicId is already loaded must not be appended (LazyColumn keys crash on dupes)",
        )
    }

    @Test
    fun newSearchCancelsInFlightSearchAndOnlyFreshResultsLand() {
        val staleGate = CompletableDeferred<Unit>()
        val vm = SearchViewModel(searchFn = { q, _ ->
            if (q == "first") {
                staleGate.await() // hold the stale search in-flight until the test cancels it
            }
            Result.success(SearchResultPage(rows = listOf(row(if (q == "first") 99 else 7)), start = 0))
        })

        vm.onQueryChange("first")
        vm.search() // runs unconfined until staleGate.await() suspends
        assertIs<SearchUiState.Loading>(vm.uiState.value)

        vm.onQueryChange("second")
        vm.search() // cancels the stale search and starts the fresh one

        val state = assertIs<SearchUiState.Ready>(vm.uiState.value)
        assertTrue(state.hasMore)
        assertEquals(
            listOf(7L),
            vm.results.value.map { it.topicId },
            "the cancelled stale search must never overwrite the fresh one's results",
        )
    }

    // --- filter pipeline (format + audio quality) ---

    /** Rows with distinct media: 1=video, 2=lossless audio (FLAC), 3=lossy audio (MP3). */
    private fun mediaRow(topicId: Long) = when (topicId) {
        1L -> row(topicId).copy(title = "Смешарики [2026, Фантастика], WEB-DL 1080p", forumName = "Наше кино")
        2L -> row(topicId).copy(title = "Pink Floyd - WYWH, FLAC (tracks+.cue), lossless", forumName = "Rock (lossless)")
        else -> row(topicId).copy(title = "Kino - Collection, MP3, 320 kbps", forumName = "Rock (lossy)")
    }

    private fun filterVm() = SearchViewModel(searchFn = { _, _ ->
        Result.success(SearchResultPage(rows = listOf(mediaRow(1), mediaRow(2), mediaRow(3)), start = 0))
    }).apply {
        onQueryChange("floyd")
        search()
    }

    @Test
    fun noFilterShowsAllRows() {
        val vm = filterVm()
        assertEquals(listOf(1L, 2L, 3L), vm.visibleResults.value.map { it.topicId })
    }

    @Test
    fun formatFilterKeepsOnlyMatchingKind() {
        val vm = filterVm()
        vm.setFilterFormat(MediaKind.AUDIO)
        assertEquals(listOf(2L, 3L), vm.visibleResults.value.map { it.topicId }, "audio rows only")
        vm.setFilterFormat(MediaKind.VIDEO)
        assertEquals(listOf(1L), vm.visibleResults.value.map { it.topicId }, "video rows only")
        vm.setFilterFormat(null)
        assertEquals(listOf(1L, 2L, 3L), vm.visibleResults.value.map { it.topicId }, "null = all")
    }

    @Test
    fun qualityFilterKeepsOnlyMatchingAudio() {
        val vm = filterVm()
        vm.setFilterAudioQuality(AudioQuality.LOSSLESS)
        assertEquals(listOf(2L), vm.visibleResults.value.map { it.topicId }, "quality set without format still implies audio")
        vm.setFilterAudioQuality(null)
        vm.setFilterFormat(MediaKind.AUDIO)
        vm.setFilterAudioQuality(AudioQuality.LOSSY)
        assertEquals(listOf(3L), vm.visibleResults.value.map { it.topicId })
    }

    @Test
    fun filterHidingEverythingLeavesVisibleEmptyButResultsLoaded() {
        val vm = filterVm()
        vm.setFilterFormat(MediaKind.BOOK) // none of the three rows is a book

        assertEquals(emptyList(), vm.visibleResults.value.map { it.topicId })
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
        assertEquals(listOf(2L, 3L), vm.visibleResults.value.map { it.topicId })
    }

    @Test
    fun unclassifiableAudioStaysVisibleUnderQualityFilter() {
        val vm = SearchViewModel(searchFn = { _, _ ->
            Result.success(SearchResultPage(rows = listOf(row(9).copy(title = "Artist - Album (tracks)")), start = 0))
        }).apply { onQueryChange("x"); search() }
        vm.setFilterAudioQuality(AudioQuality.LOSSLESS)
        assertEquals(
            listOf(9L),
            vm.visibleResults.value.map { it.topicId },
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
        assertEquals(listOf(2L, 3L), vm.visibleResults.value.map { it.topicId })
    }
}
