// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.model.Document
import app.openscanner.engine.imaging.ImageOps
import app.openscanner.engine.imaging.RedactRegion

/**
 * Wraps a [PageSource] so that the pages an export names in [ExportSpec.masks] come out with their masked regions
 * painted black (FR-SND-018).
 *
 * The wrapped source still decides which pictures the user sees; this class only blacks out what the masks name, and
 * only on the copy it hands the writer. A bilevel page (one bit per pixel) is cleared bit by bit, so a masked copy of a
 * text document is masked in the format it is written in, not just in the photograph it came from.
 */
class MaskingPageSource(
    private val base: PageSource,
    private val imageOps: ImageOps,
) : PageSource {
    override suspend fun pages(document: Document, spec: ExportSpec, rendered: Boolean): List<ExportPage> {
        val pages = base.pages(document, spec, rendered)
        if (spec.masks.isEmpty()) return pages
        val regionsByPage: Map<Int, List<RedactRegion>> = spec.masks
            .groupBy({ it.pageIndex }, { it.regions })
            .mapValues { (_, lists) -> lists.flatten() }
        return pages.map { page ->
            val regions = regionsByPage[page.index]
            if (regions == null || regions.isEmpty()) page else masked(page, regions)
        }
    }

    /**
     * The export cache key already covers the masks through [ExportSpec.cacheKey], so the wrapped source's own key is
     * what changes with the pages, and nothing else is needed here.
     */
    override suspend fun contentKey(document: Document, spec: ExportSpec): String =
        base.contentKey(document, spec)

    private suspend fun masked(page: ExportPage, regions: List<RedactRegion>): ExportPage {
        val bits = page.bilevel
        if (bits != null) {
            val cleared = BilevelRedaction.clear(bits, page.widthPx, page.heightPx, regions)
            return ExportPage(
                index = page.index,
                load = { ByteArray(0) },
                widthPx = page.widthPx,
                heightPx = page.heightPx,
                recipe = page.recipe,
                bilevel = cleared,
                sheetWidthPx = page.sheetWidthPx,
                sheetHeightPx = page.sheetHeightPx,
            )
        }
        val picture = imageOps.redact(page.jpeg, regions)
        return ExportPage(
            index = page.index,
            load = { picture.jpeg },
            widthPx = picture.widthPx,
            heightPx = picture.heightPx,
            recipe = page.recipe,
            bilevel = null,
            sheetWidthPx = page.sheetWidthPx,
            sheetHeightPx = page.sheetHeightPx,
        )
    }
}

/**
 * Blacks out regions of a bilevel page, where one bit is one pixel and `1` is white (the PDF `DeviceGray` convention
 * [app.openscanner.engine.imaging.BilevelResult] uses). Pure, so it is tested on the JVM.
 */
object BilevelRedaction {
    /**
     * A copy of [bits] with every pixel inside [regions] set to black. The region's edges are rounded outwards, so a
     * pixel that a region touches is covered.
     */
    fun clear(bits: ByteArray, widthPx: Int, heightPx: Int, regions: List<RedactRegion>): ByteArray {
        require(widthPx >= 0 && heightPx >= 0) { "A bilevel page has a size" }
        val stride = (widthPx + 7) / 8
        require(bits.size >= stride * heightPx) { "The bits do not cover the page" }
        require(regions.all { it.isValid }) { "Every region must lie inside the page" }
        val out = bits.copyOf()
        regions.forEach { region ->
            val left = kotlin.math.floor(region.left * widthPx).toInt().coerceIn(0, widthPx)
            val right = kotlin.math.ceil(region.right * widthPx).toInt().coerceIn(0, widthPx)
            val top = kotlin.math.floor(region.top * heightPx).toInt().coerceIn(0, heightPx)
            val bottom = kotlin.math.ceil(region.bottom * heightPx).toInt().coerceIn(0, heightPx)
            for (y in top until bottom) {
                for (x in left until right) {
                    val at = y * stride + (x shr 3)
                    val mask = (0x80 shr (x and 7)).inv()
                    out[at] = (out[at].toInt() and mask).toByte()
                }
            }
        }
        return out
    }
}
