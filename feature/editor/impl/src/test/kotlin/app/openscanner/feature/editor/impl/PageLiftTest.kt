// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.editor.impl

import org.junit.Assert.assertEquals
import org.junit.Test

class PageLiftTest {
    @Test
    fun `the page is lifted by the part of its area the open sheet covers`() {
        // A window 1600 tall, a sheet 1030 tall (its top at 570), the page's area ending at 1214: 644 pixels are covered.
        assertEquals(644, pageLiftPx(open = true, sheetPx = 1030, areaBottomPx = 1214, windowPx = 1600))
    }

    @Test
    fun `nothing is lifted while the sheet is closed or not yet measured`() {
        assertEquals(0, pageLiftPx(open = false, sheetPx = 1030, areaBottomPx = 1214, windowPx = 1600))
        assertEquals(0, pageLiftPx(open = true, sheetPx = 0, areaBottomPx = 1214, windowPx = 1600))
        assertEquals(0, pageLiftPx(open = true, sheetPx = 1030, areaBottomPx = 1214, windowPx = 0))
    }

    @Test
    fun `a short sheet that ends below the page's area lifts nothing`() {
        assertEquals(0, pageLiftPx(open = true, sheetPx = 300, areaBottomPx = 1214, windowPx = 1600))
    }
}
