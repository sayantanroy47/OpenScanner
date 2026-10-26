// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.document

import app.openscanner.core.database.DocumentTypeCountRow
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
