// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.rules.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The delete snackbar names an automation briefly (R.7 fix): a short name whole, a long sentence cut at a word with an ellipsis. */
class SnackbarNameTest {
    @Test
    fun `a short name is shown whole`() {
        assertThat(snackbarName("Receipts to Expenses")).isEqualTo("Receipts to Expenses")
    }

    @Test
    fun `surrounding space and inner runs of space are tidied`() {
        assertThat(snackbarName("  Receipts   to  Expenses  ")).isEqualTo("Receipts to Expenses")
    }

    @Test
    fun `a long sentence is cut at a word and ends with an ellipsis`() {
        val sentence = "When a document arrives, add it to Expenses and file it under Warranties"

        val shown = snackbarName(sentence)

        assertThat(shown).isEqualTo("When a document arrives…")
        assertThat(shown.length).isAtMost(SNACKBAR_NAME_LENGTH + 1)
        assertThat(sentence).startsWith(shown.dropLast(1))
    }

    @Test
    fun `a single long word is cut without a space to end at`() {
        val shown = snackbarName("Supercalifragilisticexpialidocious-automation-name")

        assertThat(shown).endsWith("…")
        assertThat(shown.length).isAtMost(SNACKBAR_NAME_LENGTH + 1)
    }

    @Test
    fun `the cut never leaves a dangling space before the ellipsis`() {
        val shown = snackbarName("Add the scan to the folder named Taxes and Receipts for this year")

        assertThat(shown).doesNotContain(" …")
    }

    @Test
    fun `an empty name stays empty`() {
        assertThat(snackbarName("   ")).isEmpty()
    }
}
