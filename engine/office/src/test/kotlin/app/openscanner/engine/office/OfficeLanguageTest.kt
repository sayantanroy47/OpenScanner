// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The language a written document is tagged with, and the fonts its scripts are set in (A5b-019, A5b-020). */
class OfficeLanguageTest {
    @Test
    fun a_text_read_by_ocr_takes_the_recogniser_language() {
        assertThat(OfficeLanguage.detect("Anything at all", ocrLanguage = "de-DE", deviceTag = "en-GB")).isEqualTo("de-DE")
    }

    @Test
    fun a_script_that_names_another_language_wins_over_the_recogniser_tag() {
        assertThat(OfficeLanguage.detect("मेरा नाम राम है", ocrLanguage = "en-US", deviceTag = "en-US")).isEqualTo("hi")
        assertThat(OfficeLanguage.detect("日本語のテキストです", ocrLanguage = "ja-JP", deviceTag = "en-US")).isEqualTo("ja-JP")
    }

    @Test
    fun a_latin_text_takes_the_device_language_because_latin_is_shared_by_many_languages() {
        assertThat(OfficeLanguage.detect("Hello, this is a plain English letter.", ocrLanguage = null, deviceTag = "en-GB"))
            .isEqualTo("en-GB")
    }

    @Test
    fun a_text_with_no_letters_takes_the_device_language() {
        assertThat(OfficeLanguage.detect("12 345 - 6789", ocrLanguage = null, deviceTag = "fr-FR")).isEqualTo("fr-FR")
    }

    @Test
    fun a_text_with_no_device_language_is_undetermined() {
        assertThat(OfficeLanguage.detect("12 345", ocrLanguage = null, deviceTag = "")).isEqualTo("und")
    }

    @Test
    fun scripts_that_name_their_language_are_mapped_to_it() {
        assertThat(OfficeLanguage.fromScript("मेरा नाम राम है")).isEqualTo("hi")
        assertThat(OfficeLanguage.fromScript("مرحبا بالعالم")).isEqualTo("ar")
        assertThat(OfficeLanguage.fromScript("안녕하세요 여러분")).isEqualTo("ko")
        assertThat(OfficeLanguage.fromScript("ありがとうございます")).isEqualTo("ja")
        assertThat(OfficeLanguage.fromScript("这是一个中文句子")).isEqualTo("zh")
        assertThat(OfficeLanguage.fromScript("Καλημέρα κόσμε")).isEqualTo("el")
    }

    @Test
    fun a_japanese_text_with_kanji_and_kana_is_japanese_not_chinese() {
        assertThat(OfficeLanguage.fromScript("日本語のテキストです")).isEqualTo("ja")
    }

    @Test
    fun cyrillic_is_russian_unless_a_letter_of_another_cyrillic_language_is_there() {
        assertThat(OfficeLanguage.fromScript("Привет, как дела?")).isEqualTo("ru")
        assertThat(OfficeLanguage.fromScript("Привіт, як справи?")).isEqualTo("uk")
    }

    @Test
    fun a_script_the_app_does_not_name_leaves_the_language_to_the_device() {
        assertThat(OfficeLanguage.fromScript("ꦧꦱ꧀ꦪ")).isNull()
    }

    @Test
    fun right_to_left_languages_are_marked_and_the_word_tag_defaults_to_english() {
        assertThat(OfficeLanguage.isRightToLeft("ar")).isTrue()
        assertThat(OfficeLanguage.isRightToLeft("he-IL")).isTrue()
        assertThat(OfficeLanguage.isRightToLeft("hi")).isFalse()
        assertThat(OfficeLanguage.wordTag("und")).isEqualTo("en-US")
        assertThat(OfficeLanguage.wordTag("hi")).isEqualTo("hi")
    }

    @Test
    fun the_fonts_of_a_script_are_named_for_its_complex_and_east_asian_slots() {
        assertThat(OfficeLanguage.fontsFor("hi").complex).isEqualTo("Nirmala UI")
        assertThat(OfficeLanguage.fontsFor("ar-SA").complex).isEqualTo("Arial")
        assertThat(OfficeLanguage.fontsFor("ja").eastAsia).isEqualTo("Yu Gothic")
        assertThat(OfficeLanguage.fontsFor("en-GB")).isEqualTo(OfficeLanguage.ScriptFonts(complex = null, eastAsia = null))
    }

    @Test
    fun persian_and_urdu_are_told_from_arabic_by_their_own_letters() {
        assertThat(OfficeLanguage.fromScript("همایش بین المللی گردشگری")).isEqualTo("fa")
        assertThat(OfficeLanguage.fromScript("یہ ایک اردو جملہ ہے")).isEqualTo("ur")
        assertThat(OfficeLanguage.fromScript("مرحبا بالعالم")).isEqualTo("ar")
    }
}
