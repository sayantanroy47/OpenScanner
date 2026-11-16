// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import app.openscanner.engine.ocr.layout.BlockKind
import app.openscanner.engine.ocr.layout.HeuristicLayoutEngine
import app.openscanner.engine.ocr.layout.LayoutBox
import app.openscanner.engine.ocr.layout.LayoutLine
import app.openscanner.engine.ocr.layout.LayoutPage
import app.openscanner.engine.ocr.layout.PageLayout
import app.openscanner.engine.office.OfficeDocument
import app.openscanner.engine.office.OfficePage
import app.openscanner.engine.office.OfficePicture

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
        // A scanned page whose text layer was added by recognition is one picture under all its words: that picture is the page itself,
        // not a figure, so it is left out and the words are written as text rather than lost under a picture of the page.
        val layouts = HeuristicLayoutEngine.analyze(pages.map { withoutPageBackground(it.lines) }).pages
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

/**
 * [page] without the pictures that are the page's own background: a picture that covers at least [BACKGROUND_AREA] of the page and
 * carries at least half of the page's lines (and [BACKGROUND_MIN_LINES] or more). That is a scan with a recognised text layer over it,
 * as every searchable scan is made. Kept as a figure, every word of the page became the figure's caption and a Word or PowerPoint file
 * held only a picture of the page. A real figure (a chart, a photo with a caption) covers part of the page or holds few of its lines,
 * and stays.
 */
internal fun withoutPageBackground(page: LayoutPage): LayoutPage {
    if (page.figures.isEmpty() || page.lines.size < BACKGROUND_MIN_LINES) return page
    val kept = page.figures.filterNot { isPageBackground(it, page.lines) }
    return if (kept.size == page.figures.size) page else page.copy(figures = kept)
}

private fun isPageBackground(box: LayoutBox, lines: List<LayoutLine>): Boolean {
    val width = box.right.coerceIn(0f, 1f) - box.left.coerceIn(0f, 1f)
    val height = box.bottom.coerceIn(0f, 1f) - box.top.coerceIn(0f, 1f)
    if (width <= 0f || height <= 0f || width * height < BACKGROUND_AREA) return false
    val on = lines.count { line ->
        val x = (line.left + line.right) / 2f
        val y = (line.top + line.bottom) / 2f
        x >= box.left && x <= box.right && y >= box.top && y <= box.bottom
    }
    return on >= BACKGROUND_MIN_LINES && on * 2 >= lines.size
}

/** The share of the page a picture covers, from which it can be the page's background (a scan) rather than a figure on it. */
private const val BACKGROUND_AREA = 0.5f

/** The lines a background picture must carry: a photo with a two-line caption is a figure, a page of text is not. */
private const val BACKGROUND_MIN_LINES = 3
