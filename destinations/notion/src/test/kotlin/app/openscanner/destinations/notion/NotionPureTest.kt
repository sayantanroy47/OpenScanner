// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.notion

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class NotionIdsTest {
    @Test
    fun aDashlessIdFromALinkIsDashed() {
        assertThat(NotionIds.pageIdOf("https://www.notion.so/0123456789abcdef0123456789abcdef"))
            .isEqualTo("01234567-89ab-cdef-0123-456789abcdef")
    }

    @Test
    fun theIdIsTakenFromTheEndOfASlugAndTheQueryIsIgnored() {
        assertThat(NotionIds.pageIdOf("https://www.notion.so/workspace/Receipts-0123456789abcdef0123456789abcdef?pvs=4#top"))
            .isEqualTo("01234567-89ab-cdef-0123-456789abcdef")
    }

    @Test
    fun aDashedIdAsTypedIsAccepted() {
        assertThat(NotionIds.pageIdOf("  01234567-89AB-cdef-0123-456789ABCDEF ")).isEqualTo("01234567-89ab-cdef-0123-456789abcdef")
    }

    @Test
    fun textWithoutAnIdIsRefused() {
        assertThat(NotionIds.pageIdOf("https://www.notion.so/Receipts")).isNull()
        assertThat(NotionIds.pageIdOf("0123456789abcdef")).isNull()
        assertThat(NotionIds.pageIdOf("")).isNull()
    }

    @Test
    fun aLongerHexRunIsNotMistakenForAnId() {
        assertThat(NotionIds.pageIdOf("0123456789abcdef0123456789abcdef0123")).isNull()
    }

    @Test
    fun sameIdsDifferingOnlyInDashesAndCaseAreTheSame() {
        assertThat(NotionIds.same("01234567-89ab-cdef-0123-456789abcdef", "0123456789ABCDEF0123456789ABCDEF")).isTrue()
        assertThat(NotionIds.same("01234567-89ab-cdef-0123-456789abcdef", "01234567-89ab-cdef-0123-456789abcdee")).isFalse()
    }
}

class NotionBlocksTest {
    @Test
    fun titleIsTheNameWithoutItsExtension() {
        assertThat(NotionBlocks.titleOf("Invoice 2026.pdf")).isEqualTo("Invoice 2026")
        assertThat(NotionBlocks.titleOf("Scan")).isEqualTo("Scan")
        assertThat(NotionBlocks.titleOf(".pdf")).isEqualTo(".pdf")
    }

    @Test
    fun chunksNeverSplitASurrogatePairAndNeverExceedTheLimit() {
        val emoji = "😀" // one code point, two chars
        val text = "a".repeat(1999) + emoji + "b"
        val chunks = NotionBlocks.chunks(text)
        assertThat(chunks.all { it.length <= NotionBlocks.CHUNK_CHARS }).isTrue()
        assertThat(chunks.joinToString("")).isEqualTo(text)
        assertThat(chunks.first().last().isHighSurrogate()).isFalse()
    }

    @Test
    fun textBlocksAreOnePerLineWhileTheyFit() {
        val blocks = NotionBlocks.textBlocks("one\n\n two \nthree", slots = 10)
        assertThat(blocks.map { NotionBlocks.richTextOf(it) }).containsExactly("one", " two", "three").inOrder()
    }

    @Test
    fun textBlocksJoinTheLinesThatDoNotFitIntoTheLastSlot() {
        val blocks = NotionBlocks.textBlocks("a\nb\nc\nd", slots = 2)
        assertThat(blocks.map { NotionBlocks.richTextOf(it) }).containsExactly("a", "b\nc\nd").inOrder()
    }

    @Test
    fun noSlotsOrNoTextMakesNoBlocks() {
        assertThat(NotionBlocks.textBlocks("text", slots = 0)).isEmpty()
        assertThat(NotionBlocks.textBlocks("  \n ", slots = 5)).isEmpty()
    }

    @Test
    fun aLongTextIsCutSoTheRequestStaysUnderNotionsLimit() {
        // A 500,000-character text, as one long line and as many lines: the blocks together stay under Notion's 500 KB request body.
        val oneLine = NotionBlocks.textBlocks("a".repeat(500_000), slots = 97)
        val manyLines = NotionBlocks.textBlocks(List(5_000) { "line $it " + "b".repeat(90) }.joinToString("\n"), slots = 97)
        assertThat(oneLine.sumOf { it.toString().length }).isLessThan(500_000)
        assertThat(manyLines.sumOf { it.toString().length }).isLessThan(500_000)
    }

    @Test
    fun factsLineNamesOnlyWhatIsKnown() {
        assertThat(NotionBlocks.factsLine("id_card", 2, listOf("tax", "home")))
            .isEqualTo("Type: id card · 2 pages · Tags: tax, home")
        assertThat(NotionBlocks.factsLine("unknown", 1, emptyList())).isEqualTo("1 page")
        assertThat(NotionBlocks.factsLine(null, 0, emptyList())).isNull()
    }

    @Test
    fun fileBlockReferencesTheUpload() {
        val block = NotionBlocks.fileBlock("upload-7")
        assertThat(block["type"]!!.jsonPrimitive.content).isEqualTo("file")
        assertThat(block["file"]!!.jsonObject["file_upload"]!!.jsonObject["id"]!!.jsonPrimitive.content).isEqualTo("upload-7")
        assertThat(block["file"]!!.jsonObject["type"]!!.jsonPrimitive.content).isEqualTo("file_upload")
    }

    @Test
    fun aParagraphHoldsItsChunksAsRichTextItems() {
        val block = NotionBlocks.paragraph("x".repeat(2001))
        val items = block["paragraph"]!!.jsonObject["rich_text"]!!.jsonArray
        assertThat(items).hasSize(2)
    }

    @Test
    fun queryStringEncodesSpacesAsPercentTwenty() {
        assertThat(queryString(mapOf("page_size" to "100", "q" to "a b+c"))).isEqualTo("?page_size=100&q=a%20b%2Bc")
        assertThat(queryString(emptyMap())).isEqualTo("")
    }

    private fun NotionBlocks.richTextOf(block: kotlinx.serialization.json.JsonObject): String =
        block["paragraph"]!!.jsonObject["rich_text"]!!.jsonArray
            .joinToString("") { it.jsonObject["text"]!!.jsonObject["content"]!!.jsonPrimitive.content }
}
