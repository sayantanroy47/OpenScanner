// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PdfColorModeTest {
    @Test
    fun `the native writer receives keep, grey and black and white as 0, 1 and 2`() {
        assertThat(PdfColorMode.KEEP.code).isEqualTo(0)
        assertThat(PdfColorMode.GRAYSCALE.code).isEqualTo(1)
        assertThat(PdfColorMode.BLACK_AND_WHITE.code).isEqualTo(2)
    }

    @Test
    fun `a compression keeps the colour unless it is told otherwise`() {
        assertThat(PdfCompression(maxDpi = 150, jpegQuality = 75).colorMode).isEqualTo(PdfColorMode.KEEP)
    }

    @Test
    fun `the blank page size is US Letter and the blank marker is not a page index`() {
        assertThat(BLANK_PAGE_INDEX).isLessThan(0)
        assertThat(BLANK_PAGE_WIDTH_PT).isEqualTo(612f)
        assertThat(BLANK_PAGE_HEIGHT_PT).isEqualTo(792f)
    }
}
