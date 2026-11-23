// File-level opt-in: the runComposeUiTest harness API is experimental in Compose's test DSL.
@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)

package com.surgemusic.app.ui.search

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.v2.runComposeUiTest
import com.surgemusic.core.model.SearchResultPage
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The focus-search shortcut's field-side half (quality pass D5): `App` arms
 * `requestQueryFocus` on each Cmd/Ctrl+K tick (and switches to the Search tab), so
 * [SearchScreen] must focus the query field once it composes and consume the flag through
 * the handled callback — exactly once, so returning to Search later never re-focuses.
 */
class SearchFocusTest {

    @Test
    fun requestQueryFocusFocusesTheQueryFieldAndFiresTheHandledCallbackOnce() = runComposeUiTest {
        var handled = 0
        setContent {
            MaterialTheme {
                SearchScreen(
                    // Idle view model: no search fired, only the query field renders a text input.
                    viewModel = SearchViewModel(
                        searchFn = { _, _ -> Result.success(SearchResultPage(rows = emptyList(), start = 0)) },
                    ),
                    loggedIn = true,
                    requestQueryFocus = true,
                    onQueryFocusHandled = { handled += 1 },
                )
            }
        }
        awaitIdle()
        onNode(hasSetTextAction()).assertIsFocused()
        assertEquals(1, handled)
    }
}
