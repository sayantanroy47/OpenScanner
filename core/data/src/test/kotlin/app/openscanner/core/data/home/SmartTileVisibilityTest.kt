// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.home

import app.openscanner.core.model.HomeTile
import app.openscanner.core.model.HomeTileKind
import org.junit.Assert.assertEquals
import org.junit.Test

/** A smart folder's tile is drawn only while its folder exists, and the kinds stay apart (M6 6.4, FR-UX-013). */
class SmartTileVisibilityTest {
    private fun smart(id: String, target: String, position: Int) =
        HomeTile(id = id, kind = HomeTileKind.SMART, targetId = target, position = position)

    @Test
    fun aSmartFolderTileIsDrawnWhileTheFolderIsThere() {
        val tiles = listOf(smart("t1", "sf-1", 0))
        val live = setOf(HomeTileKind.SMART to "sf-1")
        assertEquals(listOf("t1"), HomeOrder.visible(tiles, live).map { it.id })
    }

    @Test
    fun aSmartFolderTileIsHiddenOnceTheFolderIsDeleted() {
        val tiles = listOf(smart("t1", "sf-gone", 0))
        assertEquals(emptyList<HomeTile>(), HomeOrder.visible(tiles, emptySet()))
    }

    @Test
    fun aSmartFolderTileDoesNotTakeAFolderOrKitWithTheSameId() {
        val tiles = listOf(smart("t1", "same", 0))
        val live = setOf(HomeTileKind.FOLDER to "same", HomeTileKind.KIT to "same")
        assertEquals(emptyList<HomeTile>(), HomeOrder.visible(tiles, live))
    }

    @Test
    fun smartTilesMoveWithTheRestOfHome() {
        val ids = listOf("shelf", "smart-a", "smart-b")
        assertEquals(listOf("shelf", "smart-b", "smart-a"), HomeOrder.moved(ids, "smart-b", -1))
        assertEquals(listOf("smart-b", "shelf", "smart-a"), HomeOrder.moved(ids, "smart-b", -2))
    }
}
