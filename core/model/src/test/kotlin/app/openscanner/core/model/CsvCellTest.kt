// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The CSV formula rule (A11b-027): a formula is neutralised, a number is not touched. */
class CsvCellTest {
    @Test
    fun `a cell a spreadsheet would run gets an apostrophe`() {
        assertThat(CsvCell.safe("=HYPERLINK(\"http://x\")")).isEqualTo("'=HYPERLINK(\"http://x\")")
        assertThat(CsvCell.safe("+49 30 1234")).isEqualTo("'+49 30 1234")
        assertThat(CsvCell.safe("-- note")).isEqualTo("'-- note")
        assertThat(CsvCell.safe("@SUM(A1)")).isEqualTo("'@SUM(A1)")
        assertThat(CsvCell.safe("\tcmd")).isEqualTo("'\tcmd")
        assertThat(CsvCell.safe("-")).isEqualTo("'-")
    }

    @Test
    fun `a plain number stays a number`() {
        assertThat(CsvCell.safe("-12.50")).isEqualTo("-12.50")
        assertThat(CsvCell.safe("+3")).isEqualTo("+3")
        assertThat(CsvCell.safe("-1,234.56")).isEqualTo("-1,234.56")
        assertThat(CsvCell.safe("-1.5e3")).isEqualTo("-1.5e3")
    }

    @Test
    fun `ordinary text is left alone`() {
        assertThat(CsvCell.safe("Lidl receipt")).isEqualTo("Lidl receipt")
        assertThat(CsvCell.safe("")).isEqualTo("")
        assertThat(CsvCell.safe("a=b")).isEqualTo("a=b")
    }
}
