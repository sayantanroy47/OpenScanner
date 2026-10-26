// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import app.openscanner.engine.office.OfficeDocument
import app.openscanner.engine.office.OfficePage
import app.openscanner.engine.office.OfficePicture
import app.openscanner.engine.ocr.layout.BlockKind
import app.openscanner.engine.ocr.layout.HeuristicLayoutEngine
import app.openscanner.engine.ocr.layout.LayoutBox
import app.openscanner.engine.ocr.layout.LayoutPage
import app.openscanner.engine.ocr.layout.PageLayout

/**
 * One page on its way into an office document (M5 5.3): its text as lines in the layout's shape, the size the page is set at in points,
 * and its picture. The picture is read only when a figure on the page has to be cut out of it, so a page of text is never drawn.
 */
class OfficeSourcePage(
    val lines: LayoutPage,
    val widthPt: Float,
    val heightPt: Float,
    val picture: suspend () -> ByteArray?,
)

/** Cuts a figure out of a page picture (M5 5.3). [box] is the figure's place on the page, as page fractions from the top-left corner. */
fun interface FigureCropper {
    fun crop(jpeg: ByteArray, box: LayoutBox): OfficePicture?

    /**
     * The cut of each of [boxes] from [jpeg], in the same order. A page with several figures overrides this to decode the page once,
     * rather than once per figure, which is what a cut of each box alone would cost.
     */
    fun cropAll(jpeg: ByteArray, boxes: List<LayoutBox>): List<OfficePicture?> = boxes.map { crop(jpeg, it) }
}

/**
 * Builds the document the office writers take from pages of text (M5 5.3, FR-CNV-006, 008, 009, 010).
 *
 * Every source goes through the same analyser, so a scanned page and a PDF's own text come out alike: headings, paragraphs, lists,
 * tables and figures in reading order, with the running headers and footers of the document found across all its pages. The layout
 * analyser sees every page at once, because a header is only a header when it repeats.
 */
class OfficeDocumentBuilder(private val cropper: FigureCropper) {
    /** The document of [pages] in order. [pages] must not be empty: a document has at least one page. */
    suspend fun build(
        title: String,
        created: String,
        language: String,
        tags: List<String>,
        pages: List<OfficeSourcePage>,
    ): OfficeDocument {
        val layouts = HeuristicLayoutEngine.analyze(pages.map { it.lines }).pages
        val officePages = pages.mapIndexed { index, source ->
            val layout = layouts[index]
            OfficePage(
                index = index,
                widthPt = source.widthPt,
                heightPt = source.heightPt,
                layout = layout,
                pictures = figurePictures(source, layout),
            )
        }
        return OfficeDocument(
            title = title,
            pages = officePages,
            created = created,
            language = language,
            tags = tags,
        )
    }

    /**
     * The picture of each figure on a page, keyed by the figure's block. The page picture is read once, and only when there is a figure,
     * and it is cut for all its figures in one pass.
     */
    private suspend fun figurePictures(source: OfficeSourcePage, layout: PageLayout): Map<Int, OfficePicture> {
        val figures = layout.blocks.withIndex().mapNotNull { (index, block) ->
            if (block.kind == BlockKind.FIGURE) block.box?.let { index to it } else null
        }
        if (figures.isEmpty()) return emptyMap()
        val jpeg = source.picture() ?: return emptyMap()
        val cuts = cropper.cropAll(jpeg, figures.map { it.second })
        val pictures = HashMap<Int, OfficePicture>()
        figures.forEachIndexed { position, (index, _) ->
            cuts.getOrNull(position)?.let { pictures[index] = it }
        }
        return pictures
    }
}
