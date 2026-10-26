// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PdfDeskTest {
    @Test
    fun partOfEachPageNamesThePartEachPageGoesInto() {
        assertThat(partOfEachPage(5, listOf(listOf(0, 1), listOf(3)))).containsExactly(0, 0, -1, 1, -1).inOrder()
    }

    @Test
    fun pagesThatAreNotInTheDocumentAreIgnored() {
        assertThat(partOfEachPage(2, listOf(listOf(1, 5)))).containsExactly(-1, 0).inOrder()
    }

    @Test
    fun writeFractionIsZeroBeforeAnyPageIsCounted() {
        assertThat(writeFraction(done = 0, total = 0)).isEqualTo(0f)
    }

    @Test
    fun writeFractionIsThePagesDoneOfThePagesInAll() {
        assertThat(writeFraction(done = 3, total = 12)).isWithin(1e-6f).of(0.25f)
    }

    @Test
    fun writeFractionNeverPassesOne() {
        assertThat(writeFraction(done = 14, total = 12)).isEqualTo(1f)
    }
}
