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
    fun a_page_mostly_in_a_script_the_pack_does_not_read_has_no_grade() {
        // An English pack that read Cyrillic letters: the page was not read by the pack, so there is no grade to give.
        val report = PageGrading.assess(page(word("привет", 0.4f), word("мир", 0.4f), word("ok", 0.9f), sharpness = 0.9f))

        assertThat(report).isNull()
    }

    @Test
    fun a_page_in_the_packs_own_script_keeps_its_grade() {
        val english = PageGrading.assess(page(word("Invoice", 0.5f), sharpness = 0.9f))
        val japanese = PageGrading.assess(
            page(word("請求書", 0.5f), sharpness = 0.9f).copy(languageTag = "ja-JP"),
        )

        assertThat(english!!.grade).isEqualTo(QualityGrade.D)
        assertThat(japanese!!.grade).isEqualTo(QualityGrade.D)
    }

    @Test
    fun a_mostly_latin_page_with_a_few_foreign_words_still_has_a_grade() {
        val report = PageGrading.assess(page(word("Invoice", 0.99f), word("total", 0.99f), word("привет", 0.99f), sharpness = 0.95f))

        assertThat(report).isNotNull()
    }

    @Test
    fun a_language_the_table_does_not_name_is_graded_as_before() {
        val report = PageGrading.assess(page(word("привет", 0.99f), sharpness = 0.95f).copy(languageTag = "xx"))

        assertThat(report).isNotNull()
    }

    @Test
    fun the_bands_run_from_a_to_d_as_the_score_falls() {
        val scores = listOf(1f, 0.9f, 0.75f, 0.6f, 0.45f, 0.2f).map { confidenceFor(it) }
        val grades = scores.map { PageGrading.assess(page(word("word", it), sharpness = null))!!.grade.ordinal }

        assertThat(grades).isInOrder()
        assertThat(grades.first()).isEqualTo(QualityGrade.A.ordinal)
        assertThat(grades.last()).isEqualTo(QualityGrade.D.ordinal)
    }

    // ---- another alphabet read by the Latin recogniser (A3-010)

    /** A page of [lines], each a list of (text, confidence) words, read with [languageTag]. */
    private fun read(vararg lines: List<Pair<String, Float>>, languageTag: String = "en") = OcrPageResult(
        pageId = "p",
        lines = lines.mapIndexed { index, line ->
            OcrLine(line.map { (text, confidence) -> word(text, confidence).copy(lineIndex = index) })
        },
        languageTag = languageTag,
        engine = "test",
        engineVersion = "1",
        sharpness = 0.6f,
    )

    // What the Latin model read on a photographed Persian price list (Mendeley 498, audit3 IMPL-B13a).
    private val persian = arrayOf(
        listOf("Ulay" to 0.55f, "FF,900" to 0.6f, "54590" to 0.58f),
        listOf("olay" to 0.52f, "P,159." to 0.57f),
        listOf("A/PF" to 0.54f, "ulp" to 0.6f, "VA4" to 0.5f),
        listOf("1AV1Y/.16516" to 0.66f, "qV/.T/9" to 0.62f),
    )

    @Test
    fun a_persian_page_read_in_latin_letters_says_another_alphabet_and_suggests_no_retake() {
        val report = PageGrading.assess(read(*persian))!!

        assertThat(report.otherScript).isTrue()
        assertThat(report.retakeSuggested).isFalse()
        // The grade is still worked out; only the suggestion changes.
        assertThat(report.grade).isEqualTo(QualityGrade.D)
    }

    @Test
    fun a_blurred_latin_page_is_not_another_alphabet_and_still_suggests_a_retake() {
        // Blur mixes 0 and 1 into Latin words; those do not count as the other alphabet's digits.
        val report = PageGrading.assess(
            read(
                listOf("Inv0ice" to 0.55f, "t0tal" to 0.6f, "1ine" to 0.5f),
                listOf("dacove" to 0.58f, "simpie" to 0.62f, "presemt" to 0.6f),
                listOf("Tuesdayevewbde" to 0.5f, "co" to 0.66f),
            ),
        )!!

        assertThat(report.otherScript).isFalse()
        assertThat(report.retakeSuggested).isTrue()
    }

    @Test
    fun a_sure_receipt_with_product_codes_is_not_another_alphabet() {
        val report = PageGrading.assess(
            read(
                listOf("HPL754DR" to 0.97f, "LUNCH" to 0.99f, "BOX" to 0.99f),
                listOf("5003-Chokoreto" to 0.96f, "Rp35.000" to 0.98f),
                listOf("2.00ITEMS" to 0.97f, "SUBTOTAL" to 0.99f, "56,000" to 0.99f),
            ),
        )!!

        assertThat(report.otherScript).isFalse()
    }

    @Test
    fun the_other_alphabet_rule_needs_a_latin_pack_and_a_few_words() {
        // Measured only on the Latin recogniser's output: a Cyrillic pack's words are not judged by it.
        val cyrillicPack = PageGrading.assess(read(*persian, languageTag = "ru"))
        // Two words are too little to tell a script by.
        val tiny = PageGrading.assess(read(listOf("bo16" to 0.55f, "75m6" to 0.6f)))!!

        assertThat(cyrillicPack?.otherScript ?: false).isFalse()
        assertThat(tiny.otherScript).isFalse()
        assertThat(tiny.retakeSuggested).isTrue()
    }

    @Test
    fun a_page_found_to_be_in_an_unread_script_says_another_alphabet_and_suggests_no_retake() {
        // The recogniser keeps no words of such a page (round 4, O2); the review still offers the page's language.
        val unread = OcrPageResult.empty("p", "en", "paddleocr", "5").copy(unreadScript = UnreadScript())
        val report = PageGrading.assess(unread)!!

        assertThat(report.otherScript).isTrue()
        assertThat(report.retakeSuggested).isFalse()
    }

    /** A confidence that lands near the wanted position in the grade's own range, for a monotonic sweep. */
    private fun confidenceFor(position: Float) = 0.85f + position * 0.14f
}
