// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.FakeImageOps
import app.openscanner.engine.imaging.RedactRegion
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.time.Instant

class MaskingPageSourceTest {
    private val document = Document(
        id = DocumentId("d1"),
        title = "Card",
        createdAt = Instant.fromEpochMilliseconds(0),
        updatedAt = Instant.fromEpochMilliseconds(0),
    )

    private val region = RedactRegion(0.1f, 0.2f, 0.5f, 0.3f)

    private fun basePages(): List<ExportPage> = listOf(
        ExportPage(0, byteArrayOf(1, 2, 3), 8, 8),
        ExportPage(1, byteArrayOf(4, 5, 6), 8, 8),
    )

    private fun source(pages: List<ExportPage>, key: String = "base-key") = object : PageSource {
        override suspend fun pages(document: Document, spec: ExportSpec, rendered: Boolean): List<ExportPage> = pages

        override suspend fun contentKey(document: Document, spec: ExportSpec): String = key
    }

    @Test
    fun a_spec_without_masks_passes_the_pages_through_untouched() = runTest {
        val imageOps = FakeImageOps()
        val pages = basePages()
        val masking = MaskingPageSource(source(pages), imageOps)

        val out = masking.pages(document, ExportSpec(format = ExportFormat.PDF), rendered = true)

        assertThat(out).containsExactlyElementsIn(pages).inOrder()
        assertThat(imageOps.redactions).isEmpty()
    }

    @Test
    fun only_the_masked_page_is_redacted_and_the_others_are_the_originals() = runTest {
        val imageOps = FakeImageOps()
        val pages = basePages()
        val masking = MaskingPageSource(source(pages), imageOps)
        val spec = ExportSpec(format = ExportFormat.JPG, masks = listOf(PageMask(1, listOf(region))))

        val out = masking.pages(document, spec, rendered = true)

        assertThat(out[0]).isSameInstanceAs(pages[0])
        assertThat(imageOps.redactions).hasSize(1)
        assertThat(imageOps.redactions.single().first.map { it.toInt() }).containsExactly(4, 5, 6).inOrder()
        assertThat(imageOps.redactions.single().second).containsExactly(region)
    }

    @Test
    fun the_redacted_picture_is_the_one_the_engine_returned_and_keeps_its_index_and_sheet() = runTest {
        val imageOps = FakeImageOps()
        val masking = MaskingPageSource(source(basePages()), imageOps)
        val spec = ExportSpec(format = ExportFormat.JPG, masks = listOf(PageMask(1, listOf(region))))

        val page = masking.pages(document, spec, rendered = true)[1]

        assertThat(page.index).isEqualTo(1)
        assertThat(page.jpeg.map { it.toInt() }).containsExactly(4, 5, 6, 7).inOrder()
        assertThat(page.widthPx).isEqualTo(8)
        assertThat(page.sheetWidthPx).isEqualTo(8)
    }

    @Test
    fun several_masks_for_one_page_are_all_painted_in_one_pass() = runTest {
        val imageOps = FakeImageOps()
        val other = RedactRegion(0.6f, 0.6f, 0.9f, 0.7f)
        val masking = MaskingPageSource(source(basePages()), imageOps)
        val spec = ExportSpec(
            format = ExportFormat.JPG,
            masks = listOf(PageMask(0, listOf(region)), PageMask(0, listOf(other))),
        )

        masking.pages(document, spec, rendered = true)

        assertThat(imageOps.redactions.single().second).containsExactly(region, other).inOrder()
    }

    @Test
    fun a_bilevel_page_is_cleared_bit_by_bit_without_asking_the_engine() = runTest {
        val imageOps = FakeImageOps()
        val bits = ByteArray(2 * 2) { 0xFF.toByte() }
        val bilevel = ExportPage(
            index = 0,
            load = { ByteArray(0) },
            widthPx = 16,
            heightPx = 2,
            bilevel = bits,
            sheetWidthPx = 1600,
            sheetHeightPx = 200,
        )
        val masking = MaskingPageSource(source(listOf(bilevel)), imageOps)
        val spec = ExportSpec(
            format = ExportFormat.PDF,
            oneBit = true,
            masks = listOf(PageMask(0, listOf(RedactRegion(0f, 0f, 0.5f, 0.5f)))),
        )

        val page = masking.pages(document, spec, rendered = true).single()

        assertThat(imageOps.redactions).isEmpty()
        assertThat(page.bilevel!!.toList().map { it.toInt() and 0xFF })
            .containsExactly(0x00, 0xFF, 0xFF, 0xFF).inOrder()
        assertThat(page.sheetWidthPx).isEqualTo(1600)
        assertThat(page.sheetHeightPx).isEqualTo(200)
        // The original bits are not changed, so the unmasked export that shares the same render is still whole.
        assertThat(bits.all { it == 0xFF.toByte() }).isTrue()
    }

    @Test
    fun the_content_key_is_the_wrapped_sources_key() = runTest {
        val masking = MaskingPageSource(source(basePages(), key = "render-42"), FakeImageOps())

        assertThat(masking.contentKey(document, ExportSpec(format = ExportFormat.PDF))).isEqualTo("render-42")
    }

    @Test
    fun a_page_with_a_mask_for_another_index_is_left_alone() = runTest {
        val imageOps = FakeImageOps()
        val masking = MaskingPageSource(source(basePages()), imageOps)
        val spec = ExportSpec(format = ExportFormat.JPG, masks = listOf(PageMask(9, listOf(region))))

        masking.pages(document, spec, rendered = true)

        assertThat(imageOps.redactions).isEmpty()
    }
}

class BilevelRedactionTest {
    @Test
    fun a_region_over_the_left_half_of_the_top_row_clears_those_bits_only() {
        // Sixteen pixels wide, two rows: 1 is white, so the top row's first byte goes to zero and the rest stays white.
        val bits = ByteArray(4) { 0xFF.toByte() }

        val out = BilevelRedaction.clear(bits, 16, 2, listOf(RedactRegion(0f, 0f, 0.5f, 0.5f)))

        assertThat(out.map { it.toInt() and 0xFF }).containsExactly(0x00, 0xFF, 0xFF, 0xFF).inOrder()
    }

    @Test
    fun a_region_that_ends_inside_a_byte_clears_the_pixels_it_touches() {
        val bits = ByteArray(4) { 0xFF.toByte() }

        // Right edge at 0.1 of 16 pixels is 1.6, which rounds outwards to 2: the first two pixels of the top row.
        val out = BilevelRedaction.clear(bits, 16, 2, listOf(RedactRegion(0f, 0f, 0.1f, 1f)))

        assertThat(out[0].toInt() and 0xFF).isEqualTo(0x3F)
        assertThat(out[2].toInt() and 0xFF).isEqualTo(0x3F)
    }

    @Test
    fun a_region_over_the_whole_page_leaves_no_white_pixel() {
        val out = BilevelRedaction.clear(ByteArray(4) { 0xFF.toByte() }, 16, 2, listOf(RedactRegion(0f, 0f, 1f, 1f)))

        assertThat(out.all { it == 0.toByte() }).isTrue()
    }

    @Test
    fun the_input_is_not_changed() {
        val bits = ByteArray(4) { 0xFF.toByte() }

        BilevelRedaction.clear(bits, 16, 2, listOf(RedactRegion(0f, 0f, 1f, 1f)))

        assertThat(bits.all { it == 0xFF.toByte() }).isTrue()
    }

    @Test
    fun a_region_outside_the_page_or_bits_too_short_for_it_is_refused() {
        val bits = ByteArray(4) { 0xFF.toByte() }
        val invalid = runCatching { BilevelRedaction.clear(bits, 16, 2, listOf(RedactRegion(0.5f, 0f, 1.5f, 1f))) }
        val short = runCatching { BilevelRedaction.clear(ByteArray(1), 16, 2, emptyList()) }

        assertThat(invalid.isFailure).isTrue()
        assertThat(short.isFailure).isTrue()
    }

    @Test
    fun a_row_of_a_width_that_is_not_a_whole_number_of_bytes_is_cleared_at_its_own_edge() {
        // Ten pixels wide: two bytes a row, the second holding pixels 8 and 9 in its top two bits.
        val bits = ByteArray(2) { 0xFF.toByte() }

        val out = BilevelRedaction.clear(bits, 10, 1, listOf(RedactRegion(0.8f, 0f, 1f, 1f)))

        assertThat(out[1].toInt() and 0xFF).isEqualTo(0x3F)
        assertThat(out[0].toInt() and 0xFF).isEqualTo(0xFF)
    }
}

class ExportSpecMaskKeyTest {
    @Test
    fun a_spec_without_masks_keeps_the_key_it_had_before_masks_existed() {
        val plain = ExportSpec(format = ExportFormat.PDF)

        assertThat(plain.cacheKey("content")).isEqualTo(ExportSpec(format = ExportFormat.PDF).cacheKey("content"))
    }

    @Test
    fun a_masked_copy_is_a_different_export_from_the_original() {
        val plain = ExportSpec(format = ExportFormat.PDF)
        val masked = plain.copy(masks = listOf(PageMask(0, listOf(RedactRegion(0.1f, 0.1f, 0.2f, 0.2f)))))

        assertThat(masked.cacheKey("content")).isNotEqualTo(plain.cacheKey("content"))
    }

    @Test
    fun moving_one_mask_by_a_hair_is_a_different_export() {
        val first = ExportSpec(format = ExportFormat.PDF, masks = listOf(PageMask(0, listOf(RedactRegion(0.1f, 0.1f, 0.2f, 0.2f)))))
        val moved = ExportSpec(format = ExportFormat.PDF, masks = listOf(PageMask(0, listOf(RedactRegion(0.1f, 0.1f, 0.2f, 0.25f)))))

        assertThat(moved.cacheKey("content")).isNotEqualTo(first.cacheKey("content"))
    }

    @Test
    fun the_order_of_the_masks_does_not_change_the_key() {
        val a = PageMask(0, listOf(RedactRegion(0.1f, 0.1f, 0.2f, 0.2f)))
        val b = PageMask(1, listOf(RedactRegion(0.3f, 0.3f, 0.4f, 0.4f)))

        assertThat(ExportSpec(format = ExportFormat.PDF, masks = listOf(a, b)).cacheKey("c"))
            .isEqualTo(ExportSpec(format = ExportFormat.PDF, masks = listOf(b, a)).cacheKey("c"))
    }
}
