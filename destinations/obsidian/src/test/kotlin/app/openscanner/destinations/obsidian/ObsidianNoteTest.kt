// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.obsidian

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.time.Instant

class ObsidianNoteTest {
    @Test
    fun yamlStringsEscapeQuotesBackslashesAndLineBreaks() {
        assertThat(ObsidianNote.yamlString("a: \"b\"\\c\nd"))
            .isEqualTo("\"a: \\\"b\\\"\\\\c\\nd\"")
    }

    @Test
    fun aColonInATitleStaysInsideItsQuotes() {
        assertThat(ObsidianNote.yamlString("Invoice: March")).isEqualTo("\"Invoice: March\"")
    }

    @Test
    fun controlCharactersBecomeUnicodeEscapes() {
        assertThat(ObsidianNote.yamlString("a\u0001b")).isEqualTo("\"a\\u0001b\"")
    }

    @Test
    fun titleIsTheDocumentsOrTheFilesStem() {
        assertThat(ObsidianNote.titleOf("Receipt", "scan.pdf")).isEqualTo("Receipt")
        assertThat(ObsidianNote.titleOf("  ", "scan.pdf")).isEqualTo("scan")
        assertThat(ObsidianNote.titleOf(null, "")).isEqualTo("Scan")
    }

    @Test
    fun fileNamesAreSanitisedAndKeepTheirExtension() {
        assertThat(ObsidianNote.sanitize("a/b:c*?.pdf")).isEqualTo("a-b-c--.pdf")
        assertThat(ObsidianNote.sanitize("[[link]]#tag^")).isEqualTo("--link---tag-")
        assertThat(ObsidianNote.sanitize("...")).isEqualTo("Scan")
        assertThat(ObsidianNote.noteFileName("Invoice: March")).isEqualTo("Invoice- March.md")
    }

    @Test
    fun longNamesAreCut() {
        assertThat(ObsidianNote.sanitize("x".repeat(300))).hasLength(120)
    }

    @Test
    fun aLongNameKeepsItsExtension() {
        val cut = ObsidianNote.sanitize("x".repeat(200) + ".pdf")
        assertThat(cut).hasLength(120)
        assertThat(cut).endsWith(".pdf")
    }

    @Test
    fun tagsLoseTheirHashAndSpacesAndDuplicates() {
        assertThat(ObsidianNote.tagsOf(listOf(" #tax ", "home office", "tax", "", "a/b", "x:y")))
            .containsExactly("tax", "home-office", "a/b", "x-y").inOrder()
    }

    @Test
    fun renderedNoteHasFrontmatterEmbedAndText() {
        val note = ObsidianNote.render(
            title = "Invoice",
            createdAt = Instant.parse("2026-10-19T10:00:00Z"),
            docType = "receipt",
            pages = 2,
            tags = listOf("tax"),
            id = "doc-42",
            attachment = "Invoice.pdf",
            text = "Total 12.00\n",
        )
        assertThat(note).isEqualTo(
            "---\n" +
                "title: \"Invoice\"\n" +
                "created: 2026-10-19T10:00:00Z\n" +
                "type: \"receipt\"\n" +
                "pages: 2\n" +
                "tags:\n" +
                "  - \"tax\"\n" +
                "source: OpenScanner\n" +
                "id: \"doc-42\"\n" +
                "---\n\n" +
                "![[attachments/Invoice.pdf]]\n\n" +
                "Total 12.00\n",
        )
    }

    @Test
    fun aNoteWithNoTagsOrTextSaysSo() {
        val note = ObsidianNote.render("T", Instant.parse("2026-01-01T00:00:00Z"), "unknown", 0, emptyList(), "x", "f.pdf", "  ")
        assertThat(note).contains("tags: []\n")
        assertThat(note).endsWith("![[attachments/f.pdf]]\n")
    }

    @Test
    fun aLeadingBlockMarkerInRecognisedTextIsEscapedSoItShowsAsWritten() {
        assertThat(ObsidianNote.escapeLine("# Invoice")).isEqualTo("\\# Invoice")
        assertThat(ObsidianNote.escapeLine("- item one")).isEqualTo("\\- item one")
        assertThat(ObsidianNote.escapeLine("+ plus")).isEqualTo("\\+ plus")
        assertThat(ObsidianNote.escapeLine("* star")).isEqualTo("\\* star")
        assertThat(ObsidianNote.escapeLine("> quoted")).isEqualTo("\\> quoted")
        assertThat(ObsidianNote.escapeLine("| a | b |")).isEqualTo("\\| a | b |")
        assertThat(ObsidianNote.escapeLine("---")).isEqualTo("\\---")
    }

    @Test
    fun anOrderedListNumberIsEscapedButAPriceIsNot() {
        assertThat(ObsidianNote.escapeLine("1. Milk")).isEqualTo("1\\. Milk")
        assertThat(ObsidianNote.escapeLine("12) Eggs")).isEqualTo("12\\) Eggs")
        assertThat(ObsidianNote.escapeLine("1.50 EUR")).isEqualTo("1.50 EUR")
    }

    @Test
    fun aFenceAndAWikiLinkAreEscapedAndIndentIsKept() {
        assertThat(ObsidianNote.escapeLine("```kotlin")).isEqualTo("\\`\\`\\`kotlin")
        assertThat(ObsidianNote.escapeLine("  [[Note]] and ![[x]]")).isEqualTo("  \\[\\[Note]] and !\\[\\[x]]")
        assertThat(ObsidianNote.escapeLine("Plain text stays")).isEqualTo("Plain text stays")
    }

    @Test
    fun theRenderedTextKeepsEachLineOnItsOwnEscapedLine() {
        val note = ObsidianNote.render(
            "T",
            Instant.parse("2026-01-01T00:00:00Z"),
            "unknown",
            1,
            emptyList(),
            "x",
            "f.pdf",
            "# Total\n2 items",
        )
        assertThat(note).endsWith("![[attachments/f.pdf]]\n\n\\# Total\n2 items\n")
    }

    @Test
    fun folderSegmentsDefaultToOpenScanner() {
        assertThat(ObsidianNote.folderSegments(null)).containsExactly("OpenScanner")
        assertThat(ObsidianNote.folderSegments("  ")).containsExactly("OpenScanner")
        assertThat(ObsidianNote.folderSegments("Receipts/ 2026 ")).containsExactly("Receipts", "2026").inOrder()
    }
}

class ObsidianLinksTest {
    @Test
    fun aVaultAndANoteAreEncodedAsObsidianReadsThem() {
        assertThat(ObsidianLinks.openUri("My Vault", "OpenScanner/Invoice.md"))
            .isEqualTo("obsidian://open?vault=My%20Vault&file=OpenScanner/Invoice.md")
    }

    @Test
    fun aVaultAloneOpensWithoutAFile() {
        assertThat(ObsidianLinks.openUri("Notes", null)).isEqualTo("obsidian://open?vault=Notes")
    }

    @Test
    fun plusAndNonAsciiAreEncoded() {
        assertThat(ObsidianLinks.percentEncode("a+b é")).isEqualTo("a%2Bb%20%C3%A9")
    }
}
