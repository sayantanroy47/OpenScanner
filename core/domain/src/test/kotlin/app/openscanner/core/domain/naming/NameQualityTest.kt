// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.naming

import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrWord
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Locale

/** What text may name a document: words the recogniser was sure of, that look like words (review round 3, A9b-001). */
class NameQualityTest {
    private fun page(index: Int, vararg words: Pair<String, Float>): ExtractionPage {
        val line = OcrLine(words.map { (text, confidence) -> OcrWord(text = text, corners = emptyList(), confidence = confidence) })
        return ExtractionPage("page-$index", index, OcrPageResult("page-$index", listOf(line), "en", "test", "1"))
    }

    // ------------------------------------------------------------------ the first line

    @Test
    fun `a first line the recogniser was sure of is a name`() {
        assertThat(NameQuality.firstLineOf(listOf(page(0, "Dear" to 0.95f, "Sam" to 0.9f)))).isEqualTo("Dear Sam")
    }

    @Test
    fun `a first line with a word the recogniser was not sure of is not a name`() {
        // The D2 scan: the words were read at low confidence, and the name came out as "tha Kaa Amaha fuion".
        val unsure = page(0, "tha" to 0.55f, "Kaa" to 0.6f, "Amaha" to 0.7f, "fuion" to 0.5f)
        assertThat(NameQuality.firstLineOf(listOf(unsure))).isNull()
    }

    @Test
    fun `a first line whose words are each above the word bar but whose mean is below 0_9 is not a name`() {
        // A3-004: the same bars as the library's subtitle. 0.82 and 0.88 pass the word bar (0.8) but average 0.85.
        assertThat(NameQuality.firstLineOf(listOf(page(0, "Harbour" to 0.82f, "Services" to 0.88f)))).isNull()
    }

    @Test
    fun `a word of one or two letters is not judged on its confidence`() {
        assertThat(NameQuality.firstLineOf(listOf(page(0, "Rent" to 0.9f, "a" to 0.2f)))).isEqualTo("Rent a")
    }

    @Test
    fun `a first line that is not words is not a name even when the recogniser was sure`() {
        assertThat(NameQuality.firstLineOf(listOf(page(0, "tHa" to 0.95f, "Kaa" to 0.95f)))).isNull()
        assertThat(NameQuality.firstLineOf(listOf(page(0, "Schtrmpfsx" to 0.95f)))).isNull()
    }

    @Test
    fun `the first line is read from the first page, whatever order the pages come in`() {
        val pages = listOf(page(1, "Second" to 0.95f, "page" to 0.95f), page(0, "Lease" to 0.95f, "renewal" to 0.95f))
        assertThat(NameQuality.firstLineOf(pages)).isEqualTo("Lease renewal")
    }

    @Test
    fun `a page with no words has no first line`() {
        assertThat(NameQuality.firstLineOf(emptyList())).isNull()
        assertThat(NameQuality.firstLineOf(listOf(page(0)))).isNull()
    }

    // ------------------------------------------------------------------ words

    @Test
    fun `words that a person writes are words`() {
        assertThat(NameQuality.isWordLike("Rechnung")).isTrue()
        assertThat(NameQuality.isWordLike("Kaa")).isTrue()
        assertThat(NameQuality.isWordLike("JOSIADE")).isTrue()
        assertThat(NameQuality.isWordLike("McDonald")).isTrue()
        assertThat(NameQuality.isWordLike("GmbH")).isTrue()
        assertThat(NameQuality.isWordLike("Ltd")).isTrue()
        assertThat(NameQuality.isWordLike("Ärztekammer")).isTrue()
        assertThat(NameQuality.isWordLike("Müller-Lüdenscheid")).isTrue()
        assertThat(NameQuality.isWordLike("don't")).isTrue()
        assertThat(NameQuality.isWordLike("strengths")).isTrue()
    }

    @Test
    fun `a word in one script that is Cyrillic or Greek is a word`() {
        assertThat(NameQuality.isWordLike("Счёт")).isTrue() // Счёт
        assertThat(NameQuality.isWordLike("Ελληνικά")).isTrue() // Ελληνικά
    }

    @Test
    fun `a word with mixed case, a triple letter, a long run of consonants or no vowel is not a word`() {
        assertThat(NameQuality.isWordLike("tHa")).isFalse()
        assertThat(NameQuality.isWordLike("Baaadf")).isFalse()
        assertThat(NameQuality.isWordLike("Schtrmpfsx")).isFalse()
        assertThat(NameQuality.isWordLike("Xzqrt")).isFalse()
    }

    @Test
    fun `a Latin word with a Cyrillic letter in it is a misread, not a word`() {
        assertThat(NameQuality.isWordLike("Мoscow")).isFalse() // Мoscow, the M is Cyrillic
    }

    @Test
    fun `a line is wordy when each word of three letters or more is, and an abbreviation without a long word still passes`() {
        assertThat(NameQuality.isWordyLine("Acme Ltd")).isTrue()
        assertThat(NameQuality.isWordyLine("BP AG")).isTrue()
        assertThat(NameQuality.isWordyLine("Total due 240.00")).isTrue()
        assertThat(NameQuality.isWordyLine("Acme tHa")).isFalse()
    }

    // ------------------------------------------------------------------ the template uses the same rule

    @Test
    fun `a first line that is not words cannot be used by the template`() {
        assertThat(NamingTemplate.isUsableFirstLine("tHe Invoice")).isFalse()
        val facts = NamingFacts(date = null, firstLine = "tHe Invoice")
        assertThat(NamingTemplate.render("{firstline}", facts, Locale.UK)).isNull()
    }

    @Test
    fun `a first line that is words still names the document`() {
        assertThat(NamingTemplate.isUsableFirstLine("Dear tenant")).isTrue()
        assertThat(NamingTemplate.render("{firstline}", NamingFacts(firstLine = "Dear tenant"), Locale.UK)).isEqualTo("Dear tenant")
    }

    @Test
    fun `german compounds that triple a consonant are words, and a tripled vowel still is not`() {
        assertThat(NameQuality.isWordLike("Schifffahrt")).isTrue()
        assertThat(NameQuality.isWordLike("Brennnessel")).isTrue()
        assertThat(NameQuality.isWordLike("Schwimmmeister")).isTrue()
        assertThat(NameQuality.isWordLike("Baaadf")).isFalse()
        assertThat(NamingTemplate.isUsableFirstLine("Schifffahrt GmbH")).isTrue()
    }
}
