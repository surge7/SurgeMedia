package com.surgemusic.core.diag

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The redaction half of the [SurgeLog] contract: private-tracker announce URLs carry the
 * user's passkey in the query string, so no query may ever reach a log line.
 */
class SurgeLogRedactionTest {

    @Test
    fun queryPartIsStripped() {
        assertEquals(
            "http://tracker.example.org/announce.php",
            redactUrlQuery("http://tracker.example.org/announce.php?passkey=SECRET&pid=42"),
        )
    }

    @Test
    fun urlWithoutQueryIsUnchanged() {
        assertEquals(
            "https://tracker.example.org/announce",
            redactUrlQuery("https://tracker.example.org/announce"),
        )
    }

    @Test
    fun everyUrlInAMessageLosesItsQuery() {
        assertEquals(
            "announce ok http://t.example.org/ann next https://t2.example.org/x done",
            redactUrls(
                "announce ok http://t.example.org/ann?passkey=A1 next " +
                    "https://t2.example.org/x?k=2&pid=7 done",
            ),
        )
    }

    @Test
    fun textWithoutUrlsIsUnchanged() {
        val text = "torrent error 42: no such file or directory"
        assertEquals(text, redactUrls(text))
    }
}
