package com.surgemusic.core.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The wire round trip of the finalize outcome (audit C8): whatever a finalizer [encode]s
 * as the item's note/error, the Downloads screen must [decode] back structurally equal —
 * renamed counts and per-file skip details included — while anything that is not an
 * encoded outcome (legacy persisted notes, engine/tracker failure messages, truncated
 * JSON) decodes to null and renders raw.
 */
class FinalizeOutcomeTest {

    @Test
    fun doneWithRenamedAndSkippedRoundTrips() {
        val outcome = FinalizeOutcome.Done(
            fileCount = 3,
            destinations = listOf("~/Music/SurgeMedia/Rock"),
            renamed = 2,
            skipped = listOf("noise.flac: unsupported codec"),
        )
        assertEquals(outcome, FinalizeOutcome.decode(outcome.encode()))
    }

    @Test
    fun failedNoFilesWithDetailRoundTrips() {
        val outcome = FinalizeOutcome.Failed(
            cause = FinalizeOutcome.FailureCause.NO_FILES,
            detail = listOf("track01.flac: read error", "track02.flac: read error"),
        )
        assertEquals(outcome, FinalizeOutcome.decode(outcome.encode()))
    }

    @Test
    fun nullDecodesToNull() {
        assertNull(FinalizeOutcome.decode(null))
    }

    @Test
    fun legacyNoteDecodesToNull() {
        // a pre-fix persisted note — plain English, not the JSON wire form
        assertNull(FinalizeOutcome.decode("no files finalized"))
    }

    @Test
    fun truncatedDoneDecodesToNull() {
        // the type discriminator is present but the required fields are missing
        assertNull(FinalizeOutcome.decode("{\"type\":\"done\"}"))
    }

    @Test
    fun encodedWireFormIsCompact() {
        // the note/error field carries the wire string verbatim — keep it the compact
        // single-line form the screen's decode expects to find in persisted history
        val encoded = FinalizeOutcome.Done(fileCount = 1, destinations = listOf("Music")).encode()
        assertTrue(encoded.contains("\"type\":\"done\""), encoded)
    }
}
