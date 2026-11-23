package com.surgemusic.app.ui.search

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.surgemusic.app.isTouchPlatform
import com.surgemusic.app.ui.components.SurgeChoiceChip
import com.surgemusic.app.ui.strings.LocalStrings
import com.surgemusic.core.model.MediaKind

/**
 * Row cap for the two chip rows: desktop keeps the established 80dp bound; touch grows it
 * for the 48dp-class [SurgeChoiceChip] targets (audit C4) — two of those rows would
 * otherwise clip.
 */
private val FilterBarMaxHeight = if (isTouchPlatform()) 128.dp else 80.dp

/**
 * Compact single-select filter switcher above the sort bar.
 *
 * Row 1 - format: All / Audio / Video / Books ([MediaKind] buckets via [MediaInfo.fromTitle],
 * the same classifier the row chips display). Row 2 - audio quality: Any / Lossless / Lossy,
 * shown only while the format filter is AUDIO. Chips are the shared
 * [SurgeChoiceChip]: transparent, 1dp outlined labelSmall; selected gets primary border/text
 * plus a faint primary wash. Each row is a `selectableGroup`, so screen readers announce the
 * chips as one single-choice set.
 */
@Composable
fun FilterBar(
    currentFormat: MediaKind?,
    currentQuality: AudioQuality?,
    onFormat: (MediaKind?) -> Unit,
    onQuality: (AudioQuality?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalStrings.current
    Column(
        modifier = modifier
            .heightIn(max = FilterBarMaxHeight)
            .horizontalScroll(rememberScrollState()),
    ) {
        Row(
            modifier = Modifier.selectableGroup(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = strings.filterLabel,
                style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.2.em),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 4.dp),
            )
            // null = All (no format filter)
            for (option in listOf<MediaKind?>(null, MediaKind.AUDIO, MediaKind.VIDEO, MediaKind.BOOK)) {
                SurgeChoiceChip(
                    text = when (option) {
                        null -> strings.filterAll
                        MediaKind.AUDIO -> strings.filterAudio
                        MediaKind.VIDEO -> strings.filterVideo
                        else -> strings.filterBooks
                    },
                    selected = option == currentFormat,
                    onClick = { if (option != currentFormat) onFormat(option) },
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
        if (currentFormat == MediaKind.AUDIO) {
            Row(
                modifier = Modifier.selectableGroup(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Spacer aligning the quality chips under the format chips (same width as the label).
                Text(
                    text = strings.filterLabel,
                    style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.2.em),
                    color = Color.Transparent,
                    modifier = Modifier.padding(end = 4.dp),
                )
                for (option in listOf<AudioQuality?>(null, AudioQuality.LOSSLESS, AudioQuality.LOSSY)) {
                    SurgeChoiceChip(
                        text = when (option) {
                            null -> strings.filterAny
                            AudioQuality.LOSSLESS -> strings.filterLossless
                            else -> strings.filterLossy
                        },
                        selected = option == currentQuality,
                        onClick = { if (option != currentQuality) onQuality(option) },
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            }
        }
    }
}
