// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class LibraryFormatsTest {
    private val record = LibraryRecord(
        id = "doc1",
        title = "Invoice, \"March\"",
        created = "2025-10-12T12:00:00Z",
        updated = "2025-10-12T12:00:00Z",
        folder = "Work/Bills",
        tags = listOf("tax", "2025"),
        color = "SAGE",
        pinned = true,
        kind = "scan",
        pages = 2,
        documentType = "receipt",
        fields = linkedMapOf("date" to "2025-10-12", "issuer" to "ACME; Ltd"),
        ocr = listOf(OcrPageText(page = 1, text = "Total 10,00\nthanks")),
    )

    @Test
    fun csvCellsThatASpreadsheetWouldRunAsFormulasAreWrittenAsText() {
        val risky = record.copy(title = "=HYPERLINK(\"http://x\")")
        assertThat(LibraryCsv.row(risky)).startsWith("doc1,\"'=HYPERLINK(\"\"http://x\"\")\",")
        assertThat(LibraryCsv.row(record.copy(tags = listOf("-tag")))).contains(",'-tag,")
    }

    @Test
    fun csvHeaderNamesTheColumnsInOrder() {
        assertThat(LibraryCsv.HEADER).isEqualTo("id,title,created,updated,folder,tags,color,pages,fields")
    }

    @Test
    fun csvRowQuotesOnlyWhatNeedsIt() {
        assertThat(LibraryCsv.row(record)).isEqualTo(
            "doc1,\"Invoice, \"\"March\"\"\",2025-10-12T12:00:00Z,2025-10-12T12:00:00Z,Work/Bills,tax;2025,SAGE,2," +
                "date=2025-10-12;issuer=ACME; Ltd\r\n",
        )
    }

    @Test
    fun csvEscapesCommasQuotesAndLineBreaks() {
        assertThat(LibraryCsv.escape("plain")).isEqualTo("plain")
        assertThat(LibraryCsv.escape("a,b")).isEqualTo("\"a,b\"")
        assertThat(LibraryCsv.escape("say \"hi\"")).isEqualTo("\"say \"\"hi\"\"\"")
        assertThat(LibraryCsv.escape("line one\nline two")).isEqualTo("\"line one\nline two\"")
        assertThat(LibraryCsv.escape("carriage\rreturn")).isEqualTo("\"carriage\rreturn\"")
    }

    @Test
    fun csvEmptyOptionalColumnsAreEmptyNotNull() {
        val bare = record.copy(folder = null, tags = emptyList(), color = null, fields = emptyMap())
        assertThat(LibraryCsv.row(bare)).isEqualTo(
            "doc1,\"Invoice, \"\"March\"\"\",2025-10-12T12:00:00Z,2025-10-12T12:00:00Z,,,,2,\r\n",
        )
    }

    @Test
    fun elementIsOneJsonObjectWithTheDocumentsFields() {
        val parsed = Json.parseToJsonElement(LibraryJson.element(record)).jsonObject
        assertThat(parsed.getValue("id").jsonPrimitive.content).isEqualTo("doc1")
        assertThat(parsed.getValue("title").jsonPrimitive.content).isEqualTo("Invoice, \"March\"")
        assertThat(parsed.getValue("folder").jsonPrimitive.content).isEqualTo("Work/Bills")
        assertThat(parsed.getValue("tags").jsonArray.map { it.jsonPrimitive.content }).containsExactly("tax", "2025").inOrder()
        assertThat(parsed.getValue("pinned").jsonPrimitive.content).isEqualTo("true")
        assertThat(parsed.getValue("pages").jsonPrimitive.content).isEqualTo("2")
        assertThat(parsed.getValue("fields").jsonObject.getValue("issuer").jsonPrimitive.content).isEqualTo("ACME; Ltd")
        val page = parsed.getValue("ocr").jsonArray.single().jsonObject
        assertThat(page.getValue("page").jsonPrimitive.content).isEqualTo("1")
        assertThat(page.getValue("text").jsonPrimitive.content).isEqualTo("Total 10,00\nthanks")
    }

    @Test
    fun missingFolderIsWrittenAsNullNotDropped() {
        val parsed = Json.parseToJsonElement(LibraryJson.element(record.copy(folder = null))).jsonObject
        assertThat(parsed.getValue("folder")).isEqualTo(JsonNull)
    }

    @Test
    fun documentFileIsPrettyPrintedWithTheSameKeys() {
        val pretty = LibraryJson.document(record)
        assertThat(pretty).contains("\n")
        assertThat(Json.parseToJsonElement(pretty).jsonObject.keys).isEqualTo(
            Json.parseToJsonElement(LibraryJson.element(record)).jsonObject.keys,
        )
    }

    @Test
    fun libraryJsonIsAnArrayOfTheSameObjects() {
        val other = record.copy(id = "doc2", title = "Second")
        val parsed = Json.parseToJsonElement(LibraryJson.array(listOf(record, other)))
        val items: JsonArray = parsed as JsonArray
        assertThat(items).hasSize(2)
        assertThat(items.map { (it as JsonObject).getValue("id").jsonPrimitive.content }).containsExactly("doc1", "doc2").inOrder()
    }

    @Test
    fun libraryJsonOfNothingIsAnEmptyArray() {
        assertThat(LibraryJson.array(emptyList())).isEqualTo("[]")
    }

    @Test
    fun safeNameReplacesEachForbiddenCharacterWithAnUnderscore() {
        assertThat(SafeFileNames.clean("a/b\\c:d*e?f\"g<h>i|j")).isEqualTo("a_b_c_d_e_f_g_h_i_j")
    }

    @Test
    fun safeNameReplacesControlCharacters() {
        assertThat(SafeFileNames.clean("x\u0001y\tz")).isEqualTo("x_y_z")
    }

    @Test
    fun safeNameTrimsSpacesAndTrailingDots() {
        assertThat(SafeFileNames.clean("  Tax year.  ")).isEqualTo("Tax year")
    }

    @Test
    fun safeNameFallsBackWhenNothingIsLeft() {
        assertThat(SafeFileNames.clean("...")).isEqualTo("Untitled")
        assertThat(SafeFileNames.clean("   ")).isEqualTo("Untitled")
        assertThat(SafeFileNames.clean("", fallback = "Document")).isEqualTo("Document")
    }

    @Test
    fun safeNameIsAtMostOneHundredAndTwentyCharacters() {
        assertThat(SafeFileNames.clean("a".repeat(300))).hasLength(120)
    }

    @Test
    fun safeNameDoesNotCutAnEmojiInHalfAtTheLimit() {
        // 119 letters, then an emoji (a surrogate pair), then one more letter: a cut at 120 units would leave a lone high surrogate.
        val name = SafeFileNames.clean("a".repeat(119) + "😀" + "b")
        assertThat(name).isEqualTo("a".repeat(119))
    }

    @Test
    fun safeNameWithExtensionCountsTheExtension() {
        val name = SafeFileNames.withExtension("a".repeat(300), "pdf")
        assertThat(name).hasLength(120)
        assertThat(name).endsWith(".pdf")
    }

    @Test
    fun counterKeepsTheNameWithinTheLimit() {
        assertThat(SafeFileNames.withCounter("Report", 2)).isEqualTo("Report (2)")
        val long = SafeFileNames.withCounter("a".repeat(200), 3)
        assertThat(long).hasLength(120)
        assertThat(long).endsWith(" (3)")
    }
}
