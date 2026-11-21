package com.surgemusic.app.ui.search

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.surgemusic.core.model.MediaKind
import com.surgemusic.app.ui.strings.LocalStrings

/** Rounded chip corner — same chip language as the sibling [SortBar]. */
private val FilterChipShape = RoundedCornerShape(6.dp)

/**
 * Compact single-select filter switcher above the sort bar.
 *
 * Row 1 - format: All / Audio / Video / Books ([MediaKind] buckets via [MediaInfo.fromTitle],
 * the same classifier the row chips display). Row 2 - audio quality: Any / Lossless / Lossy,
 * shown only while the format filter is AUDIO. Chips are kin to [SortBar]'s: transparent,
 * 1dp outlined labelSmall; selected gets primary border/text plus a faint primary wash.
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
            .heightIn(max = 80.dp)
            .horizontalScroll(rememberScrollState()),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = strings.filterLabel,
                style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.2.em),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 4.dp),
            )
            // null = All (no format filter)
            for (option in listOf<MediaKind?>(null, MediaKind.AUDIO, MediaKind.VIDEO, MediaKind.BOOK)) {
                FilterChip(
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Spacer aligning the quality chips under the format chips (same width as the label).
                Text(
                    text = strings.filterLabel,
                    style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.2.em),
                    color = Color.Transparent,
                    modifier = Modifier.padding(end = 4.dp),
                )
                for (option in listOf<AudioQuality?>(null, AudioQuality.LOSSLESS, AudioQuality.LOSSY)) {
                    FilterChip(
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

/** Chip kin to [SortBar]'s SortChip - the bars are visually paired but live in separate files. */
@Composable
private fun FilterChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier = modifier
            .clip(FilterChipShape)
            .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent)
            .border(1.dp, tint, FilterChipShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
        )
    }
}
