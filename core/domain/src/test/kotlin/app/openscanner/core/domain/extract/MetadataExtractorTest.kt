// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.extract

import app.openscanner.engine.ocr.OcrPageResult
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate
import java.util.Locale

class MetadataExtractorTest {
    private val gb = Locale.forLanguageTag("en-GB")
    private val us = Locale.forLanguageTag("en-US")

    private fun page(vararg lines: Pair<String, Float>, index: Int = 0): ExtractionPage {
        var top = 0.02f
        val made = lines.map { (text, height) -> ocrLine(text, top, height).also { top += height + 0.02f } }
        return ExtractionPage("p$index", index, OcrPageResult("p$index", made, "en", "test", "1"))
    }

    private fun extract(vararg pages: ExtractionPage, locale: Locale = gb) =
        MetadataExtractor.extract(pages.toList(), locale, EVAL_TODAY)

    private fun sample(id: String): EvalSample = EvalSamples.load().single { it.id == id }

    // ------------------------------------------------------------------ the fixture, end to end

    @Test
    fun `an invoice with a letterhead gives its date, issuer and title`() {
        val s = sample("invoice-uk-acme")
        val result = extract(s.page, locale = s.locale)
        assertThat(result.date).isEqualTo(LocalDate.of(2026, 3, 14))
        assertThat(result.issuer).isEqualTo("Acme Ltd")
        assertThat(result.title).isEqualTo("Invoice INV-1042")
    }

    @Test
    fun `every kept value is grounded, its literal is on the page inside its box, and its date parses to its value`() {
        var kept = 0
        EvalSamples.load().forEach { s ->
            val result = extract(s.page, locale = s.locale)
            result.fields.values.forEach { field ->
                kept++
                assertThat(Grounding.literalAt(s.page.text, field.box, field.literal)).isTrue()
                if (field.field == MetadataField.DATE) {
                    assertThat(DateParser.parseWhole(field.literal, s.locale, EVAL_TODAY)).isEqualTo(LocalDate.parse(field.value))
                } else {
                    assertThat(Grounding.derivedFrom(field.value, field.literal)).isTrue()
                }
            }
        }
        assertThat(kept).isGreaterThan(30)
    }

    @Test
    fun `every kept value is at least the confidence threshold`() {
        EvalSamples.load().forEach { s ->
            extract(s.page, locale = s.locale).fields.values.forEach { field ->
                assertThat(field.confidence).isAtLeast(MetadataExtractor.MIN_CONFIDENCE)
            }
        }
    }

    // ------------------------------------------------------------------ dates

    @Test
    fun `a labelled date is preferred to an unlabelled one, and a body date is not the document's`() {
        val result = extract(
            page(
                "Acme Ltd" to 0.045f,
                "Date: 10 August 2026" to 0.025f,
                "As we discussed on 3 May 2020 the terms stand." to 0.025f,
            ),
        )
        assertThat(result.date).isEqualTo(LocalDate.of(2026, 8, 10))
    }

    @Test
    fun `a due date and a birth date are not kept as the document date`() {
        val result = extract(page("Acme Ltd" to 0.045f, "Due date 30/06/2026" to 0.025f, "Date of birth 04 AUG 1984" to 0.025f))
        assertThat(result.date).isNull()
        assertThat(result.fields).doesNotContainKey(MetadataField.DATE)
    }

    @Test
    fun `an ambiguous date is kept with less confidence than an unambiguous one`() {
        val ambiguous = extract(page("Invoice date: 03/04/2026" to 0.03f), locale = gb).fields[MetadataField.DATE]!!
        val certain = extract(page("Invoice date: 25/04/2026" to 0.03f), locale = gb).fields[MetadataField.DATE]!!
        assertThat(ambiguous.confidence).isLessThan(certain.confidence)
        assertThat(ambiguous.value).isEqualTo("2026-04-03")
    }

    @Test
    fun `an ambiguous date is read in the order of the locale`() {
        assertThat(extract(page("Invoice date: 03/04/2026" to 0.03f), locale = us).date).isEqualTo(LocalDate.of(2026, 3, 4))
    }

    @Test
    fun `an impossible date is never kept, and nothing is invented in its place`() {
        val result = extract(page("Acme Ltd" to 0.045f, "Invoice date 31/02/2026" to 0.03f))
        assertThat(result.date).isNull()
    }

    @Test
    fun `a date on a later page is read, with the page it came from`() {
        val first = page("Acme Ltd" to 0.045f, "Notes on the scheme" to 0.03f)
        val second = page("Invoice date: 14/03/2026" to 0.03f, index = 1)
        val field = extract(first, second).fields.getValue(MetadataField.DATE)
        assertThat(field.pageIndex).isEqualTo(1)
        assertThat(field.pageId).isEqualTo("p1")
    }

    // ------------------------------------------------------------------ issuers

    @Test
    fun `a company word at the top of the first page names the issuer`() {
        val result = extract(page("Müller & Söhne GmbH" to 0.03f, "Rechnung Nr. 2026-77" to 0.03f))
        assertThat(result.issuer).isEqualTo("Müller & Söhne GmbH")
    }

    @Test
    fun `a line that names a document kind is never the issuer`() {
        val result = extract(page("PASSPORT / REISEPASS" to 0.045f, "Surname EXAMPLE" to 0.025f))
        assertThat(result.issuer).isNull()
        assertThat(result.title).isEqualTo("PASSPORT / REISEPASS")
    }

    @Test
    fun `a company whose name starts with a kind word is the issuer when it has a company suffix`() {
        val result = extract(page("Insurance Partners Ltd" to 0.045f, "Policy renewal" to 0.025f))
        assertThat(result.issuer).isEqualTo("Insurance Partners Ltd")
    }

    @Test
    fun `an address names the issuer when nothing on the page does`() {
        val result = extract(page("contact sales@brisk-bakes.com for orders" to 0.03f, "Bread list" to 0.03f))
        assertThat(result.issuer).isEqualTo("Brisk Bakes")
        assertThat(result.fields.getValue(MetadataField.ISSUER).confidence).isLessThan(0.7f)
    }

    @Test
    fun `a personal mail provider's address names nobody`() {
        val result = extract(page("reply to jane.doe@gmail.com" to 0.03f))
        assertThat(result.issuer).isNull()
    }

    @Test
    fun `a sentence that happens to contain a company word is not an issuer`() {
        val result = extract(page("Please send the form to the office today as usual and thank you for your help with it" to 0.03f))
        assertThat(result.issuer).isNull()
    }

    @Test
    fun `a line with a phone number is not an issuer`() {
        val result = extract(page("Harbour Services Ltd 0207 123 456" to 0.045f))
        assertThat(result.issuer).isNull()
    }

    // ------------------------------------------------------------------ titles

    @Test
    fun `a subject line gives the title, without its label`() {
        val result = extract(page("Acme Ltd" to 0.045f, "Subject: Lease renewal" to 0.025f))
        assertThat(result.title).isEqualTo("Lease renewal")
        assertThat(result.fields.getValue(MetadataField.TITLE).confidence).isAtLeast(0.8f)
    }

    @Test
    fun `a document kind at the top gives the title`() {
        val result = extract(page("Warranty certificate" to 0.035f, "Kettle Pro" to 0.025f))
        assertThat(result.title).isEqualTo("Warranty certificate")
    }

    @Test
    fun `a line that is a date is not a title`() {
        val result = extract(page("Invoice date: 14/03/2026" to 0.03f))
        assertThat(result.title).isNull()
    }

    @Test
    fun `a text with no document kind and no subject has no title`() {
        val result = extract(page("Milk and bread" to 0.03f, "Eggs" to 0.03f))
        assertThat(result.title).isNull()
    }

    // ------------------------------------------------------------------ the whole result

    @Test
    fun `the first line of the first page is kept for the firstline token`() {
        val result = extract(page("  Harbour   Services  " to 0.03f, "Second line" to 0.03f))
        assertThat(result.firstLine).isEqualTo("Harbour Services")
    }

    @Test
    fun `an unsure first line is passed over for the first line the recogniser was sure of`() {
        // A3-004: junk lines from a photographed flyer reached a mean confidence of 0.876.
        fun line(text: String, confidence: Float) =
            ocrLine(text, 0.02f).let { it.copy(words = it.words.map { word -> word.copy(confidence = confidence) }) }
        val page = ExtractionPage(
            "p0",
            0,
            OcrPageResult(
                "p0",
                listOf(line("tha Kaa Amaha fuion", 0.87f), line("I", 0.99f), line("Harbour Services", 0.93f)),
                "en",
                "test",
                "1",
            ),
        )
        assertThat(extract(page).firstLine).isEqualTo("Harbour Services")
        assertThat(trustedLineText(line("Tenancy agreement", 0.85f))).isNull()
        assertThat(trustedLineText(line("Tenancy agreement", 0.9f))).isEqualTo("Tenancy agreement")
    }

    @Test
    fun `a document with no text gives no values and no first line`() {
        val result = extract(page())
        assertThat(result.fields).isEmpty()
        assertThat(result.firstLine).isNull()
        assertThat(result.date).isNull()
        assertThat(result.issuer).isNull()
        assertThat(result.title).isNull()
    }

    @Test
    fun `the pages may come in any order and the first page still decides the letterhead`() {
        val second = page("Other Corp Ltd" to 0.045f, index = 1)
        val first = page("Acme Ltd" to 0.045f)
        val result = extract(second, first)
        assertThat(result.issuer).isEqualTo("Acme Ltd")
    }
}
