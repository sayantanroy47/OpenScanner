// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.domain.imaging.PageRenderer
import app.openscanner.core.domain.imaging.RenderedPage
import app.openscanner.core.model.Document
import app.openscanner.core.model.Page
import app.openscanner.engine.imaging.ImageOps
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * The pages an export needs, **as the user sees them** (FR-EDT-007, M1 1.6-13).
 *
 * An export of the originals is an export of the photographs: uncropped, unstraightened, unfiltered, however much the
 * user did in the review screen. This reads each page through the renderer instead, which produces (or finds, when the
 * recipe has not changed) the same render the screen showed, so what is shared is what was approved.
 *
 * It also answers the question the export cache needs answered: [contentKey] names exactly what a page is *right now*
 * (its recipe and the engines that would render it), so an edit changes the key and a stale export is never served.
 */
class RenderedPageSource(
    private val renderer: PageRenderer,
    private val pagesOf: suspend (Document) -> List<Page>,
    private val dispatchers: AppDispatchers,
    /** Re-encodes and thresholds a render to the size the export asked for (M1 1.11-06); null leaves renders alone. */
    private val imageOps: ImageOps? = null,
    /**
     * What a page's recognised text is, as a string that changes when the text does (the engine, its version and the words).
     * The export cache is keyed on it, so a text layer read after an export is in the next one. Empty when there is no text.
     */
    private val textStateOf: suspend (Page) -> String = { "" },
) : PageSource {
    override suspend fun pages(document: Document, spec: ExportSpec, rendered: Boolean): List<ExportPage> =
        withContext(dispatchers.io) {
            val notDrawn = ArrayList<Int>()
            val pages = selected(document, spec).mapNotNull { page ->
                // A caller that needs no picture (a text export) gets the original's descriptor, read only if it is asked for.
                if (!rendered) {
                    val original = { File(page.originalPath).readBytes() }
                    return@mapNotNull ExportPage(page.index, original, page.width, page.height, page.recipe)
                }
                val chosen = drawn(page, spec)
                val file = chosen?.let { File(it.render.path) }
                if (chosen == null || file == null || !file.isFile || file.length() == 0L) {
                    notDrawn += page.index + 1
                    return@mapNotNull null
                }
                val render = chosen.render
                val widthPx = if (render.widthPx > 0) render.widthPx else page.width
                val heightPx = if (render.heightPx > 0) render.heightPx else page.height
                fitted(page, file, widthPx, heightPx, spec, atSpecQuality = chosen.atSpecQuality)
            }
            // A page that could not be drawn is never left out in silence (A4c-010): the export fails and names it, and the person
            // retries or chooses to export without it (ExportSpec.skipPages).
            if (notDrawn.isNotEmpty()) {
                throw ExportException(ExportException.REASON_PAGES_NOT_DRAWN, pageNumbers = notDrawn)
            }
            pages
        }

    /** A page's render for an export, and whether it was drawn at the quality the spec asked for. */
    private class Drawn(val render: RenderedPage, val atSpecQuality: Boolean)

    /**
     * The render an export of [page] is made from (A4c-012).
     *
     * The page's own render is the one the review screen shows, at [ImageOps.RENDER_QUALITY]. When the spec asks for a smaller JPEG
     * than that, and the render is not too big for the spec's long edge, the page is drawn once more at the spec's quality and that
     * picture goes out as it is: encoding the shipped render a second time would cost quality for nothing. A render too big for the
     * spec is scaled down from the shipped render, as it always was, so the re-encode is only ever for a size.
     *
     * The comparison is with the render's quality, not the spec default: a default of 85 under a render of 92 must still be drawn
     * at 85, or the default export would keep the 92 bytes it was meant to drop (A4a-012).
     */
    private suspend fun drawn(page: Page, spec: ExportSpec): Drawn? {
        val shipped = renderer.render(page).getOrNull() ?: return null
        val wantsLower = imageOps != null && !bilevelFor(spec) && spec.quality < ImageOps.RENDER_QUALITY
        if (!wantsLower || maxOf(shipped.widthPx, shipped.heightPx) > spec.maxLongEdgePx) {
            return Drawn(shipped, atSpecQuality = false)
        }
        // A failed variant draw falls back to the shipped render, which the encode below still makes the spec's quality.
        val atQuality = renderer.render(page, quality = spec.quality).getOrNull()
            ?: return Drawn(shipped, atSpecQuality = false)
        return Drawn(atQuality, atSpecQuality = true)
    }

    /** True when the spec is a one-bit PDF, whose page is a bilevel bitmap rather than a JPEG. */
    private fun bilevelFor(spec: ExportSpec): Boolean = spec.oneBit && spec.format == ExportFormat.PDF

    /**
     * One render, made to the spec (M1 1.11-06).
     *
     * A render goes through untouched when it is already as small as the spec allows - not longer than
     * [ExportSpec.maxLongEdgePx] and at the spec's quality or the render's own quality or above - because encoding a JPEG a second time
     * costs quality for nothing. Otherwise it is scaled and re-encoded once, which is what "Fit under 1 MB" asks of it. With
     * [ExportSpec.oneBit] a PDF page becomes a bilevel bitmap instead.
     */
    private suspend fun fitted(
        page: Page,
        file: File,
        widthPx: Int,
        heightPx: Int,
        spec: ExportSpec,
        atSpecQuality: Boolean,
    ): ExportPage {
        val ops = imageOps
        // The render stays on disk until the writer asks for it: a page left as it is costs no memory while it waits.
        val plain = ExportPage(page.index, { file.readBytes() }, widthPx, heightPx, page.recipe)
        if (ops == null) return plain
        if (bilevelFor(spec)) {
            val bilevel = ops.bilevel(file.readBytes(), spec.maxLongEdgePx)
            if (bilevel.widthPx <= 0 || bilevel.heightPx <= 0) return plain
            return ExportPage(
                index = page.index,
                jpeg = ByteArray(0),
                widthPx = bilevel.widthPx,
                heightPx = bilevel.heightPx,
                recipe = page.recipe,
                bilevel = bilevel.bits,
                sheetWidthPx = widthPx,
                sheetHeightPx = heightPx,
            )
        }
        val tooBig = maxOf(widthPx, heightPx) > spec.maxLongEdgePx
        // A render already drawn at the spec's quality is not encoded again; one at the shipped quality is, to that quality.
        val tooGood = !atSpecQuality && spec.quality < ImageOps.RENDER_QUALITY
        if (!tooBig && !tooGood) return plain
        val bytes = file.readBytes()
        val encoded = ops.reencode(bytes, spec.maxLongEdgePx, spec.quality)
        // An encoder that could not do better hands the picture back; a larger file than the render is never the answer.
        if (encoded.jpeg.size >= bytes.size && !tooBig) return plain
        return ExportPage(
            page.index, encoded.jpeg, encoded.widthPx, encoded.heightPx, page.recipe, null, widthPx, heightPx,
        )
    }

    override suspend fun contentKey(document: Document, spec: ExportSpec): String = withContext(dispatchers.io) {
        val parts = selected(document, spec).map { page ->
            "${page.id.value}:${page.originalHash()}:${renderer.renderKey(page, page.recipe)}:${textStateOf(page)}"
        }.joinToString("|")
        MessageDigest.getInstance("SHA-256").digest(parts.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private suspend fun selected(document: Document, spec: ExportSpec): List<Page> {
        val all = pagesOf(document)
        return spec.pageIndices(all.size).mapNotNull { index -> all.getOrNull(index) }
    }

    /** The original's size and modification time: cheap, and changes whenever the file does. */
    private fun Page.originalHash(): String = File(originalPath).let { "${it.length()}-${it.lastModified()}" }
}
