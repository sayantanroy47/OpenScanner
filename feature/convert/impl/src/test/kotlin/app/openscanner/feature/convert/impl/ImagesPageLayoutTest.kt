// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import app.openscanner.core.domain.convert.ImagePageSize
import app.openscanner.core.domain.convert.PageMargin
import app.openscanner.core.domain.convert.PageOrientation
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The composed page the preview draws: its shape, the picture's box and the margin guides follow the converter's rules. */
class ImagesPageLayoutTest {
    @Test
    fun `an A4 page is portrait unless the picture is wider than it is tall`() {
        val square = ImagesPageLayout.of(ImagePageSize.A4, PageOrientation.AUTO, PageMargin.NONE, 1000, 1000)
        assertThat(square.aspect).isWithin(0.001f).of(210f / 297f)
    }

    @Test
    fun `automatic orientation turns an A4 page for a wide picture`() {
        val wide = ImagesPageLayout.of(ImagePageSize.A4, PageOrientation.AUTO, PageMargin.NONE, 2000, 1000)
        assertThat(wide.aspect).isWithin(0.001f).of(297f / 210f)
    }

    @Test
    fun `a chosen orientation wins over the picture's shape`() {
        val forcedPortrait = ImagesPageLayout.of(ImagePageSize.A4, PageOrientation.PORTRAIT, PageMargin.NONE, 2000, 1000)
        val forcedLandscape = ImagesPageLayout.of(ImagePageSize.A4, PageOrientation.LANDSCAPE, PageMargin.NONE, 1000, 2000)
        assertThat(forcedPortrait.aspect).isWithin(0.001f).of(210f / 297f)
        assertThat(forcedLandscape.aspect).isWithin(0.001f).of(297f / 210f)
    }

    @Test
    fun `Letter is its own shape`() {
        val letter = ImagesPageLayout.of(ImagePageSize.LETTER, PageOrientation.PORTRAIT, PageMargin.NONE, 100, 100)
        assertThat(letter.aspect).isWithin(0.001f).of(215.9f / 279.4f)
    }

    @Test
    fun `a square picture fills the width of a portrait A4 page and sits centred vertically`() {
        val layout = ImagesPageLayout.of(ImagePageSize.A4, PageOrientation.AUTO, PageMargin.NONE, 1000, 1000)
        assertThat(layout.picture.width).isWithin(0.001f).of(1f)
        assertThat(layout.picture.height).isWithin(0.001f).of(layout.aspect)
        assertThat(layout.picture.top).isWithin(0.001f).of((1f - layout.aspect) / 2f)
        assertThat(layout.picture.left).isWithin(0.001f).of(0f)
    }

    @Test
    fun `the margin is a guide inside the page, as a fraction of its width and height`() {
        val small = ImagesPageLayout.of(ImagePageSize.A4, PageOrientation.PORTRAIT, PageMargin.SMALL, 1000, 1000)
        val expectedX = 18f / (210f / 25.4f * 72f)
        assertThat(small.guideX).isWithin(0.0005f).of(expectedX)
        assertThat(small.guideY).isWithin(0.0005f).of(expectedX * small.aspect)
    }

    @Test
    fun `no margin draws no guide`() {
        val none = ImagesPageLayout.of(ImagePageSize.A4, PageOrientation.AUTO, PageMargin.NONE, 1000, 1000)
        assertThat(none.guideX).isEqualTo(0f)
        assertThat(none.guideY).isEqualTo(0f)
    }

    @Test
    fun `an original-size page is the picture itself, with no margin`() {
        val original = ImagesPageLayout.of(ImagePageSize.ORIGINAL, PageOrientation.PORTRAIT, PageMargin.LARGE, 400, 300)
        assertThat(original.aspect).isWithin(0.001f).of(400f / 300f)
        assertThat(original.picture).isEqualTo(PictureBox(0f, 0f, 1f, 1f))
        assertThat(original.guideX).isEqualTo(0f)
    }

    @Test
    fun `a picture with no size is still a page, never a division by zero`() {
        val unknown = ImagesPageLayout.of(ImagePageSize.A4, PageOrientation.AUTO, PageMargin.SMALL, 0, 0)
        assertThat(unknown.aspect).isWithin(0.001f).of(210f / 297f)
    }

    @Test
    fun `progress is a fraction of the pages made, and no count before the job knows its total`() {
        assertThat(progressFraction(0, 0)).isEqualTo(0f)
        assertThat(progressFraction(3, 12)).isWithin(0.0001f).of(0.25f)
        assertThat(progressFraction(20, 12)).isEqualTo(1f)
    }
}
