package com.surgemusic.app.ui.search

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.surgemusic.app.isTouchPlatform
import com.surgemusic.app.ui.components.SurgeChoiceChip
import com.surgemusic.app.ui.strings.AppStrings
import com.surgemusic.app.ui.strings.LocalStrings

/**
 * Row cap for the single chip row: desktop keeps the established ≤40dp bound (the KDoc
 * claim below); touch grows it for the 48dp-class [SurgeChoiceChip] targets (audit C4).
 */
private val SortBarMaxHeight = if (isTouchPlatform()) 64.dp else 40.dp

/** Sort display labels; the enum itself stays data-only so labels localize with the UI. */
private fun sortLabel(sort: SearchSort, strings: AppStrings): String = when (sort) {
    SearchSort.RELEVANCE -> strings.sortByRelevance
    SearchSort.SEEDS -> strings.sortBySeeds
    SearchSort.SIZE -> strings.sortBySize
    SearchSort.DATE -> strings.sortByDate
    SearchSort.TITLE -> strings.sortByTitle
}

/**
 * Compact single-select sort switcher (plan: "sorting options for search results").
 *
 * A tiny "SORT" label followed by one selectable chip per [SearchSort], in a horizontally
 * scrollable row so it fits narrow phones; on desktop the whole bar stays ≤ 40dp tall
 * (touch grows the cap for the 48dp-class chip targets — audit C4). Chips are the shared
 * [SurgeChoiceChip] (transparent, 1dp outlined `labelSmall`): the selected chip gets the
 * primary border/text plus a faint primary wash, the rest tone down to `onSurfaceVariant`.
 * The row is a `selectableGroup`, so screen readers announce the chips as one single-choice
 * set.
 */
@Composable
fun SortBar(
    current: SearchSort,
    onSelect: (SearchSort) -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalStrings.current
    Row(
        modifier = modifier
            .heightIn(max = SortBarMaxHeight)
            .horizontalScroll(rememberScrollState())
            .selectableGroup(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = strings.sortByLabel,
            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.2.em),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 4.dp),
        )
        SearchSort.entries.forEach { option ->
            SurgeChoiceChip(
                text = sortLabel(option, strings),
                selected = option == current,
                onClick = { if (option != current) onSelect(option) },
                modifier = Modifier.padding(start = 6.dp),
            )
        }
    }
}
