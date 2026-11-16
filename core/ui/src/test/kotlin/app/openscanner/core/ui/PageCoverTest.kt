// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageCoverTest {
    private val tile = Size(160f, 220f)

    @Test
    fun `an upright page fills the tile and keeps its top`() {
        val page = Size(1240f, 1754f)
        val factor = PageCover.Scale.computeScaleFactor(page, tile)

        // Filled: the scaled page is at least as large as the tile both ways.
        assertTrue(page.width * factor.scaleX >= tile.width - 0.01f)
        assertTrue(page.height * factor.scaleY >= tile.height - 0.01f)
        assertEquals(IntOffset(0, 0), PageCover.offsetIn(160, 226, 160, 220))
    }

    @Test
    fun `a wide page is shown whole in the middle of the tile`() {
        // A card: before, only its middle showed, with its words cut at both sides.
        val card = Size(1600f, 1000f)
        val factor = PageCover.Scale.computeScaleFactor(card, tile)

        assertEquals(tile.width, card.width * factor.scaleX, 0.01f)
        assertTrue(card.height * factor.scaleY <= tile.height)
        assertEquals(IntOffset(0, 60), PageCover.offsetIn(160, 100, 160, 220))
    }

    @Test
    fun `a square page counts as upright`() {
        assertFalse(PageCover.isWide(1000f, 1000f))
        assertTrue(PageCover.isWide(1001f, 1000f))
        assertFalse(PageCover.isWide(0f, 0f))
    }
}
