// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import app.openscanner.core.domain.pdf.CompressPreset
import app.openscanner.engine.pdf.PdfColorMode
import app.openscanner.engine.pdf.PdfCompression
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CompressChoiceTest {
    @Test
    fun `a grey colour keeps the quality's resolution and JPEG quality and only changes the tone`() {
        val setting = CompressChoice(CompressQuality.BALANCED, CompressColour.GREY).setting

        assertThat(setting.maxDpi).isEqualTo(CompressPreset.BALANCED.setting.maxDpi)
        assertThat(setting.jpegQuality).isEqualTo(CompressPreset.BALANCED.setting.jpegQuality)
        assertThat(setting.colorMode).isEqualTo(PdfColorMode.GRAYSCALE)
    }

    @Test
    fun `in colour is the preset the quality names`() {
        assertThat(CompressChoice(CompressQuality.BEST, CompressColour.IN_COLOUR).setting)
            .isEqualTo(CompressPreset.HIGH_QUALITY.setting)
    }

    @Test
    fun `black and white is the bilevel mode at every quality`() {
        CompressQuality.entries.forEach { quality ->
            assertThat(CompressChoice(quality, CompressColour.BLACK_AND_WHITE).setting.colorMode)
                .isEqualTo(PdfColorMode.BLACK_AND_WHITE)
        }
    }

    @Test
    fun `the preview scale is one at the best quality and follows the resolution below it`() {
        assertThat(CompressPreviewScale.scaleFor(CompressPreset.HIGH_QUALITY.setting)).isWithin(0.001f).of(1f)
        assertThat(CompressPreviewScale.scaleFor(CompressPreset.BALANCED.setting)).isWithin(0.001f).of(0.5f)
        assertThat(CompressPreviewScale.scaleFor(CompressPreset.SMALLEST.setting)).isWithin(0.001f).of(0.24f)
    }

    @Test
    fun `the preview scale never falls below its least, so the smallest setting still reads as a page`() {
        val lowest = PdfCompression(maxDpi = 36, jpegQuality = 50)

        assertThat(CompressPreviewScale.scaleFor(lowest)).isWithin(0.001f).of(CompressPreviewScale.MIN_SCALE)
    }
}
