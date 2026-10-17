// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.text

import app.openscanner.engine.pdf.viewer.PdfPageText
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The garbled-text detector (M3 5.2, FR-OCR-008): what counts as junk in a page's own text layer, and what does not. */
class GarbledTextDetectorTest {
    private val english = "The quick brown fox jumps over the lazy dog, and then it rests in the shade."

    @Test
    fun ordinary_english_is_usable() {
        assertThat(GarbledTextDetector.stateOf(english)).isEqualTo(TextLayerState.USABLE)
    }

    @Test
    fun no_text_or_only_blanks_means_the_page_has_no_text_layer() {
        assertThat(GarbledTextDetector.stateOf("")).isEqualTo(TextLayerState.ABSENT)
        assertThat(GarbledTextDetector.stateOf("  \n\t ")).isEqualTo(TextLayerState.ABSENT)
    }

    @Test
    fun replacement_characters_make_a_page_garbled() {
        val text = "��� abc def ghi"

        val report = GarbledTextDetector.report(text)

        assertThat(report.characters).isEqualTo(12)
        assertThat(report.suspicious).isEqualTo(3)
        assertThat(report.signs).contains(GarbleSign.REPLACEMENT)
        assertThat(GarbledTextDetector.stateOf(text)).isEqualTo(TextLayerState.GARBLED)
    }

    @Test
    fun private_use_codes_are_suspicious() {
        val text = " text"

        assertThat(GarbledTextDetector.report(text).signs).contains(GarbleSign.PRIVATE_USE)
        assertThat(GarbledTextDetector.stateOf(text)).isEqualTo(TextLayerState.GARBLED)
    }

    @Test
    fun control_characters_are_suspicious_but_a_tab_or_newline_is_not() {
        assertThat(GarbledTextDetector.report("abc\u0001def ghi").signs).contains(GarbleSign.CONTROL)
        assertThat(GarbledTextDetector.report("abc\tdef\nghi").signs).doesNotContain(GarbleSign.CONTROL)
    }

    @Test
    fun unassigned_code_points_are_suspicious() {
        // U+0378 is unassigned in Unicode.
        assertThat(GarbledTextDetector.report("abc͸def ghi").signs).contains(GarbleSign.UNASSIGNED)
    }

    @Test
    fun cid_placeholders_make_a_page_garbled() {
        val text = "(cid:12)(cid:45)(cid:3)(cid:7)"

        assertThat(GarbledTextDetector.report(text).signs).contains(GarbleSign.CID_CODES)
        assertThat(GarbledTextDetector.stateOf(text)).isEqualTo(TextLayerState.GARBLED)
    }

    @Test
    fun a_single_placeholder_in_long_text_is_not_enough_to_call_the_page_garbled() {
        // Two sentences first: seven placeholder characters in one sentence would be a tenth of it, and that is garbled.
        val text = "$english $english (cid:5)"

        assertThat(GarbledTextDetector.report(text).signs).contains(GarbleSign.CID_CODES)
        assertThat(GarbledTextDetector.stateOf(text)).isEqualTo(TextLayerState.USABLE)
    }

    @Test
    fun a_few_odd_characters_are_too_little_to_judge() {
        assertThat(GarbledTextDetector.stateOf("� ok")).isEqualTo(TextLayerState.USABLE)
    }

    @Test
    fun figures_and_symbols_read_as_usable_text() {
        assertThat(GarbledTextDetector.stateOf("12.50 3.75 total 16.25 EUR")).isEqualTo(TextLayerState.USABLE)
        assertThat(GarbledTextDetector.stateOf("| 4 | 5 | 6 |\n| 7 | 8 | 9 |")).isEqualTo(TextLayerState.USABLE)
    }

    @Test
    fun a_text_that_is_mostly_replacement_is_garbled_at_the_threshold() {
        // Ten suspicious characters among a hundred: exactly the threshold, which counts as garbled.
        val text = "�".repeat(10) + "a".repeat(90)

        assertThat(GarbledTextDetector.report(text).suspiciousShare).isWithin(1e-4f).of(0.1f)
        assertThat(GarbledTextDetector.isGarbled(text)).isTrue()
    }

    @Test
    fun a_page_viewer_text_with_no_characters_is_absent_and_one_with_junk_is_garbled() {
        assertThat(GarbledTextDetector.stateOf(PdfPageText.EMPTY)).isEqualTo(TextLayerState.ABSENT)

        val junk = "�".repeat(12)
        val codes = junk.codePoints().toArray()
        val boxes = FloatArray(codes.size * 4) { 0f }
        assertThat(GarbledTextDetector.stateOf(PdfPageText(codes, boxes))).isEqualTo(TextLayerState.GARBLED)
    }

    @Test
    fun an_empty_report_has_no_suspicious_share() {
        assertThat(GarbledTextDetector.report("   ").suspiciousShare).isEqualTo(0f)
    }
}
