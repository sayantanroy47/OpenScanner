// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import org.junit.Assert.assertEquals
import org.junit.Test

/** The seconds on an undo ring stay inside its 24 dp ring at any text size; the offer's own words are not capped. */
class RingNumberFontScaleTest {
    @Test
    fun `the ring number keeps the person's scale up to the cap`() {
        assertEquals(1f, ringNumberFontScale(1f), 0f)
        assertEquals(1.2f, ringNumberFontScale(1.2f), 0f)
    }

    @Test
    fun `the ring number is capped at 200 percent text`() {
        assertEquals(1.2f, ringNumberFontScale(2f), 0f)
    }
}
