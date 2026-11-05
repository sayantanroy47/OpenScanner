// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ViewerWorkspaceLabelTest {
    @Test
    fun `a tab's close button names the tab before what it does`() {
        assertEquals("Contract.pdf, Close tab", tabCloseLabel("Contract.pdf", "Close tab"))
    }

    @Test
    fun `two tabs close with two different labels`() {
        assertNotEquals(tabCloseLabel("Invoice", "Close tab"), tabCloseLabel("Receipt", "Close tab"))
    }
}
