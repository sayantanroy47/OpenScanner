// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import app.openscanner.engine.ocr.layout.BlockKind
import app.openscanner.engine.ocr.layout.LayoutBlock
import app.openscanner.engine.ocr.layout.PageLayout
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element

/** The EPUB 3 writer (M5 5.3, FR-CNV-010): the container, the package, the chapters, the navigation and the pictures. */
class EpubWriterTest {
    private val document = Fixtures.document()
    private val bytes = EpubWriter.write(document)
    private val parts: Map<String, ByteArray> = Fixtures.unzip(bytes)

    private fun xml(name: String): Document = Fixtures.parse(parts.getValue(name))

    private fun text(name: String): String = parts.getValue(name).toString(Charsets.UTF_8)

    private fun dc(document: Document, local: String): List<Element> =
        Fixtures.elements(document, "http://purl.org/dc/elements/1.1/", local)

    private fun opfItems(): List<Element> = Fixtures.elements(xml("OEBPS/content.opf"), Fixtures.OPF_NS, "item")

    private fun page(index: Int, vararg blocks: LayoutBlock): OfficePage =
        OfficePage(index, Fixtures.PAGE_WIDTH, Fixtures.PAGE_HEIGHT, PageLayout(index, blocks.toList(), 1))

    private fun book(vararg pages: OfficePage, created: String = Fixtures.CREATED, title: String = Fixtures.TITLE): OfficeDocument =
        OfficeDocument(title, pages.toList(), created)

    // ---- The container --------------------------------------------------------------------------------------------

    @Test
    fun the_mimetype_is_the_first_entry_and_is_stored_without_compression() {
        val order = Fixtures.zipOrder(bytes)
        assertThat(order.first().first).isEqualTo("mimetype")
        assertThat(order.first().second).isEqualTo(0)
        assertThat(text("mimetype")).isEqualTo("application/epub+zip")
    }

    @Test
    fun the_container_points_at_the_package_document() {
        val rootfile = Fixtures.elements(xml("META-INF/container.xml"), "urn:oasis:names:tc:opendocument:xmlns:container", "rootfile")
        assertThat(rootfile).hasSize(1)
        assertThat(rootfile.single().getAttribute("full-path")).isEqualTo("OEBPS/content.opf")
        assertThat(rootfile.single().getAttribute("media-type")).isEqualTo("application/oebps-package+xml")
    }

    @Test
    fun every_xml_part_is_well_formed() {
        val xmlParts = parts.filterKeys { it.endsWith(".xml") || it.endsWith(".opf") || it.endsWith(".xhtml") }
        assertThat(xmlParts).isNotEmpty()
        xmlParts.forEach { (name, _) ->
            assertWithMessage(name).that(runCatching { xml(name) }.isSuccess).isTrue()
        }
    }

    @Test
    fun the_book_has_its_package_navigation_chapters_style_and_pictures() {
        assertThat(parts.keys).containsAtLeast(
            "mimetype",
            "META-INF/container.xml",
            "OEBPS/content.opf",
            "OEBPS/nav.xhtml",
            "OEBPS/style.css",
            "OEBPS/text/chapter-1.xhtml",
            "OEBPS/text/chapter-2.xhtml",
            "OEBPS/images/figure-p1-12.png",
        )
    }

    // ---- The package document --------------------------------------------------------------------------------------

    @Test
    fun the_package_is_epub_3_with_a_unique_identifier_title_and_language() {
        val opf = xml("OEBPS/content.opf").documentElement
        assertThat(opf.getAttribute("version")).isEqualTo("3.0")
        assertThat(opf.getAttribute("unique-identifier")).isEqualTo("book-id")
        assertThat(dc(xml("OEBPS/content.opf"), "title").single().textContent).isEqualTo(Fixtures.TITLE)
        assertThat(dc(xml("OEBPS/content.opf"), "language").single().textContent).isEqualTo("en")
        val identifier = dc(xml("OEBPS/content.opf"), "identifier").single().textContent
        assertThat(identifier).startsWith("urn:openscanner:")
        assertThat(identifier.length).isEqualTo("urn:openscanner:".length + 32)
    }

    @Test
    fun the_modified_date_is_the_creation_instant_without_fractions_of_a_second() {
        val fractional = EpubWriter.write(book(document.pages[0], created = "2026-10-17T10:00:00.123Z"))
        val opf = Fixtures.parse(Fixtures.unzip(fractional).getValue("OEBPS/content.opf"))
        val modified = Fixtures.elements(opf, Fixtures.OPF_NS, "meta").single { it.getAttribute("property") == "dcterms:modified" }
        assertThat(modified.textContent).isEqualTo("2026-10-17T10:00:00Z")
    }

    @Test
    fun a_creation_time_with_an_offset_is_written_in_utc_as_epub_requires() {
        // EPUB 3 allows only CCYY-MM-DDThh:mm:ssZ; a local time with its offset made a book a checker rejects.
        val local = EpubWriter.write(book(document.pages[0], created = "2026-10-18T01:30:00+05:30"))
        val opf = Fixtures.parse(Fixtures.unzip(local).getValue("OEBPS/content.opf"))
        val modified = Fixtures.elements(opf, Fixtures.OPF_NS, "meta").single { it.getAttribute("property") == "dcterms:modified" }
        assertThat(modified.textContent).isEqualTo("2026-10-17T20:00:00Z")
    }

    @Test
    fun the_manifest_lists_the_navigation_document_the_style_each_chapter_and_each_picture() {
        val items = opfItems()
        val nav = items.single { it.getAttribute("id") == "nav" }
        assertThat(nav.getAttribute("properties")).isEqualTo("nav")
        assertThat(nav.getAttribute("media-type")).isEqualTo("application/xhtml+xml")
        assertThat(items.map { it.getAttribute("id") }).containsAtLeast("style", "chapter-1", "chapter-2", "image-1")
        val image = items.single { it.getAttribute("id") == "image-1" }
        assertThat(image.getAttribute("href")).isEqualTo("images/figure-p1-12.png")
        assertThat(image.getAttribute("media-type")).isEqualTo("image/png")
    }

    @Test
    fun the_spine_lists_the_chapters_in_reading_order() {
        val spine = Fixtures.elements(xml("OEBPS/content.opf"), Fixtures.OPF_NS, "itemref")
        assertThat(spine.map { it.getAttribute("idref") }).containsExactly("chapter-1", "chapter-2").inOrder()
    }

    @Test
    fun the_same_document_gives_the_same_identifier_and_a_different_title_gives_another() {
        fun identifier(doc: OfficeDocument): String {
            val opf = Fixtures.parse(Fixtures.unzip(EpubWriter.write(doc)).getValue("OEBPS/content.opf"))
            return dc(opf, "identifier").single().textContent
        }
        assertThat(identifier(document)).isEqualTo(identifier(document))
        assertThat(identifier(document)).isNotEqualTo(identifier(book(document.pages[0], document.pages[1], title = "Another")))
    }

    @Test
    fun the_same_document_is_the_same_book_every_time() {
        assertThat(EpubWriter.write(document).contentEquals(EpubWriter.write(document))).isTrue()
    }

    // ---- Chapters --------------------------------------------------------------------------------------------------

    @Test
    fun a_chapter_starts_at_each_top_level_heading() {
        val chapter1 = text("OEBPS/text/chapter-1.xhtml")
        val chapter2 = text("OEBPS/text/chapter-2.xhtml")
        assertThat(chapter1).contains("Quarterly review")
        assertThat(chapter1).contains("Findings")
        assertThat(chapter1).doesNotContain("Appendix text.")
        assertThat(chapter2).contains("Appendix text.")
    }

    @Test
    fun a_heading_keeps_its_level_and_carries_an_id_for_the_navigation_to_link_to() {
        val chapter1 = xml("OEBPS/text/chapter-1.xhtml")
        val h1 = Fixtures.elements(chapter1, Fixtures.XHTML_NS, "h1")
        val h2 = Fixtures.elements(chapter1, Fixtures.XHTML_NS, "h2")
        assertThat(h1.single().getAttribute("id")).isEqualTo("h1")
        assertThat(h1.single().textContent).isEqualTo(Fixtures.TITLE)
        assertThat(h2.single().getAttribute("id")).isEqualTo("h2")
        assertThat(h2.single().textContent).isEqualTo("Findings")
        val chapter2 = xml("OEBPS/text/chapter-2.xhtml")
        assertThat(Fixtures.elements(chapter2, Fixtures.XHTML_NS, "h1").single().getAttribute("id")).isEqualTo("h3")
    }

    @Test
    fun a_chapter_links_its_picture_by_a_path_from_the_text_folder() {
        val img = Fixtures.elements(xml("OEBPS/text/chapter-1.xhtml"), Fixtures.XHTML_NS, "img").single()
        assertThat(img.getAttribute("src")).isEqualTo("../images/figure-p1-12.png")
        assertThat(img.getAttribute("alt")).isEqualTo("Chart label")
        assertThat(parts.getValue("OEBPS/images/figure-p1-12.png").contentEquals(document.pages[0].pictures.values.single().png))
            .isTrue()
    }

    @Test
    fun a_bold_line_is_strong_in_the_chapter() {
        val strong = Fixtures.elements(xml("OEBPS/text/chapter-1.xhtml"), Fixtures.XHTML_NS, "strong")
        assertThat(strong.map { it.textContent }).containsExactly("Lead in.")
    }

    @Test
    fun a_chapter_names_the_stylesheet_and_the_language() {
        val chapter = text("OEBPS/text/chapter-1.xhtml")
        assertThat(chapter).contains("href=\"../style.css\"")
        assertThat(chapter).contains("xml:lang=\"en\"")
    }

    @Test
    fun headers_and_footers_are_not_written() {
        val all = parts.filterKeys { it.endsWith(".xhtml") }.values.joinToString("\n") { it.toString(Charsets.UTF_8) }
        assertThat(all).doesNotContain("Company report")
        assertThat(all).doesNotContain("Page 1")
    }

    @Test
    fun a_document_whose_first_heading_is_level_two_makes_its_chapters_at_level_two() {
        val doc = book(
            page(
                0,
                Fixtures.block(BlockKind.HEADING, Fixtures.line("Alpha", 0.1f, 0.1f, 0.4f, 0.12f), level = 2),
                Fixtures.block(BlockKind.HEADING, Fixtures.line("Beta", 0.1f, 0.2f, 0.4f, 0.22f), level = 3),
                Fixtures.block(BlockKind.HEADING, Fixtures.line("Gamma", 0.1f, 0.3f, 0.4f, 0.32f), level = 2),
            ),
        )
        val written = Fixtures.unzip(EpubWriter.write(doc))
        val spine = Fixtures.elements(Fixtures.parse(written.getValue("OEBPS/content.opf")), Fixtures.OPF_NS, "itemref")
        assertThat(spine).hasSize(2)
        val first = Fixtures.parse(written.getValue("OEBPS/text/chapter-1.xhtml"))
        assertThat(Fixtures.elements(first, Fixtures.XHTML_NS, "h2").map { it.textContent }).containsExactly("Alpha")
        assertThat(Fixtures.elements(first, Fixtures.XHTML_NS, "h3").map { it.textContent }).containsExactly("Beta")
    }

    @Test
    fun text_before_the_first_top_level_heading_is_a_chapter_of_its_own_named_after_the_book() {
        val doc = book(
            page(
                0,
                Fixtures.block(BlockKind.PARAGRAPH, Fixtures.line("Preface words", 0.1f, 0.1f, 0.5f, 0.12f)),
                Fixtures.block(BlockKind.HEADING, Fixtures.line("Chapter one", 0.1f, 0.2f, 0.5f, 0.22f), level = 1),
            ),
        )
        val written = Fixtures.unzip(EpubWriter.write(doc))
        assertThat(String(written.getValue("OEBPS/text/chapter-1.xhtml"), Charsets.UTF_8)).contains("Preface words")
        assertThat(String(written.getValue("OEBPS/text/chapter-2.xhtml"), Charsets.UTF_8)).contains("Chapter one")
        val nav = Fixtures.parse(written.getValue("OEBPS/nav.xhtml"))
        val links = Fixtures.elements(nav, Fixtures.XHTML_NS, "a")
        assertThat(links.first().textContent).isEqualTo(doc.title)
        assertThat(links.first().getAttribute("href")).isEqualTo("text/chapter-1.xhtml")
    }

    @Test
    fun a_document_with_no_headings_is_one_chapter_per_page() {
        val doc = book(
            page(0, Fixtures.block(BlockKind.PARAGRAPH, Fixtures.line("one", 0.1f, 0.1f, 0.5f, 0.12f))),
            page(1, Fixtures.block(BlockKind.PARAGRAPH, Fixtures.line("two", 0.1f, 0.1f, 0.5f, 0.12f))),
        )
        val written = Fixtures.unzip(EpubWriter.write(doc))
        assertThat(written.keys).containsAtLeast("OEBPS/text/chapter-1.xhtml", "OEBPS/text/chapter-2.xhtml")
        val nav = Fixtures.parse(written.getValue("OEBPS/nav.xhtml"))
        assertThat(Fixtures.elements(nav, Fixtures.XHTML_NS, "a").map { it.textContent })
            .containsExactly("Quarterly review 1", "Quarterly review 2").inOrder()
    }

    // ---- Navigation ------------------------------------------------------------------------------------------------

    @Test
    fun the_navigation_document_is_the_table_of_contents_and_links_every_heading() {
        val nav = xml("OEBPS/nav.xhtml")
        val toc = Fixtures.elements(nav, Fixtures.XHTML_NS, "nav").single()
        assertThat(toc.getAttributeNS(Fixtures.EPUB_NS, "type")).isEqualTo("toc")
        val links = Fixtures.elements(toc, Fixtures.XHTML_NS, "a")
        assertThat(links.map { it.getAttribute("href") }).containsExactly(
            "text/chapter-1.xhtml#h1",
            "text/chapter-1.xhtml#h2",
            "text/chapter-2.xhtml#h3",
        ).inOrder()
        assertThat(links.map { it.textContent }).containsExactly("Quarterly review", "Findings", "Appendix").inOrder()
    }

    @Test
    fun the_navigation_nests_a_sub_heading_under_its_chapter() {
        val nav = xml("OEBPS/nav.xhtml")
        val lists = Fixtures.elements(nav, Fixtures.XHTML_NS, "ol")
        assertThat(lists).hasSize(2)
        val text = text("OEBPS/nav.xhtml")
        assertThat(text).contains("Findings</a></li></ol></li>")
    }

    @Test
    fun the_navigation_has_a_visible_contents_heading() {
        val nav = Fixtures.elements(xml("OEBPS/nav.xhtml"), Fixtures.XHTML_NS, "h1")
        assertThat(nav.single().textContent).isEqualTo("Contents")
    }

    @Test
    fun a_document_with_no_pictures_has_no_image_entries() {
        val plain = EpubWriter.write(
            book(page(0, Fixtures.block(BlockKind.PARAGRAPH, Fixtures.line("Only text", 0.1f, 0.1f, 0.5f, 0.12f)))),
        )
        val names = Fixtures.unzip(plain).keys
        assertThat(names.none { it.startsWith("OEBPS/images/") }).isTrue()
    }
}
