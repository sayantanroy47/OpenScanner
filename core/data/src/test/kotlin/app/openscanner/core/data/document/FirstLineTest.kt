// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.document

import app.openscanner.core.database.DocumentTypeCountRow
import app.openscanner.core.database.PageOcrTextRow
import app.openscanner.core.model.DocumentType
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The first line of a document's text (Milestone R, R.5) and the counts of documents by type the library's chips show. */
class FirstLineTest {
    @Test
    fun theFirstNonBlankLineOfTheFirstPageThatHasOneIsTheFirstLine() {
        val line = firstLineOf(listOf("   \n\n", "\n  Lidl, Oranienstraße 12\nTotal 4,20", "Later page"))
        assertThat(line).isEqualTo("Lidl, Oranienstraße 12")
    }

    @Test
    fun blankLinesAreSkippedAndInnerSpacesCollapse() {
        assertThat(firstLineOf(listOf("\n\n\tDear   Ms\t Nair,\nyour lease"))).isEqualTo("Dear Ms Nair,")
    }

    @Test
    fun aLineIsTrimmedToFortyEightCharacters() {
        val long = "a".repeat(60)
        val line = firstLineOf(listOf(long))
        assertThat(line).isEqualTo("a".repeat(48))
        assertThat(line!!.length).isEqualTo(FIRST_LINE_CHARS)
    }

    @Test
    fun aLineIsNotCutInsideASurrogatePair() {
        // The emoji's high surrogate is the 48th unit, so a plain 48-unit cut would keep half of it.
        val line = "a".repeat(47) + "😀 tail"

        assertThat(firstLineOf(listOf(line))).isEqualTo("a".repeat(47))
    }

    @Test
    fun aShortLineIsKeptWhole() {
        assertThat(firstLineOf(listOf("Passport"))).isEqualTo("Passport")
    }

    @Test
    fun aRecognitionFragmentIsPassedOverForTheNextRealLine() {
        assertThat(firstLineOf(listOf("I\n|:\nTenancy agreement"))).isEqualTo("Tenancy agreement")
        assertThat(firstLineOf(listOf("I", "a b"))).isNull()
    }

    @Test
    fun noLineAtAllIsNull() {
        assertThat(firstLineOf(emptyList())).isNull()
        assertThat(firstLineOf(listOf("", "  \n \t "))).isNull()
    }

    @Test
    fun anUpsideDownOrInvertedMarkLineIsNotASubtitle() {
        // A page read upside down or from a skewed scan: the leading ¿ is the artefact, and the line has no title in it (A14-X-A9a-X01).
        assertThat(firstLineOf(listOf("¿snonuquco pasand o ..."))).isNull()
        assertThat(firstLineOf(listOf("¡Hola Lidl!"))).isNull()
    }

    @Test
    fun aLineThatMixesTwoScriptsInOneWordIsNotASubtitle() {
        assertThat(firstLineOf(listOf("Tenancy аgreement"))).isNull()
    }

    @Test
    fun aLineThatIsMostlyMarksAndPunctuationIsNotASubtitle() {
        assertThat(firstLineOf(listOf("~~ | // [] ** abc"))).isNull()
    }

    @Test
    fun aJapaneseOrKoreanWordWithKanaAndKanjiIsOneScript() {
        assertThat(firstLineOf(listOf("東京の領収書"))).isEqualTo("東京の領収書")
    }

    @Test
    fun aJunkLineOnAPageRecognisedAsAGuessIsNotASubtitle() {
        // The shape of these lines passes; the page's own recognition confidence is what rejects them (A14-X-A9a-X01).
        assertThat(firstLineOfRows(listOf(PageOcrTextRow("tha Kaa Amaha fuion", 0.42f)))).isNull()
        assertThat(firstLineOfRows(listOf(PageOcrTextRow("JOSIADE", 0.55f)))).isNull()
        assertThat(firstLineOfRows(listOf(PageOcrTextRow("¿snonuquco pasand o ...", 0.91f)))).isNull()
    }

    @Test
    fun aNormalEnglishLineOnAConfidentPageIsTheSubtitle() {
        assertThat(firstLineOfRows(listOf(PageOcrTextRow("Tenancy agreement", 0.93f)))).isEqualTo("Tenancy agreement")
    }

    @Test
    fun aGuessPageIsPassedOverForTheNextConfidentPage() {
        val line = firstLineOfRows(
            listOf(
                PageOcrTextRow("tha Kaa Amaha fuion", 0.42f),
                PageOcrTextRow("Passport", 0.97f),
            ),
        )
        assertThat(line).isEqualTo("Passport")
    }

    @Test
    fun aPageWithNoRecognitionRecordIsTrustedAsItsOwnTextLayer() {
        // A PDF's text layer has no OCR record, so it is not a guess and is not gated by confidence.
        assertThat(firstLineOfRows(listOf(PageOcrTextRow("Lidl, Oranienstraße 12", null)))).isEqualTo("Lidl, Oranienstraße 12")
    }

    @Test
    fun typeCountsAddTheRowsOfEachTypeAndCountAnUnknownIdAsUnknown() {
        val counts = typeCountsOf(
            listOf(
                DocumentTypeCountRow(docType = "receipt", count = 9),
                DocumentTypeCountRow(docType = "id_card", count = 4),
                DocumentTypeCountRow(docType = "retired_type", count = 2),
                DocumentTypeCountRow(docType = "unknown", count = 3),
            ),
        )
        assertThat(counts).containsExactly(
            DocumentType.RECEIPT,
            9,
            DocumentType.ID_CARD,
            4,
            DocumentType.UNKNOWN,
            5,
        )
    }
}
