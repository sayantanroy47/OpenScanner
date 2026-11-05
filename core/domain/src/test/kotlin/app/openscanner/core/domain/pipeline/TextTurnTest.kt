// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pipeline

import app.openscanner.core.model.Point
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrWord
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The turn a page needs, from the way its text ran when it was read (A3-001, round 3). */
class TextTurnTest {
    private fun result(turn: Int, words: Int, confidence: Float) = OcrPageResult(
        pageId = "p",
        lines = listOf(
            OcrLine(
                List(words) { i ->
                    OcrWord("word$i", listOf(Point(0f, 0f), Point(0.1f, 0f), Point(0.1f, 0.02f), Point(0f, 0.02f)), confidence)
                },
            ),
        ),
        languageTag = "en",
        engine = "test",
        engineVersion = "1",
        textTurn = turn,
    )

    @Test
    fun an_upside_down_page_read_surely_needs_a_half_turn() {
        assertThat(TextTurn.correctionOf(result(180, 30, 0.97f))).isEqualTo(180)
    }

    @Test
    fun text_read_downwards_needs_a_quarter_turn_anticlockwise() {
        // Text running down the picture: the page was turned a quarter clockwise, so it goes back by three quarters clockwise.
        assertThat(TextTurn.correctionOf(result(90, 30, 0.97f))).isEqualTo(270)
        assertThat(TextTurn.correctionOf(result(270, 30, 0.97f))).isEqualTo(90)
    }

    @Test
    fun an_upright_page_or_an_unsure_reading_needs_nothing() {
        assertThat(TextTurn.correctionOf(result(0, 30, 0.97f))).isNull()
        // A page in a script the model does not have: nonsense, whichever way it was read.
        assertThat(TextTurn.correctionOf(result(180, 30, 0.6f))).isNull()
        // Too little text to go on.
        assertThat(TextTurn.correctionOf(result(180, 4, 0.99f))).isNull()
    }
}
