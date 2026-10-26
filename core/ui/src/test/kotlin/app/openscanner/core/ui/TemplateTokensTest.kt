// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import app.openscanner.core.ui.TemplateTokens.Piece
import org.junit.Assert.assertEquals
import org.junit.Test

/** The pure part of the naming and email chips (R.13b): parse and format round-trip, and an edit never leaves half a token. */
class TemplateTokensTest {
    private val names = listOf("title", "date", "counter")

    @Test
    fun `a known token becomes a token with its full raw text`() {
        val pieces = TemplateTokens.parse("{title} {date:yyyy}", names)
        assertEquals(
            listOf(
                Piece.Token(name = "title", raw = "{title}"),
                Piece.Text(" "),
                Piece.Token(name = "date", raw = "{date:yyyy}"),
            ),
            pieces,
        )
    }

    @Test
    fun `unknown braces and broken braces stay plain text`() {
        val pieces = TemplateTokens.parse("{nope} {title {} {{title}}", names)
        assertEquals(
            listOf(
                Piece.Text("{nope} {title {} {"),
                Piece.Token(name = "title", raw = "{title}"),
                Piece.Text("}"),
            ),
            pieces,
        )
    }

    @Test
    fun `token names match without case`() {
        val pieces = TemplateTokens.parse("{Title}", names)
        assertEquals(listOf<Piece>(Piece.Token(name = "title", raw = "{Title}")), pieces)
    }

    @Test
    fun `format is the exact inverse of parse`() {
        val samples = listOf(
            "",
            "plain text",
            "{title}",
            "{title}{date}",
            "{date:dd MMM} - {counter:3} {title}",
            "{ title }",
            "{}",
            "{title",
            "title}",
            "{{title}}",
            "{nope} {counter}",
            "{Counter:2}x{DATE}",
        )
        for (sample in samples) {
            assertEquals(sample, TemplateTokens.format(TemplateTokens.parse(sample, names)))
        }
    }

    @Test
    fun `a backspace into a chip removes the whole chip`() {
        // The field lost the closing brace of "{title}"; the chip goes and the text around it stays.
        assertEquals("a  b", TemplateTokens.repairEdit(before = "a {title} b", after = "a {title b", names = names))
    }

    @Test
    fun `a letter typed inside a chip lands after it`() {
        assertEquals("{title}x", TemplateTokens.repairEdit(before = "{title}", after = "{titxle}", names = names))
    }

    @Test
    fun `an edit that touches no token is kept as typed`() {
        assertEquals("abc", TemplateTokens.repairEdit(before = "ab", after = "abc", names = names))
        assertEquals("{title}-", TemplateTokens.repairEdit(before = "{title}", after = "{title}-", names = names))
    }

    @Test
    fun `a replacement over a chip replaces the whole chip`() {
        // Typing over the middle of "{date}" replaces the chip rather than corrupting it.
        assertEquals("x Z ", TemplateTokens.repairEdit(before = "x {date} ", after = "x Z ", names = names))
    }
}
