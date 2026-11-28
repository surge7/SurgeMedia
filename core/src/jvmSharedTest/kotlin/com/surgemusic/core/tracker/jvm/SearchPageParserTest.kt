package com.surgemusic.core.tracker.jvm

import com.surgemusic.core.model.SizeParser
import com.surgemusic.core.tracker.TrackerError
import com.surgemusic.core.tracker.TrackerErrorKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SearchPageParserTest {

    private fun fixture(): String =
        javaClass.getResource("/fixtures/search_two_rows.html")!!.readText()

    @Test fun parsesAllRows() {
        val page = SearchPageParser.parse(fixture(), start = 0)
        assertEquals(2, page.rows.size)
        assertEquals(0, page.start)
        val first = page.rows[0]
        assertEquals(6918919L, first.topicId)
        assertEquals(
            "Pink Floyd - Meddle (2016 Remix) [2026, Remaster] - 1971/2016/2026, FLAC (tracks), lossless",
            first.title,
        )
        assertEquals(134L, first.forumId)
        assertEquals("Неофициальные сборники и ремастеринги (lossless)", first.forumName)
        // live markup carries exact bytes in data-ts_text — no unit parsing needed
        assertEquals(254391132L, first.sizeBytes)
        assertEquals(9, first.seeds)
        assertEquals(1, first.leechs)
        assertEquals("6-Окт-26", first.dateText)
        val second = page.rows[1]
        assertEquals(6918740L, second.topicId)
        assertEquals(
            "Pink Floyd - Live from the Oakland–Alameda County Coliseum [2026, Remaster] - 1977/2009/2026, FLAC (tracks), lossless",
            second.title,
        )
        assertEquals(644668133L, second.sizeBytes)
        assertEquals(11, second.seeds)
        assertEquals(1, second.leechs)
        assertEquals("5-Окт-26", second.dateText)
    }

    @Test fun fallsBackToSizeTextWhenDataAttrMissing() {
        // older/mirror markup without data-ts_text: parse the visible "242.6 МБ"-style text
        val html = """
            <html><body><table id="tor-tbl"><tbody>
            <tr class="tCenter">
              <td class="row4 f-name-col"><div class="f-name"><a href="tracker.php?f=9">Музыка (MP3)</a></div></td>
              <td class="row4 t-title-col"><div class="t-title"><a class="tLink tt-text" href="viewtopic.php?t=42">Some Album (MP3)</a></div></td>
              <td class="row4 small nowrap tor-size"><a class="tr-dl" href="dl.php?t=42">742.32&nbsp;МБ ↓</a></td>
              <td class="row4 nowrap"><b class="seedmed">3</b></td>
              <td class="row4 leechmed bold">0</td>
              <td class="row4 small">1-Янв-26</td>
            </tr>
            </tbody></table></body></html>
        """.trimIndent()
        val page = SearchPageParser.parse(html, start = 0)
        assertEquals(1, page.rows.size)
        assertEquals(SizeParser.parseBytes("742.32 МБ"), page.rows[0].sizeBytes)
        assertEquals(42L, page.rows[0].topicId)
        assertEquals(3, page.rows[0].seeds)
        assertEquals(0, page.rows[0].leechs)
    }

    @Test fun loginFormPageThrowsAuth() {
        val err = assertFailsWith<TrackerError> {
            SearchPageParser.parse("""<html><form id="frm-login" action="login.php"></form></html>""", start = 0)
        }
        assertEquals(TrackerErrorKind.AUTH, err.kind)
    }

    @Test fun unknownMarkupThrowsParseErrorNamingSelector() {
        val err = assertFailsWith<TrackerError> { SearchPageParser.parse("<html><body>garbage</body></html>", start = 0) }
        assertEquals(TrackerErrorKind.PARSE, err.kind)
        assertTrue(err.selector.isNullOrEmpty().not())
    }

    @Test fun topicIdFallbackIgnoresStartPaginationParameter() {
        // data-topic_id missing: the href fallback must not eat "start=100"'s tail as the
        // topic id (the unanchored t=(\d+) matched star*t=100*); the ?/& anchor skips it
        // and reads the real t=.
        val html = """
            <html><body><table id="tor-tbl"><tbody>
            <tr><td><a class="tt-text" href="viewtopic.php?start=100&t=6918919">Album (FLAC)</a></td></tr>
            </tbody></table></body></html>
        """.trimIndent()
        val page = SearchPageParser.parse(html, start = 100)
        assertEquals(1, page.rows.size)
        assertEquals(6918919L, page.rows[0].topicId)
    }

    @Test fun emptySearchMarkerYieldsEmptyPage() {
        // rutracker keeps #tor-tbl (headers only) on legitimately empty searches and
        // marks them with "Ничего не найдено" — a valid empty page, not an error.
        val html = """
            <html><body><table id="tor-tbl"><thead><tr><th>Тема</th></tr></thead><tbody></tbody></table>
            <p>Ничего не найдено</p></body></html>
        """.trimIndent()
        val page = SearchPageParser.parse(html, start = 0)
        assertEquals(0, page.rows.size)
    }

    @Test fun emptyTableWithoutNoResultsMarkerThrowsParse() {
        // #tor-tbl rendered but zero rows parsed and no "не найдено" marker (covers both the
        // current "Не найдено" and the legacy "Ничего не найдено" phrasings) — the row
        // selectors matched nothing (markup changed); must not pass as "no results".
        val html = """
            <html><body><table id="tor-tbl"><thead><tr><th>Тема</th></tr></thead><tbody></tbody></table></body></html>
        """.trimIndent()
        val err = assertFailsWith<TrackerError> { SearchPageParser.parse(html, start = 0) }
        assertEquals(TrackerErrorKind.PARSE, err.kind)
        assertTrue(err.selector!!.contains("#tor-tbl"))
    }

    @Test fun currentEmptyMarkerNeNaydenoYieldsEmptyPage() {
        // rutracker's zero-result page (verified live 2026-11-28 on a valid start multiple):
        // #tor-tbl keeps its headers and the tbody holds a single "Не найдено" colspan row —
        // a valid empty page, not the "0 rows parsed" markup error the old marker missed.
        val html = """
            <html><body><table id="tor-tbl"><thead><tr><th>Тема</th></tr></thead>
            <tbody><tr><td colspan="10"> Не найдено</td></tr></tbody></table></body></html>
        """.trimIndent()
        val page = SearchPageParser.parse(html, start = 50)
        assertEquals(0, page.rows.size)
        assertEquals(50, page.start)
    }

    @Test fun badRequestStartPageThrowsDistinctParseError() {
        // rutracker rejects a `start` offset that isn't a multiple of its page size (50) with
        // a 40-byte "Ошибочный запрос: недопустимый start" body (verified 2026-11-28:
        // start=2/25 rejected, start=50/100 OK) — name that cause, not "table not found".
        val err = assertFailsWith<TrackerError> {
            SearchPageParser.parse("Ошибочный запрос: недопустимый start [2]", start = 2)
        }
        assertEquals(TrackerErrorKind.PARSE, err.kind)
        assertEquals(
            "tracker rejected the search offset — start must be a multiple of the page size (50)",
            err.message,
        )
    }
}
