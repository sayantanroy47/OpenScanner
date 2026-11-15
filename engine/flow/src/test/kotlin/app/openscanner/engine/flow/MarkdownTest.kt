// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.flow

import android.graphics.Typeface
import android.text.Spanned
import android.text.style.ImageSpan
import android.text.style.QuoteSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.URLSpan
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Markdown's basics become styled text (FR-CNV-011). Each construct is checked through the span it produces, so a test fails on the style,
 * not just on the words.
 *
 * Runs under Robolectric with the native graphics. Not run in this environment; the orchestrator's host lane runs it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MarkdownTest {
    private fun <T : Any> Spanned.spans(type: Class<T>): List<T> = getSpans(0, length, type).toList()

    private fun Spanned.under(span: Any): String = substring(getSpanStart(span), getSpanEnd(span))

    @Test
    fun an_atx_heading_is_bold_and_larger_than_the_body() {
        val text = Markdown.toSpans("# Title\n\nBody")

        val size = text.spans(RelativeSizeSpan::class.java).single()
        assertThat(text.under(size)).isEqualTo("Title")
        assertThat(size.sizeChange).isGreaterThan(1f)
        val bold = text.spans(StyleSpan::class.java).single { it.style == Typeface.BOLD }
        assertThat(text.under(bold)).isEqualTo("Title")
        assertThat(text.toString()).startsWith("Title\n\nBody")
    }

    @Test
    fun a_hash_at_the_end_of_a_heading_is_text_unless_a_space_comes_before_it() {
        assertThat(Markdown.toSpans("# C#").toString()).isEqualTo("C#")
        assertThat(Markdown.toSpans("## Second ##").toString()).isEqualTo("Second")
    }

    @Test
    fun a_higher_level_heading_is_smaller_than_a_lower_one() {
        val text = Markdown.toSpans("## Second\n\n### Third")
        val sizes = text.spans(RelativeSizeSpan::class.java).associateBy { text.under(it) }

        assertThat(sizes.getValue("Second").sizeChange).isGreaterThan(sizes.getValue("Third").sizeChange)
    }

    @Test
    fun emphasis_with_one_mark_is_italic_and_with_two_is_bold() {
        val text = Markdown.toSpans("This is *slanted* and **heavy** text.")

        val italic = text.spans(StyleSpan::class.java).single { it.style == Typeface.ITALIC }
        val bold = text.spans(StyleSpan::class.java).single { it.style == Typeface.BOLD }
        assertThat(text.under(italic)).isEqualTo("slanted")
        assertThat(text.under(bold)).isEqualTo("heavy")
    }

    @Test
    fun underscores_mark_emphasis_but_not_inside_a_word() {
        val marked = Markdown.toSpans("A _slanted_ word.")
        val inside = Markdown.toSpans("snake_case_name stays whole.")

        assertThat(marked.spans(StyleSpan::class.java).single { it.style == Typeface.ITALIC }.let { marked.under(it) })
            .isEqualTo("slanted")
        assertThat(inside.spans(StyleSpan::class.java)).isEmpty()
        assertThat(inside.toString()).isEqualTo("snake_case_name stays whole.")
    }

    @Test
    fun inline_code_is_monospace() {
        val text = Markdown.toSpans("Call `run()` now.")

        val mono = text.spans(TypefaceSpan::class.java).single { it.family == "monospace" }
        assertThat(text.under(mono)).isEqualTo("run()")
    }

    @Test
    fun a_fenced_block_keeps_its_lines_and_is_monospace() {
        val text = Markdown.toSpans("```\nline 1\n  line 2\n```\n\nAfter")

        val mono = text.spans(TypefaceSpan::class.java).single { it.family == "monospace" }
        assertThat(text.under(mono)).isEqualTo("line 1\n  line 2")
        assertThat(text.toString()).contains("After")
    }

    @Test
    fun a_tilde_fence_works_too() {
        val text = Markdown.toSpans("~~~\ncode\n~~~")
        assertThat(text.spans(TypefaceSpan::class.java).single().family).isEqualTo("monospace")
    }

    @Test
    fun bullets_and_numbers_lead_their_items() {
        val text = Markdown.toSpans("- one\n- two\n3. three")

        assertThat(text.toString()).contains("• one")
        assertThat(text.toString()).contains("• two")
        assertThat(text.toString()).contains("3. three")
    }

    @Test
    fun a_wrapped_list_item_keeps_its_continuation_line_in_the_item() {
        // The second line of the first item is the rest of that item, so it is printed in the item, not after the list.
        val text = Markdown.toSpans("- first item that\n  wraps here\n- second")

        val lines = text.toString().lines()
        assertThat(lines).hasSize(2)
        assertThat(lines[0]).isEqualTo("• first item that wraps here")
        assertThat(lines[1]).isEqualTo("• second")
    }

    @Test
    fun a_paragraph_after_a_list_with_a_blank_line_is_not_part_of_the_item() {
        val text = Markdown.toSpans("- item\n\nAfter the list.")

        assertThat(text.toString()).isEqualTo("• item\nAfter the list.")
    }

    @Test
    fun a_block_quote_is_marked_with_a_quote_span() {
        val text = Markdown.toSpans("> A quoted line\n> and its end")

        val quote = text.spans(QuoteSpan::class.java).single()
        assertThat(text.under(quote)).isEqualTo("A quoted line and its end")
    }

    @Test
    fun a_link_shows_its_text_and_carries_its_address() {
        val text = Markdown.toSpans("See [the site](https://example.org/page) today.")

        val link = text.spans(URLSpan::class.java).single()
        assertThat(link.url).isEqualTo("https://example.org/page")
        assertThat(text.under(link)).isEqualTo("the site")
        assertThat(linkTargets(text)).containsExactly("https://example.org/page")
    }

    @Test
    fun a_picture_the_document_does_not_carry_shows_its_alt_text() {
        val text = Markdown.toSpans("Look: ![a diagram](images/none.png)")

        assertThat(text.toString()).contains("[a diagram]")
        assertThat(text.spans(ImageSpan::class.java)).isEmpty()
    }

    @Test
    fun a_picture_the_lookup_knows_is_placed_as_an_image() {
        val picture = FlowPicture.missing()
        val text = Markdown.toSpans("Before ![x](known.png) after", PictureLookup { src -> picture.takeIf { src == "known.png" } })

        assertThat(text.spans(ImageSpan::class.java)).hasSize(1)
        assertThat(text.toString()).contains("￼")
    }

    @Test
    fun a_backslash_escape_is_the_literal_character_and_not_emphasis() {
        val text = Markdown.toSpans("\\*not italic\\*")

        assertThat(text.toString()).isEqualTo("*not italic*")
        assertThat(text.spans(StyleSpan::class.java)).isEmpty()
    }

    @Test
    fun a_horizontal_rule_is_a_line_of_dashes() {
        val text = Markdown.toSpans("Above\n\n---\n\nBelow")

        assertThat(text.toString()).contains("———")
        assertThat(text.toString()).contains("Below")
    }

    @Test
    fun the_lines_of_one_paragraph_are_one_paragraph() {
        val text = Markdown.toSpans("line one\nline two")

        assertThat(text.toString()).isEqualTo("line one line two")
    }

    @Test
    fun an_empty_document_is_empty() {
        assertThat(Markdown.toSpans("").toString()).isEmpty()
    }
}
