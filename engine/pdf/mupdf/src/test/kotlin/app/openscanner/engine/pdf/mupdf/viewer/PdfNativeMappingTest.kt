// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf.viewer

import app.openscanner.engine.pdf.viewer.PdfLinkTarget
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PdfNativeMappingTest {
    private fun entry(title: String?, depth: Int, page: Int, uri: String?): List<Any?> =
        listOf(title, depth, page, uri)

    @Test
    fun an_outline_entry_leading_to_a_page_is_that_page() {
        val items = PdfNativeMapping.outline(entry("Chapter 1", 0, 4, null).toTypedArray())
        assertThat(items).hasSize(1)
        assertThat(items.single().title).isEqualTo("Chapter 1")
        assertThat(items.single().depth).isEqualTo(0)
        assertThat(items.single().target).isEqualTo(PdfLinkTarget.Page(4))
    }

    @Test
    fun an_outline_entry_leading_outside_the_document_is_external() {
        val items = PdfNativeMapping.outline(entry("Source", 1, -1, "https://example.org/a").toTypedArray())
        assertThat(items.single().target).isEqualTo(PdfLinkTarget.External("https://example.org/a"))
        assertThat(items.single().depth).isEqualTo(1)
    }

    @Test
    fun an_outline_entry_with_neither_page_nor_address_has_no_target() {
        val items = PdfNativeMapping.outline(entry("Nowhere", 0, -1, null).toTypedArray())
        assertThat(items.single().target).isNull()
    }

    @Test
    fun the_outline_keeps_its_order_and_depths() {
        val raw = (entry("A", 0, 0, null) + entry("A.1", 1, 1, null) + entry("B", 0, 5, null)).toTypedArray()
        val items = PdfNativeMapping.outline(raw)
        assertThat(items.map { it.title }).containsExactly("A", "A.1", "B").inOrder()
        assertThat(items.map { it.depth }).containsExactly(0, 1, 0).inOrder()
    }

    @Test
    fun an_outline_title_is_trimmed_and_a_damaged_entry_is_dropped() {
        val raw = (entry("  Padded  ", 0, 2, null) + listOf("broken", "not a depth", 0, null)).toTypedArray()
        val items = PdfNativeMapping.outline(raw)
        assertThat(items.map { it.title }).containsExactly("Padded")
    }

    @Test
    fun a_trailing_partial_entry_is_ignored() {
        val raw = (entry("Whole", 0, 0, null) + listOf("partial")).toTypedArray()
        assertThat(PdfNativeMapping.outline(raw).map { it.title }).containsExactly("Whole")
    }

    @Test
    fun a_negative_depth_is_read_as_the_top_level() {
        val items = PdfNativeMapping.outline(entry("Odd", -3, 0, null).toTypedArray())
        assertThat(items.single().depth).isEqualTo(0)
    }

    @Test
    fun an_empty_outline_is_empty() {
        assertThat(PdfNativeMapping.outline(arrayOf())).isEmpty()
    }

    @Test
    fun a_link_to_a_page_and_one_to_outside_are_both_read() {
        val raw = arrayOf<Any?>(
            floatArrayOf(10f, 20f, 110f, 40f), "#page=3", 2,
            floatArrayOf(0f, 0f, 5f, 5f), "https://example.org", -1,
        )
        val links = PdfNativeMapping.links(raw)
        assertThat(links).hasSize(2)
        assertThat(links[0].bounds).isEqualTo(PdfRect(10f, 20f, 110f, 40f))
        assertThat(links[0].target).isEqualTo(PdfLinkTarget.Page(2))
        assertThat(links[1].target).isEqualTo(PdfLinkTarget.External("https://example.org"))
    }

    @Test
    fun a_link_with_no_address_and_no_page_is_not_a_link() {
        val raw = arrayOf<Any?>(floatArrayOf(0f, 0f, 1f, 1f), "", -1)
        assertThat(PdfNativeMapping.links(raw)).isEmpty()
    }

    @Test
    fun a_link_box_of_the_wrong_length_is_dropped() {
        val raw = arrayOf<Any?>(floatArrayOf(0f, 0f, 1f), "#page=1", 0)
        assertThat(PdfNativeMapping.links(raw)).isEmpty()
    }

    @Test
    fun a_page_text_array_maps_codes_and_boxes() {
        val text = PdfNativeMapping.pageText(arrayOf(intArrayOf(65, 10), floatArrayOf(0f, 0f, 9f, 12f, 0f, 0f, 0f, 0f)))
        assertThat(text.size).isEqualTo(2)
        assertThat(text.codePoints.toList()).containsExactly(65, PdfPageText.NEWLINE).inOrder()
        assertThat(text.box(0)).isEqualTo(PdfRect(0f, 0f, 9f, 12f))
    }

    @Test
    fun an_empty_or_inconsistent_page_text_is_an_empty_page() {
        assertThat(PdfNativeMapping.pageText(arrayOf()).size).isEqualTo(0)
        assertThat(PdfNativeMapping.pageText(arrayOf(intArrayOf(65), floatArrayOf(0f))).size).isEqualTo(0)
        assertThat(PdfNativeMapping.pageText(arrayOf("x", "y")).size).isEqualTo(0)
    }

    @Test
    fun a_target_is_a_page_when_there_is_one_otherwise_an_address() {
        assertThat(PdfNativeMapping.target(0, "anything")).isEqualTo(PdfLinkTarget.Page(0))
        assertThat(PdfNativeMapping.target(-1, "  https://a.example  ")).isEqualTo(PdfLinkTarget.External("https://a.example"))
        assertThat(PdfNativeMapping.target(-1, " ")).isNull()
        assertThat(PdfNativeMapping.target(-1, null)).isNull()
    }

    @Test
    fun a_page_text_with_its_pictures_carries_them_in_points() {
        val raw = arrayOf<Any?>(intArrayOf(65, 10), floatArrayOf(0f, 0f, 5f, 5f, 0f, 0f, 0f, 0f), floatArrayOf(10f, 20f, 110f, 220f))
        val text = PdfNativeMapping.pageText(raw)
        assertThat(text.size).isEqualTo(2)
        assertThat(text.images).containsExactly(PdfRect(10f, 20f, 110f, 220f))
    }

    @Test
    fun a_page_text_without_the_picture_array_has_no_pictures() {
        val raw = arrayOf<Any?>(intArrayOf(65), floatArrayOf(0f, 0f, 5f, 5f))
        assertThat(PdfNativeMapping.pageText(raw).images).isEmpty()
    }

    @Test
    fun an_empty_or_inverted_picture_box_is_not_a_picture() {
        val images = PdfNativeMapping.images(floatArrayOf(5f, 5f, 5f, 9f, 0f, 0f, 10f, 10f, 1f, 2f))
        assertThat(images).containsExactly(PdfRect(0f, 0f, 10f, 10f))
        assertThat(PdfNativeMapping.images(null)).isEmpty()
    }
}
