// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.annot.PdfTextQuads
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AnnotateLinkScanTest {
    /** The characters of [text] with empty quads: the scan reads only the characters. */
    private fun textOf(text: String): PdfTextQuads {
        val codes = text.codePoints().toArray()
        return PdfTextQuads(codes, FloatArray(codes.size * 8))
    }

    @Test
    fun a_url_is_found_with_the_first_and_last_character_it_covers() {
        val found = LinkAddress.findUrlsOnPage(textOf("see https://example.com now"))
        assertThat(found).containsExactly(FoundUrl("https://example.com", 4, 22))
    }

    @Test
    fun a_full_stop_after_a_url_is_not_part_of_the_link() {
        val found = LinkAddress.findUrlsOnPage(textOf("go to https://example.com."))
        assertThat(found).containsExactly(FoundUrl("https://example.com", 6, 24))
    }

    @Test
    fun a_new_line_ends_one_address_and_the_next_one_is_found_after_it() {
        val found = LinkAddress.findUrlsOnPage(textOf("https://a.org\nhttps://b.org"))
        assertThat(found.map { it.address }).containsExactly("https://a.org", "https://b.org").inOrder()
        assertThat(found[1].first).isEqualTo(14)
    }

    @Test
    fun a_text_without_a_web_address_has_no_links() {
        assertThat(LinkAddress.findUrlsOnPage(textOf("mail ada@example.com or call"))).isEmpty()
    }

    @Test
    fun a_scheme_other_than_web_is_not_linked() {
        assertThat(LinkAddress.findUrlsOnPage(textOf("javascript:alert(1) file:///tmp/x"))).isEmpty()
    }

    @Test
    fun an_emoji_before_a_url_counts_as_one_character_not_two() {
        // The emoji is one code point but two UTF-16 units; the URL starts at the third character of the page.
        val found = LinkAddress.findUrlsOnPage(textOf("\uD83D\uDE00 https://x.org"))
        assertThat(found).containsExactly(FoundUrl("https://x.org", 2, 14))
    }

    @Test
    fun a_text_with_no_characters_has_no_links() {
        assertThat(LinkAddress.findUrlsOnPage(PdfTextQuads.EMPTY)).isEmpty()
    }
}
