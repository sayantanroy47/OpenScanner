// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr

import app.openscanner.core.model.Point
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OcrHighlightsTest {
    private fun word(text: String, x: Float, line: Int, boxed: Boolean = true) = OcrWord(
        text,
        if (boxed) {
            listOf(Point(x, 0.1f), Point(x + 0.1f, 0.1f), Point(x + 0.1f, 0.12f), Point(x, 0.12f))
        } else {
            emptyList()
        },
        0.9f,
        line,
        0,
    )

    private val page = OcrPageResult(
        pageId = "p",
        languageTag = "fr",
        engine = "test",
        engineVersion = "1",
        lines = listOf(
            OcrLine(listOf(word("Résumé", 0.1f, 0), word("Invoices", 0.3f, 0), word("5551234", 0.5f, 0))),
            OcrLine(listOf(word("Total", 0.1f, 1), word("INVOICE", 0.3f, 1, boxed = false))),
        ),
    )

    @Test
    fun case_and_accents_are_ignored_like_the_index_ignores_them() {
        assertThat(OcrHighlights.matching(page, listOf("resume"))).containsExactly(OcrSelection.WordRef(0, 0))
    }

    @Test
    fun a_term_matches_inside_a_longer_word() {
        assertThat(OcrHighlights.matching(page, listOf("1234"))).containsExactly(OcrSelection.WordRef(0, 2))
    }

    @Test
    fun a_plural_in_the_query_finds_the_singular_on_the_page() {
        // "INVOICE" has no box, so only the boxed "Invoices" is returned: a word with nowhere to draw is not marked.
        assertThat(OcrHighlights.matching(page, listOf("invoice"))).containsExactly(OcrSelection.WordRef(0, 1))
        assertThat(OcrHighlights.matching(page, listOf("invoices"))).containsExactly(OcrSelection.WordRef(0, 1))
    }

    @Test
    fun an_empty_query_marks_nothing() {
        assertThat(OcrHighlights.matching(page, emptyList())).isEmpty()
        assertThat(OcrHighlights.matching(page, listOf(" "))).isEmpty()
    }
}
