// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.kit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The rules a kit's checklist and names follow (FR-LIB-017). */
class KitRulesTest {
    @Test
    fun aLineMovesUpBySwappingWithTheLineAbove() {
        assertEquals(listOf("b", "a", "c"), KitOrder.moved(listOf("a", "b", "c"), "b", -1))
    }

    @Test
    fun aLineMovesDownBySwappingWithTheLineBelow() {
        assertEquals(listOf("a", "c", "b"), KitOrder.moved(listOf("a", "b", "c"), "b", 1))
    }

    @Test
    fun theFirstLineCannotMoveUp() {
        assertNull(KitOrder.moved(listOf("a", "b"), "a", -1))
    }

    @Test
    fun theLastLineCannotMoveDown() {
        assertNull(KitOrder.moved(listOf("a", "b"), "b", 1))
    }

    @Test
    fun aLineNotInTheChecklistCannotMove() {
        assertNull(KitOrder.moved(listOf("a", "b"), "zzz", 1))
    }

    @Test
    fun aKitNameIsTrimmedAndInternalSpacesCollapse() {
        assertEquals("Visa for Japan", KitText.name("  Visa   for  Japan "))
    }

    @Test
    fun aBlankKitNameIsRefused() {
        assertNull(KitText.name("   "))
        assertNull(KitText.name(""))
    }

    @Test
    fun aKitNameLongerThanTheLimitIsRefused() {
        assertEquals(KitText.MAX_LENGTH, KitText.name("a".repeat(KitText.MAX_LENGTH))?.length)
        assertNull(KitText.name("a".repeat(KitText.MAX_LENGTH + 1)))
    }
}
