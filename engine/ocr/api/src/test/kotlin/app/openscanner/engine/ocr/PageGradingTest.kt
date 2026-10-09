// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr

import app.openscanner.core.model.Point
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The page grade's arithmetic (M1 1.21-01); how well it tracks the error rate is `PageQualityEvalTest` in the paddle engine. */
class PageGradingTest {
    private fun word(text: String, confidence: Float) = OcrWord(
        text,
        listOf(Point(0.1f, 0.1f), Point(0.2f, 0.1f), Point(0.2f, 0.12f), Point(0.1f, 0.12f)),
        confidence,
    )

    private fun page(vararg words: OcrWord, sharpness: Float? = 0.9f, userEdited: Boolean = false) = OcrPageResult(
        pageId = "p",
        lines = listOf(OcrLine(words.toList())),
        languageTag = "en",
        engine = "test",
        engineVersion = "1",
        userEdited = userEdited,
        sharpness = sharpness,
    )

    @Test
    fun a_sure_sharp_page_is_an_a_and_needs_no_retake() {
        val report = PageGrading.assess(page(word("Invoice", 0.99f), word("total", 1f), sharpness = 0.95f))!!

        assertThat(report.grade).isEqualTo(QualityGrade.A)
        assertThat(report.retakeSuggested).isFalse()
        assertThat(report.words).isEqualTo(2)
    }

    @Test
    fun an_unsure_page_is_a_d_and_a_retake_is_suggested() {
        val report = PageGrading.assess(page(word("Inv0ice", 0.5f), word("t0tal", 0.55f), sharpness = 0.9f))!!

        assertThat(report.grade).isEqualTo(QualityGrade.D)
        assertThat(report.retakeSuggested).isTrue()
        assertThat(report.uncertainShare).isEqualTo(1f)
    }

    @Test
    fun a_soft_page_grades_lower_than_the_same_page_in_focus() {
        val sure = arrayOf(word("Invoice", 0.99f), word("total", 0.99f))

        val crisp = PageGrading.assess(page(*sure, sharpness = 0.9f))!!
        val soft = PageGrading.assess(page(*sure, sharpness = 0.25f))!!

        assertThat(soft.score).isLessThan(crisp.score)
        assertThat(soft.grade.ordinal).isAtLeast(crisp.grade.ordinal)
    }

    @Test
    fun a_page_that_was_not_measured_is_graded_on_what_the_recogniser_said_alone() {
        val sure = PageGrading.assess(page(word("Invoice", 0.99f), sharpness = null))!!
        val unsure = PageGrading.assess(page(word("Inv0ice", 0.6f), sharpness = null))!!

        assertThat(sure.sharpness).isNull()
        assertThat(sure.grade).isEqualTo(QualityGrade.A)
        assertThat(unsure.grade).isEqualTo(QualityGrade.D)
    }

    @Test
    fun long_words_count_for_more_than_short_ones() {
        // One sure word of ten letters against one unsure word of two: the page is mostly sure.
        val report = PageGrading.assess(page(word("Convention", 0.99f), word("ab", 0.3f), sharpness = 0.9f))!!

        // 10 sure characters and 2 unsure ones: (0.99 x 10 + 0.3 x 2) / 12, and 2 of 12 characters are in a doubtful word.
        assertThat(report.confidence).isGreaterThan(0.85f)
        assertThat(report.uncertainShare).isWithin(0.01f).of(2f / 12f)
    }

    @Test
    fun a_page_with_no_text_or_with_a_persons_own_text_has_no_grade() {
        assertThat(PageGrading.assess(OcrPageResult.empty("p", "en", "test", "1"))).isNull()
        assertThat(PageGrading.assess(page(word("typed", 1f), userEdited = true))).isNull()
        assertThat(PageGrading.assess(page(word("  ", 0.9f)))).isNull()
    }

    @Test
    fun the_bands_run_from_a_to_d_as_the_score_falls() {
        val scores = listOf(1f, 0.9f, 0.75f, 0.6f, 0.45f, 0.2f).map { confidenceFor(it) }
        val grades = scores.map { PageGrading.assess(page(word("word", it), sharpness = null))!!.grade.ordinal }

        assertThat(grades).isInOrder()
        assertThat(grades.first()).isEqualTo(QualityGrade.A.ordinal)
        assertThat(grades.last()).isEqualTo(QualityGrade.D.ordinal)
    }

    /** A confidence that lands near the wanted position in the grade's own range, for a monotonic sweep. */
    private fun confidenceFor(position: Float) = 0.85f + position * 0.14f
}
