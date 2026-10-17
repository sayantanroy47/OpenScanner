// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.home

import app.openscanner.core.model.HomeTile
import app.openscanner.core.model.HomeTileKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The order of Home's tiles and which of them are drawn (FR-UX-013). */
class HomeOrderTest {
    private fun tile(id: String, kind: HomeTileKind, target: String, position: Int) =
        HomeTile(id = id, kind = kind, targetId = target, position = position)

    @Test
    fun aTileMovesOneEarlierBySwappingWithItsNeighbour() {
        assertEquals(listOf("b", "a", "c"), HomeOrder.moved(listOf("a", "b", "c"), "b", -1))
    }

    @Test
    fun aTileMovesOneLaterByswappingWithItsNeighbour() {
        assertEquals(listOf("a", "c", "b"), HomeOrder.moved(listOf("a", "b", "c"), "b", 1))
    }

    @Test
    fun aMoveFurtherThanOneStepJumpsThatManyPlaces() {
        assertEquals(listOf("b", "c", "a"), HomeOrder.moved(listOf("a", "b", "c"), "a", 2))
    }

    @Test
    fun movingTheFirstTileEarlierDoesNothing() {
        assertNull(HomeOrder.moved(listOf("a", "b"), "a", -1))
    }

    @Test
    fun movingTheLastTileLaterDoesNothing() {
        assertNull(HomeOrder.moved(listOf("a", "b"), "b", 1))
    }

    @Test
    fun aZeroMoveDoesNothing() {
        assertNull(HomeOrder.moved(listOf("a", "b"), "a", 0))
    }

    @Test
    fun anUnlistedTileDoesNothing() {
        assertNull(HomeOrder.moved(listOf("a", "b"), "zzz", 1))
    }

    @Test
    fun aMoveNeverDropsOrDuplicatesATile() {
        val ids = listOf("a", "b", "c", "d")
        val moved = HomeOrder.moved(ids, "c", -2)!!
        assertEquals(ids.sorted(), moved.sorted())
        assertEquals(listOf("c", "a", "b", "d"), moved)
    }

    @Test
    fun aTileWhoseFolderWasRemovedIsNotDrawn() {
        val tiles = listOf(
            tile("1", HomeTileKind.FOLDER, "f-gone", 0),
            tile("2", HomeTileKind.FOLDER, "f-here", 1),
        )
        val visible = HomeOrder.visible(tiles, setOf(HomeTileKind.FOLDER to "f-here"))
        assertEquals(listOf("2"), visible.map { it.id })
    }

    @Test
    fun theShelfIsAlwaysDrawn() {
        val tiles = listOf(tile("s", HomeTileKind.SHELF, HomeTile.SHELF_TARGET, 0))
        assertEquals(listOf("s"), HomeOrder.visible(tiles, emptySet()).map { it.id })
    }

    @Test
    fun aKindIsNotMatchedByAnotherKindsTarget() {
        val tiles = listOf(tile("k", HomeTileKind.KIT, "same-id", 0))
        assertEquals(emptyList<HomeTile>(), HomeOrder.visible(tiles, setOf(HomeTileKind.PERSON to "same-id")))
    }

    @Test
    fun visibleTilesComeInPositionOrder() {
        val tiles = listOf(
            tile("late", HomeTileKind.PERSON, "p", 5),
            tile("early", HomeTileKind.KIT, "k", 1),
            tile("shelf", HomeTileKind.SHELF, HomeTile.SHELF_TARGET, 3),
        )
        val live = setOf(HomeTileKind.PERSON to "p", HomeTileKind.KIT to "k")
        assertEquals(listOf("early", "shelf", "late"), HomeOrder.visible(tiles, live).map { it.id })
    }
}
