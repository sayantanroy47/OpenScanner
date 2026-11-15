// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

import app.openscanner.engine.ocr.UnreadScript
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The decision that a page is in a script the recogniser cannot read (round 4, O2). The lines are what the bundled Latin model made of
 * real pages in the measurement (`R4/reports/O2.json`): text, mean confidence and box length as the pipeline had them.
 */
class ScriptCheckTest {
    private fun line(text: String, confidence: Float, length: Float = 900f) = ScriptCheck.Line(text, confidence, length)

    @Test
    fun a_latin_page_is_read() {
        val lines = listOf(
            line("Rocky Point musicians earn high honors", 0.999f, 498f),
            line("As a result of their musical talents and promise, four Rocky Point High School students", 0.997f),
            line("and Allen Liu have been selected to perform in regional and state festivals this fal They are", 0.826f),
            line("Post", 0.697f, 631f),
        )
        assertThat(ScriptCheck.unreadScript(lines)).isNull()
    }

    @Test
    fun the_dt3_magazine_page_in_japanese_is_unread() {
        // The first lines of text_02 (DT3-S2-05): junk read at about 0.4 to 0.6, and lines with no letter at all.
        val lines = listOf(
            line("QITIP", 0.42f, 481f),
            line("*19-2 7I8. 0UEE3", 0.50f, 888f),
            line("*LEE.BAAAO-TRSOTH.E.(P)", 0.477f, 882f),
            line("", 0f, 437f),
            line("SBO", 0.682f, 350f),
            line("ROS-42!!06", 0.598f, 455f),
            line("\"5STSLS.", 0.476f, 462f),
            line(" ", 0.61f, 462f),
            line("ttt=TOAAEt.", 0.392f, 466f),
            line("L7750", 0.351f, 454f),
            line("-IU!E", 0.568f, 449f),
        )
        assertThat(ScriptCheck.unreadScript(lines)).isEqualTo(UnreadScript.UNKNOWN)
    }

    @Test
    fun a_cyrillic_page_read_as_full_stops_with_high_confidence_is_unread_and_named() {
        val lines = List(8) { line("        .     ", 0.98f) } + line("o", 0.69f, 40f)
        assertThat(ScriptCheck.unreadScript(lines)).isEqualTo(UnreadScript.CYRILLIC)
    }

    @Test
    fun blank_lines_read_with_middling_confidence_are_not_named() {
        // Arabic, Devanagari, Hangul and Han come out the same way, less surely: the page is unread, its script not told.
        val lines = List(8) { line("      .   ", 0.75f) }
        assertThat(ScriptCheck.unreadScript(lines)).isEqualTo(UnreadScript.UNKNOWN)
    }

    @Test
    fun a_form_in_another_script_whose_dates_were_read_is_unread() {
        // The labels are blank lines; the dates and figures are read, but they are a small part of the page's line length.
        val lines = List(14) { line(" ", 0.75f, 300f) } + List(14) { line("12.03.2015", 0.97f, 120f) }
        assertThat(ScriptCheck.unreadScript(lines)).isEqualTo(UnreadScript.UNKNOWN)
    }

    @Test
    fun a_greek_page_is_named() {
        val lines = listOf(
            line("Σμερα τ πρ ρεε πολ γ' αντ πγα στη δουλε με το λεωφορεο", 0.89f),
            line("πη αντ φημςεται για την πλοσια ιστορα της και τα παι της κτρια", 0.90f),
            line("επικοινωνστε με το τμμα προσωπικο.", 0.95f, 400f),
        )
        assertThat(ScriptCheck.unreadScript(lines)).isEqualTo(UnreadScript.GREEK)
    }

    @Test
    fun a_latin_page_with_a_formula_is_not_greek() {
        val lines = listOf(
            line("The area of a circle is π r squared, where r is the radius.", 0.98f),
            line("With r = 2 cm the area is 4π cm2, about 12.57 cm2.", 0.97f),
            line("Use π = 3.14 when no calculator is at hand.", 0.98f),
        )
        assertThat(ScriptCheck.unreadScript(lines)).isNull()
    }

    @Test
    fun a_latin_page_with_two_lines_of_another_script_keeps_its_lines() {
        val english = List(6) { line("This morning it rained heavily, so I took the bus to work. The bus was so crowded", 1f) }
        val lines = english + line("      ", 0.80f, 500f) + line("   ", 0.62f, 300f) + line("Notice", 1f, 120f)
        assertThat(ScriptCheck.unreadScript(lines)).isNull()
    }

    @Test
    fun specks_of_a_background_taken_for_lines_do_not_make_a_receipt_photo_unread() {
        // CORD-like: the receipt's lines read well; the table under it gave many small boxes read as nothing.
        val receipt = List(6) { ScriptCheck.Line("TOTAL 46,634", 0.9f, 300f, 40f) }
        val specks = List(20) { ScriptCheck.Line("", 0f, 80f, 12f) }

        assertThat(ScriptCheck.unreadScript(receipt + specks)).isNull()
        assertThat(ScriptCheck.readShare(receipt + specks)).isWithin(1e-3f).of(0.9f)
    }

    @Test
    fun blank_lines_as_tall_as_the_text_count_against_the_page() {
        // The same count of lines read as full stops at the text's own height is another script, not specks.
        val read = List(4) { ScriptCheck.Line("12.03.2015", 0.97f, 120f, 40f) }
        val blank = List(10) { ScriptCheck.Line("  .  ", 0.8f, 300f, 40f) }

        assertThat(ScriptCheck.unreadScript(read + blank)).isEqualTo(UnreadScript.UNKNOWN)
    }

    @Test
    fun a_latin_page_too_small_to_read_well_is_not_said_to_need_a_language() {
        // A book page photographed from afar: little is read, and unsure, but what is read is lower-case Latin.
        val lines = listOf(
            line("j", 0.55f, 239f), line("", 0f, 237f), line(" ", 0.5f, 234f), line(" e ", 0.39f, 233f),
            line("equm", 0.40f, 226f), line("g aafowoe", 0.53f, 230f), line("  falo v fo,   dao", 0.48f, 230f),
            line("oat te actre", 0.64f, 220f), line("all matia", 0.71f, 210f),
        )
        assertThat(ScriptCheck.readShare(lines)).isLessThan(ScriptCheck.MIN_READ_SHARE)
        assertThat(ScriptCheck.unreadScript(lines)).isNull()
    }

    @Test
    fun words_read_from_a_page_turned_round_are_long_and_letters_of_another_script_are_not() {
        val form = listOf(line("COUPON CODE REGISTRATION FORM", 0.99f), line("TO: KELLI SCRUGGS", 0.98f))
        val junk = listOf(line("od o Gdo eod o od ood o d d", 0.97f), line("d o o o", 0.96f))

        assertThat(ScriptCheck.meanWordLength(form)).isAtLeast(ScriptCheck.TURNED_MIN_WORD_LENGTH)
        assertThat(ScriptCheck.meanWordLength(junk)).isLessThan(ScriptCheck.TURNED_MIN_WORD_LENGTH)
    }

    @Test
    fun one_or_two_lines_are_too_little_to_judge() {
        assertThat(ScriptCheck.unreadScript(listOf(line(" ", 0.9f), line(".", 0.8f)))).isNull()
    }

    @Test
    fun a_table_of_figures_is_read() {
        val lines = List(200) { line("4182.07", 0.999f, 90f) } + List(3) { line("Q1", 0.98f, 30f) }
        assertThat(ScriptCheck.unreadScript(lines)).isNull()
    }

    @Test
    fun a_few_symbols_read_unsure_are_junk_and_a_short_word_is_not() {
        assertThat(ScriptCheck.isJunk(line("+<", 0.49f))).isTrue()
        assertThat(ScriptCheck.isJunk(line("1<3<π", 0.72f))).isTrue()
        assertThat(ScriptCheck.isJunk(line("π", 0.66f))).isTrue()
        // A word, a figure and a sure line are kept, whatever their length.
        assertThat(ScriptCheck.isJunk(line("Total", 0.6f))).isFalse()
        assertThat(ScriptCheck.isJunk(line("27", 0.55f))).isFalse()
        assertThat(ScriptCheck.isJunk(line("$ 4.50", 0.7f))).isFalse()
        assertThat(ScriptCheck.isJunk(line("<<>>", 0.95f))).isFalse()
    }
}
