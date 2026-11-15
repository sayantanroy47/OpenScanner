// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf.workbench

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class StampTextTest {
    private val values = mapOf("page" to "3", "pages" to "12", "date" to "17 Oct 2026", "title" to "Contract", "bates" to "ABC000003")

    @Test
    fun `a footer with page numbers expands its tokens`() {
        assertThat(StampTokens.expand("Page {page} of {pages}", values)).isEqualTo("Page 3 of 12")
    }

    @Test
    fun `every known token can be used in one template`() {
        assertThat(StampTokens.expand("{title} - {date} - {bates}", values)).isEqualTo("Contract - 17 Oct 2026 - ABC000003")
    }

    @Test
    fun `text around a page number is written as the person typed it, with no separator added`() {
        // A chip inserts only its token; the text is the person's. A prefix before the number and a suffix after it come out in the
        // order they were typed (DT2-021), so "1DT2-BATES" is the template "{page}DT2-BATES", not a bug in the expansion.
        assertThat(StampTokens.expand("DT2-BATES {page}", values)).isEqualTo("DT2-BATES 3")
        assertThat(StampTokens.expand("{page}DT2-BATES", values)).isEqualTo("3DT2-BATES")
        assertThat(StampTokens.expand("{page} DT2-BATES", values)).isEqualTo("3 DT2-BATES")
    }

    @Test
    fun `a token the template does not know is left as written`() {
        assertThat(StampTokens.expand("Ref {roll} p{page}", values)).isEqualTo("Ref {roll} p3")
    }

    @Test
    fun `a known token with no value is left as written`() {
        assertThat(StampTokens.expand("{exhibit} {page}", values)).isEqualTo("{exhibit} 3")
    }

    @Test
    fun `tokens are named in lower case only`() {
        assertThat(StampTokens.expand("{Page}", values)).isEqualTo("{Page}")
    }

    @Test
    fun `a template with no tokens is returned unchanged`() {
        assertThat(StampTokens.expand("Confidential", values)).isEqualTo("Confidential")
    }

    @Test
    fun `an unknown token is reported once, in the order it first appears`() {
        assertThat(StampTokens.unknownTokens("{roll} {page} {name} {roll}")).containsExactly("roll", "name").inOrder()
    }

    @Test
    fun `a template of only known tokens reports none`() {
        assertThat(StampTokens.unknownTokens("{page} of {pages} {date}")).isEmpty()
    }

    @Test
    fun `the width of a line grows with its length and size`() {
        val short = TextMetrics.width("Page 1", 10f)
        val long = TextMetrics.width("Page 1 of 100", 10f)
        val big = TextMetrics.width("Page 1", 20f)

        assertThat(long).isGreaterThan(short)
        assertThat(big).isWithin(0.001f).of(short * 2f)
    }

    @Test
    fun `helvetica widths for known letters are the standard ones`() {
        // At 1000 points an em the advance is the table value: "a" is 556, "i" 222, "W" 944, space 278.
        assertThat(TextMetrics.width("a", 1000f)).isWithin(0.001f).of(556f)
        assertThat(TextMetrics.width("i", 1000f)).isWithin(0.001f).of(222f)
        assertThat(TextMetrics.width("W", 1000f)).isWithin(0.001f).of(944f)
        assertThat(TextMetrics.width(" ", 1000f)).isWithin(0.001f).of(278f)
    }

    @Test
    fun `a character outside printable ascii is measured as a middle width letter`() {
        assertThat(TextMetrics.width("é", 1000f)).isWithin(0.001f).of(556f)
    }

    @Test
    fun `an empty line has no width`() {
        assertThat(TextMetrics.width("", 12f)).isEqualTo(0f)
    }

    @Test
    fun `a bottom anchor puts the line at the margin`() {
        val (x, y) = StampLayout.origin(StampAnchor.BOTTOM_LEFT, 600f, 800f, margin = 36f, textWidth = 50f, fontSize = 10f)

        assertThat(x).isEqualTo(36f)
        assertThat(y).isEqualTo(36f)
    }

    @Test
    fun `a bottom right anchor ends the line at the right margin`() {
        val (x, _) = StampLayout.origin(StampAnchor.BOTTOM_RIGHT, 600f, 800f, margin = 36f, textWidth = 50f, fontSize = 10f)

        assertThat(x).isEqualTo(600f - 36f - 50f)
    }

    @Test
    fun `a centred line is centred horizontally`() {
        val (x, _) = StampLayout.origin(StampAnchor.BOTTOM_CENTER, 600f, 800f, margin = 36f, textWidth = 100f, fontSize = 10f)

        assertThat(x).isEqualTo(250f)
    }

    @Test
    fun `a top anchor keeps its capitals inside the top margin`() {
        val (_, y) = StampLayout.origin(StampAnchor.TOP_CENTER, 600f, 800f, margin = 36f, textWidth = 10f, fontSize = 10f)

        // The baseline sits the cap height below the top margin: 800 - 36 - 0.72 * 10.
        assertThat(y).isWithin(0.001f).of(800f - 36f - 7.2f)
    }

    @Test
    fun `all six anchors put the line in its own corner or edge`() {
        val pageW = 600f
        val pageH = 800f
        val origins = StampAnchor.values().associateWith {
            StampLayout.origin(it, pageW, pageH, margin = 20f, textWidth = 40f, fontSize = 10f)
        }

        assertThat(origins.getValue(StampAnchor.TOP_LEFT).first).isEqualTo(20f)
        assertThat(origins.getValue(StampAnchor.TOP_LEFT).second).isGreaterThan(pageH / 2f)
        assertThat(origins.getValue(StampAnchor.BOTTOM_RIGHT).second).isLessThan(pageH / 2f)
        assertThat(origins.getValue(StampAnchor.BOTTOM_RIGHT).first).isGreaterThan(pageW / 2f)
        assertThat(origins.getValue(StampAnchor.TOP_CENTER).first).isEqualTo(origins.getValue(StampAnchor.BOTTOM_CENTER).first)
    }
}
