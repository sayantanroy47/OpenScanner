// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.extract

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GroundingTest {
    /** A page with one line of three words in the top-left corner, and one word lower down. */
    private val page = ocrPage(
        "Acme Ltd" to 0.04f,
        "Invoice INV-1042" to 0.04f,
    )

    /** The box of the first line: both of its words, from the left margin to the right one. */
    private val acmeLine = PageBox(0.0f, 0.0f, 1.0f, 0.1f)

    @Test
    fun `a literal written inside the cited box is grounded`() {
        assertThat(Grounding.literalAt(page, acmeLine, "Acme Ltd")).isTrue()
    }

    @Test
    fun `a literal is compared without case, spacing or punctuation`() {
        assertThat(Grounding.literalAt(page, acmeLine, "acme-ltd")).isTrue()
        assertThat(Grounding.literalAt(page, acmeLine, "ACME   LTD")).isTrue()
    }

    @Test
    fun `a literal cited to a box where it is not is rejected`() {
        val elsewhere = PageBox(0.05f, 0.5f, 0.5f, 0.6f)
        assertThat(Grounding.literalAt(page, elsewhere, "Acme Ltd")).isFalse()
    }

    @Test
    fun `a literal that is not on the page at all is rejected`() {
        assertThat(Grounding.literalAt(page, acmeLine, "Globex Corporation")).isFalse()
    }

    @Test
    fun `a literal spread over a box that holds only part of it is rejected`() {
        val halfOfAcme = PageBox(0.05f, 0.02f, 0.2f, 0.1f)
        assertThat(Grounding.literalAt(page, halfOfAcme, "Acme Ltd")).isFalse()
    }

    @Test
    fun `an empty literal is never grounded`() {
        assertThat(Grounding.literalAt(page, acmeLine, "  -  ")).isFalse()
    }

    @Test
    fun `a value that is part of its source text is derived from it`() {
        assertThat(Grounding.derivedFrom("Acme", "info@acme.com")).isTrue()
        assertThat(Grounding.derivedFrom("Acme Corp", "https://www.acme-corp.co.uk/contact")).isTrue()
    }

    @Test
    fun `a value that is not in its source text is not derived from it`() {
        assertThat(Grounding.derivedFrom("Globex", "info@acme.com")).isFalse()
    }

    @Test
    fun `a value too short to mean anything is never derived`() {
        assertThat(Grounding.derivedFrom("A", "info@acme.com")).isFalse()
        assertThat(Grounding.derivedFrom("in", "info@acme.com")).isFalse()
    }

    @Test
    fun `key keeps letters and digits in lower case, of any script`() {
        assertThat(Grounding.key("Müller & Söhne, GmbH!")).isEqualTo("müllersöhnegmbh")
        assertThat(Grounding.key("INV-1042")).isEqualTo("inv1042")
        assertThat(Grounding.key(" . ")).isEmpty()
    }

    @Test
    fun `a box holds another box that lies inside it, within tolerance`() {
        val outer = PageBox(0.1f, 0.1f, 0.5f, 0.5f)
        assertThat(outer.holds(PageBox(0.2f, 0.2f, 0.4f, 0.4f))).isTrue()
        assertThat(outer.holds(PageBox(0.095f, 0.2f, 0.4f, 0.4f))).isTrue()
        assertThat(outer.holds(PageBox(0.05f, 0.2f, 0.4f, 0.4f))).isFalse()
    }
}
