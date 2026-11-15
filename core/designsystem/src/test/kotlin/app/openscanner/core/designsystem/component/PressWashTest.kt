// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A control with no ripple shows its press as a faint wash that is there only while the finger holds it. Before this the wash did
 * not exist, so a press on a text button, an icon button, a chip or a row under reduce motion changed nothing on screen.
 */
class PressWashTest {
    @Test
    fun `the pressed wash is absent at rest and visible while pressed`() {
        assertEquals(0f, pressWashAlpha(pressed = false), 0f)
        assertTrue("a press must be visible: ${pressWashAlpha(pressed = true)}", pressWashAlpha(pressed = true) >= 0.08f)
    }
}
