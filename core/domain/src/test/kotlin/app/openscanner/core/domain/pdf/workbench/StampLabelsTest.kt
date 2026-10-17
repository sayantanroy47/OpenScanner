// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf.workbench

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class StampLabelsTest {
    @Test
    fun `a bates number is the prefix and the number padded to the digit count`() {
        val bates = BatesNumbering(prefix = "ABC", start = 1, digits = 6)

        assertThat(bates.format(0)).isEqualTo("ABC000001")
        assertThat(bates.format(41)).isEqualTo("ABC000042")
    }

    @Test
    fun `a bates number starts counting from its start, not from one`() {
        assertThat(BatesNumbering("", start = 100, digits = 4).format(0)).isEqualTo("0100")
        assertThat(BatesNumbering("", start = 100, digits = 4).format(2)).isEqualTo("0102")
    }

    @Test
    fun `a bates number wider than its digits is written in full, not cut`() {
        assertThat(BatesNumbering("P", start = 99_999, digits = 3).format(1)).isEqualTo("P100000")
    }

    @Test
    fun `a bates prefix may be empty`() {
        assertThat(BatesNumbering("", start = 7, digits = 2).format(0)).isEqualTo("07")
    }

    @Test
    fun `a bates number has between one and twelve digits`() {
        assertThat(runCatching { BatesNumbering("", 1, 0) }.isFailure).isTrue()
        assertThat(runCatching { BatesNumbering("", 1, 13) }.isFailure).isTrue()
        assertThat(BatesNumbering("", 1, 12).format(0)).isEqualTo("000000000001")
    }

    @Test
    fun `a bates start cannot be negative and the prefix has a length limit`() {
        assertThat(runCatching { BatesNumbering("", -1, 3) }.isFailure).isTrue()
        assertThat(runCatching { BatesNumbering("X".repeat(41), 1, 3) }.isFailure).isTrue()
        assertThat(BatesNumbering("X".repeat(40), 1, 3).format(0)).hasLength(43)
    }

    @Test
    fun `a bates format of a negative index is refused`() {
        assertThat(runCatching { BatesNumbering("A", 1, 3).format(-1) }.isFailure).isTrue()
    }

    @Test
    fun `letters count A to Z and then wrap to double letters like a spreadsheet`() {
        assertThat(ExhibitStamp.letters(0)).isEqualTo("A")
        assertThat(ExhibitStamp.letters(1)).isEqualTo("B")
        assertThat(ExhibitStamp.letters(25)).isEqualTo("Z")
        assertThat(ExhibitStamp.letters(26)).isEqualTo("AA")
        assertThat(ExhibitStamp.letters(27)).isEqualTo("AB")
        assertThat(ExhibitStamp.letters(51)).isEqualTo("AZ")
        assertThat(ExhibitStamp.letters(52)).isEqualTo("BA")
        assertThat(ExhibitStamp.letters(701)).isEqualTo("ZZ")
        assertThat(ExhibitStamp.letters(702)).isEqualTo("AAA")
    }

    @Test
    fun `letters never repeat over a long run`() {
        val labels = (0 until 2000).map { ExhibitStamp.letters(it) }

        assertThat(labels.toSet()).hasSize(2000)
    }

    @Test
    fun `an exhibit stamp counts letters from its start`() {
        val exhibit = ExhibitStamp(prefix = "Exhibit ", numbering = ExhibitNumbering.LETTERS)

        assertThat(exhibit.format(0)).isEqualTo("Exhibit A")
        assertThat(exhibit.format(2)).isEqualTo("Exhibit C")
    }

    @Test
    fun `an exhibit stamp can start partway through the letters`() {
        assertThat(ExhibitStamp("Exhibit ", ExhibitNumbering.LETTERS, start = 4).format(0)).isEqualTo("Exhibit E")
    }

    @Test
    fun `an annexure stamp counts numbers from one`() {
        val annexure = ExhibitStamp(prefix = "Annexure P-", numbering = ExhibitNumbering.NUMBERS, start = 0)

        assertThat(annexure.format(0)).isEqualTo("Annexure P-1")
        assertThat(annexure.format(9)).isEqualTo("Annexure P-10")
    }

    @Test
    fun `an exhibit numbering cannot start below zero or take a long prefix`() {
        assertThat(runCatching { ExhibitStamp("", ExhibitNumbering.LETTERS, start = -1) }.isFailure).isTrue()
        assertThat(runCatching { ExhibitStamp("Y".repeat(41), ExhibitNumbering.NUMBERS) }.isFailure).isTrue()
    }

    @Test
    fun `letters of a negative position are refused`() {
        assertThat(runCatching { ExhibitStamp.letters(-1) }.isFailure).isTrue()
    }
}
