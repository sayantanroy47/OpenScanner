// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class StampPreviewTest {
    @Test
    fun footerTakesThePageAndThePageCount() {
        val preview = stampPreviewOf(StampForm(footerText = "Page {page} of {pages}"), page = 1, pages = 12, title = "Tax")
        assertThat(preview.footer).isEqualTo("Page 1 of 12")
    }

    @Test
    fun titleTokenTakesTheDocumentTitle() {
        val preview = stampPreviewOf(StampForm(headerText = "{title}"), page = 1, pages = 3, title = "Tenancy")
        assertThat(preview.header).isEqualTo("Tenancy")
    }

    @Test
    fun aBlankLineIsNotDrawn() {
        val preview = stampPreviewOf(StampForm(headerText = "  ", footerText = ""), page = 1, pages = 3, title = "")
        assertThat(preview.header).isNull()
        assertThat(preview.footer).isNull()
    }

    @Test
    fun batesNumbersFollowThePageFromTheStart() {
        val form = StampForm(batesOn = true, batesPrefix = "ABC-", batesStart = "7", batesDigits = "4")
        assertThat(stampPreviewOf(form, page = 2, pages = 5, title = "").bates).isEqualTo("ABC-0008")
    }

    @Test
    fun batesNumbersNeedAStartThatReads() {
        val form = StampForm(batesOn = true, batesStart = "x", batesDigits = "4")
        assertThat(stampPreviewOf(form, page = 1, pages = 5, title = "").bates).isNull()
    }

    @Test
    fun exhibitLettersFollowThePage() {
        val form = StampForm(exhibitOn = true, exhibitPrefix = "Exhibit ")
        assertThat(stampPreviewOf(form, page = 1, pages = 5, title = "").exhibit).isEqualTo("Exhibit A")
        assertThat(stampPreviewOf(form, page = 27, pages = 30, title = "").exhibit).isEqualTo("Exhibit AA")
    }

    @Test
    fun exhibitNumbersStartAtOne() {
        val form = StampForm(exhibitOn = true, exhibitPrefix = "", exhibitNumbers = true)
        assertThat(stampPreviewOf(form, page = 3, pages = 5, title = "").exhibit).isEqualTo("3")
    }

    @Test
    fun watermarkOpacityIsAPercentOfOne() {
        val preview = stampPreviewOf(StampForm(watermarkOpacity = "40"), page = 1, pages = 1, title = "")
        assertThat(preview.watermarkOpacity).isWithin(1e-6f).of(0.4f)
    }

    @Test
    fun aBlankWatermarkTextDrawsNothing() {
        assertThat(stampPreviewOf(StampForm(watermarkText = " "), page = 1, pages = 1, title = "").watermark).isNull()
    }

    @Test
    fun aWatermarkWhoseNumbersDoNotReadIsNotDrawn() {
        assertThat(stampPreviewOf(StampForm(watermarkText = "DRAFT", watermarkAngle = "steep"), 1, 1, "").watermark).isNull()
        assertThat(stampPreviewOf(StampForm(watermarkText = "DRAFT", watermarkOpacity = "faint"), 1, 1, "").watermark).isNull()
        assertThat(stampPreviewOf(StampForm(watermarkText = "DRAFT"), 1, 1, "").watermark).isEqualTo("DRAFT")
    }

    @Test
    fun watermarkAngleIsTheAngleTheFormGives() {
        assertThat(stampPreviewOf(StampForm(watermarkText = "DRAFT", watermarkAngle = "30"), 1, 1, "").watermarkRotation)
            .isWithin(1e-6f).of(30f)
    }
}
