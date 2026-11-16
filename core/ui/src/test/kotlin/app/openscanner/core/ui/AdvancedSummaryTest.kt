// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Locale

/**
 * The Advanced row's subtitle (W2): what is inside, in plain words, and how many more ("Archive format, password,
 * 4 more"). The rule is pure; the sentence itself is a string resource.
 */
class AdvancedSummaryTest {
    @Test
    fun `nothing inside gives no subtitle`() {
        assertThat(AdvancedSummary.of(emptyList(), Locale.UK)).isEqualTo(AdvancedSummary.Empty)
        assertThat(AdvancedSummary.of(listOf(" ", ""), Locale.UK)).isEqualTo(AdvancedSummary.Empty)
    }

    @Test
    fun `up to three names are all listed, the first capitalised for the start of the line`() {
        assertThat(AdvancedSummary.of(listOf("password"), Locale.UK))
            .isEqualTo(AdvancedSummary.Names(listOf("Password")))
        assertThat(AdvancedSummary.of(listOf("archive format", "password", "sharpness"), Locale.UK))
            .isEqualTo(AdvancedSummary.Names(listOf("Archive format", "password", "sharpness")))
    }

    @Test
    fun `four or more list the first two and count the rest`() {
        val inside = listOf("archive format", "password", "sharpness", "text layer", "hidden details", "file name pattern")
        assertThat(AdvancedSummary.of(inside, Locale.UK))
            .isEqualTo(AdvancedSummary.NamesAndMore(first = "Archive format", second = "password", more = 4))
        assertThat(AdvancedSummary.of(inside.take(4), Locale.UK))
            .isEqualTo(AdvancedSummary.NamesAndMore(first = "Archive format", second = "password", more = 2))
    }

    @Test
    fun `blank names are skipped before counting`() {
        assertThat(AdvancedSummary.of(listOf("password", " ", "sharpness"), Locale.UK))
            .isEqualTo(AdvancedSummary.Names(listOf("Password", "sharpness")))
    }

    @Test
    fun `a name already capitalised is left as it is`() {
        assertThat(AdvancedSummary.of(listOf("PDF/A"), Locale.UK)).isEqualTo(AdvancedSummary.Names(listOf("PDF/A")))
    }

    @Test
    fun `the searchable term after the plain name is styled, wherever the brackets are`() {
        val faint = SpanStyle(fontWeight = FontWeight.Light)
        val styled = styleTerm("Sharpness (300 DPI)", "Sharpness", faint)
        assertThat(styled.text).isEqualTo("Sharpness (300 DPI)")
        assertThat(styled.spanStyles.single().start).isEqualTo("Sharpness".length)
        assertThat(styled.spanStyles.single().end).isEqualTo("Sharpness (300 DPI)".length)
    }

    @Test
    fun `a label that is only the plain name has no styled part`() {
        assertThat(styleTerm("Password", "Password", SpanStyle()).spanStyles).isEmpty()
    }
}
