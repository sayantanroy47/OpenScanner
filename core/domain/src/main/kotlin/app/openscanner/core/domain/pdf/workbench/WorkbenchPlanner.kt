// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf.workbench

import app.openscanner.core.domain.pdf.BookmarkRemap
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.BLANK_PAGE_HEIGHT_PT
import app.openscanner.engine.pdf.BLANK_PAGE_INDEX
import app.openscanner.engine.pdf.BLANK_PAGE_WIDTH_PT
import app.openscanner.engine.pdf.ComposedPage
import app.openscanner.engine.pdf.PdfBookmark
import app.openscanner.engine.pdf.PdfCompositionSource
import app.openscanner.engine.pdf.PdfCropRegion
import app.openscanner.engine.pdf.PdfInfo
import app.openscanner.engine.pdf.PdfPageInfo
import app.openscanner.engine.pdf.PdfPiece
import app.openscanner.engine.pdf.PdfPlacement
import app.openscanner.engine.pdf.PdfSource
import app.openscanner.engine.pdf.PdfSourcePage

/** A library PDF a job reads: its document, its file, the password it needs and what inspection found in it. */
class WorkbenchSource(
    val documentId: DocumentId,
    val path: String,
    val password: String?,
    val info: PdfInfo,
)

/**
 * One page of a job's output, in its place in the output's order.
 *
 * [documentId] names the source and [pageIndex] the page in it; a null [documentId] is a blank page. [rotation] is the rotation the page
 * shows, in quarter turns, or null for the rotation the source shows. [part] keeps only one part of the page (a half or a grid cell), as
 * a split does, and is null for the whole page.
 */
data class WorkbenchPage(
    val documentId: DocumentId?,
    val pageIndex: Int = 0,
    val rotation: Int? = null,
    val part: PageCell? = null,
)

/** How the output's pages are arranged: one per page, several per sheet, or folded into a booklet. */
sealed interface WorkbenchLayout {
    /** One output page for each page of the job (FR-PDF-009). */
    data object Pages : WorkbenchLayout

    /** [columns] by [rows] pages on each sheet, the sheet being the size of the first page (FR-PDF-015). */
    data class NUp(val columns: Int, val rows: Int, val marginPt: Float = 24f, val gutterPt: Float = 12f) : WorkbenchLayout {
        init {
            require(columns in 1..Imposition.MAX_GRID && rows in 1..Imposition.MAX_GRID) {
                "an N-up sheet is 1 to ${Imposition.MAX_GRID} pages each way"
            }
            require(marginPt >= 0f && gutterPt >= 0f) { "margins and gutters are not negative" }
        }
    }

    /** Pages on the two faces of folded sheets, in signature order (FR-PDF-015). The pages of a sheet are side by side. */
    data class Booklet(val pagesPerSignature: Int? = null) : WorkbenchLayout {
        init {
            // A signature is whole folded sheets: a multiple of four, at least four. Refusing it here keeps a bad form from
            // reaching Imposition, which would throw on the write.
            val valid = pagesPerSignature == null ||
                (pagesPerSignature >= Imposition.MIN_SIGNATURE && pagesPerSignature % Imposition.SHEET_PAGES == 0)
            require(valid) { "a signature is a multiple of four pages, at least four" }
        }
    }
}

/** A page of another source laid over (or under) each output page of a [WorkbenchLayout.Pages] job (FR-PDF-015: letterhead). */
data class OverlaySpec(
    val documentId: DocumentId,
    val pageIndex: Int,
    val underneath: Boolean,
    val fit: FitMode = FitMode.FIT,
)

/** A line of stamp text: a template with tokens (see [StampTokens]), the corner or edge it sits at, its size and its margin. */
data class StampLine(
    val template: String,
    val anchor: StampAnchor,
    val fontSize: Float = 9f,
    val marginPt: Float = 36f,
    val font: StampFont = StampFont.HELVETICA,
)

/**
 * A margin around every output page (FR-PDF-015: crop). Each non-blank page keeps what is left inside these insets, measured in the
 * page as it shows, so the same margins crop a portrait scan and a landscape one alike. An inset that leaves no area is refused.
 */
data class CropInsets(val leftPt: Float, val bottomPt: Float, val rightPt: Float, val topPt: Float) {
    init {
        require(leftPt >= 0f && bottomPt >= 0f && rightPt >= 0f && topPt >= 0f) { "a crop margin is not negative" }
    }

    /** [page] with the margins taken off, or null when nothing is left. */
    fun apply(page: Box): Box? {
        val inset = Box(page.x0 + leftPt, page.y0 + bottomPt, page.x1 - rightPt, page.y1 - topPt)
        return if (inset.isUsable) inset else null
    }
}

/** An image watermark: a JPEG drawn [widthPt] wide, which keeps its aspect ratio. */
class ImageMark(val jpeg: PdfPiece.Jpeg, val widthPt: Float) {
    init {
        require(widthPt > 0f) { "a watermark image has a width" }
    }
}

/**
 * A watermark (FR-PDF-013): either text or an image, drawn [rotationDegrees] counter-clockwise at [opacity], either one mark in the
 * middle of the page or tiled across it. It sits over the page's content unless [overContent] is cleared: behind a scan's opaque picture
 * a mark would not show at all, so over is the default.
 */
data class WatermarkMark(
    val text: String?,
    val image: ImageMark?,
    val fontSize: Float = 48f,
    val rotationDegrees: Float = 45f,
    val opacity: Float = 0.25f,
    val overContent: Boolean = true,
    val tiled: Boolean = false,
    val font: StampFont = StampFont.HELVETICA,
) {
    init {
        require((text == null) != (image == null)) { "a watermark is text or an image" }
        require(opacity in 0f..1f) { "a watermark's opacity is between 0 and 1" }
        require(fontSize > 0f) { "a watermark's text has a size" }
    }
}

/** The stamps on each output page: lines of text, the numbering they can use, and a watermark. */
data class StampPlan(
    val lines: List<StampLine> = emptyList(),
    val bates: BatesNumbering? = null,
    val exhibit: ExhibitStamp? = null,
    val watermark: WatermarkMark? = null,
) {
    val isEmpty: Boolean get() = lines.isEmpty() && watermark == null
}

/** Everything one run of the workbench writes: its title, the date its `{date}` token shows, its pages and what is drawn on them. */
data class WorkbenchJob(
    val title: String,
    val date: String,
    val sources: List<WorkbenchSource>,
    val pages: List<WorkbenchPage>,
    val layout: WorkbenchLayout = WorkbenchLayout.Pages,
    val stamps: StampPlan = StampPlan(),
    val overlay: OverlaySpec? = null,
    /** Margins taken off every non-blank page (FR-PDF-015), or null to keep each page whole. */
    val cropInsets: CropInsets? = null,
)

/** What a job becomes: an assembly that copies pages (kept annotations and bookmarks), or a composition that draws them. */
sealed interface WorkbenchPlan {
    /** The job cannot be written; [reasonKey] names why, for the screen to explain. */
    data class Failed(val reasonKey: String) : WorkbenchPlan

    /**
     * Pages copied in order from [sources]: a page with a [PdfSourcePage.crop] is cropped, nothing is drawn. [bookmarks] are the outline of
     * the one document the pages come from, moved to their new places; a job that draws on several documents keeps no outline.
     */
    data class Assembly(
        val sources: List<PdfSource>,
        val pageCount: Int,
        val bookmarks: List<PdfBookmark> = emptyList(),
    ) : WorkbenchPlan

    /**
     * Pages drawn by a composer: [sources] are the files, [pieces] the shared pages and images, and [pages] the output in order.
     * [bookmarks] are the outline moved to the output's pages, for a job that keeps one output page per page in order (stamps, Bates
     * numbers, a watermark, an overlay); an N-up or booklet sheet holds several pages out of order, so those keep none (R06a-010).
     */
    data class Composition(
        val sources: List<PdfCompositionSource>,
        val pieces: List<PdfPiece>,
        val pages: List<ComposedPage>,
        val bookmarks: List<PdfBookmark> = emptyList(),
    ) : WorkbenchPlan
}

/**
 * Turns a job into what the writer needs (phase 5.1). Pure: the files are not read here, so every rule is tested on the page sizes and
 * rotations of [PdfInfo] alone.
 *
 * A job with no layout, stamps or overlay is an assembly, which the writer makes with its annotations and bookmarks. Any other job is a
 * composition: each output page is a new page whose content this planner writes, drawing the source pages as they are displayed.
 */
object WorkbenchPlanner {
    fun plan(job: WorkbenchJob): WorkbenchPlan {
        if (job.pages.isEmpty()) return WorkbenchPlan.Failed(REASON_NO_PAGES)
        val byId = LinkedHashMap<DocumentId, WorkbenchSource>()
        for (source in job.sources) byId.putIfAbsent(source.documentId, source)
        for (page in job.pages) {
            val id = page.documentId ?: continue
            val source = byId[id] ?: return WorkbenchPlan.Failed(REASON_MISSING)
            if (page.pageIndex !in 0 until source.info.pageCount) return WorkbenchPlan.Failed(REASON_OUTSIDE)
        }
        if (job.pages.all { it.documentId == null }) return WorkbenchPlan.Failed(REASON_NO_SOURCE)
        // A margin that leaves a page with no area is refused for the whole job, before anything is drawn.
        for (page in job.pages) {
            val source = page.documentId?.let { byId.getValue(it) } ?: continue
            val shown = page.rotation ?: source.info.pages[page.pageIndex].rotation
            val frame = frameOf(source.info.pages[page.pageIndex], shown)
            if (regionOf(page, frame, job.cropInsets) == null) return WorkbenchPlan.Failed(REASON_CROP)
        }
        val overlay = job.overlay
        if (overlay != null) {
            if (job.layout != WorkbenchLayout.Pages) return WorkbenchPlan.Failed(REASON_OVERLAY_LAYOUT)
            val source = byId[overlay.documentId] ?: return WorkbenchPlan.Failed(REASON_MISSING)
            if (overlay.pageIndex !in 0 until source.info.pageCount) return WorkbenchPlan.Failed(REASON_OUTSIDE)
        }
        val needsComposition = job.layout != WorkbenchLayout.Pages || !job.stamps.isEmpty || overlay != null
        return if (needsComposition) compose(job, byId) else assemble(job, byId)
    }

    // ---------------------------------------------------------------- assembly

    private fun assemble(job: WorkbenchJob, byId: Map<DocumentId, WorkbenchSource>): WorkbenchPlan {
        val firstSource = byId.values.first()
        val runs = ArrayList<PdfSource>()
        var currentKey: Any? = null
        var currentPath = firstSource.path
        var currentPassword = firstSource.password
        var current = ArrayList<PdfSourcePage>()
        fun flush() {
            if (current.isNotEmpty()) runs += PdfSource(currentPath, currentPassword, current)
            current = ArrayList()
        }
        for (page in job.pages) {
            val key: Any = page.documentId ?: BLANK_KEY
            if (key != currentKey) {
                flush()
                currentKey = key
                val source = page.documentId?.let { byId.getValue(it) }
                currentPath = source?.path ?: firstSource.path
                currentPassword = source?.password
            }
            val source = page.documentId?.let { byId.getValue(it) }
            if (source == null) {
                current += PdfSourcePage(index = BLANK_PAGE_INDEX, rotation = 0)
                continue
            }
            val shown = page.rotation ?: source.info.pages[page.pageIndex].rotation
            val frame = frameOf(source.info.pages[page.pageIndex], shown)
            val region = regionOf(page, frame, job.cropInsets) ?: return WorkbenchPlan.Failed(REASON_CROP)
            val crop = if (region == frame) null else region.toCropRegion()
            current += PdfSourcePage(index = page.pageIndex, rotation = shown, crop = crop)
        }
        flush()
        val count = job.pages.size
        return WorkbenchPlan.Assembly(runs, count, outlineOf(job, byId))
    }

    /**
     * The outline of the one document the pages come from, moved to the places its pages now hold. A page that appears twice keeps the
     * place of its first copy. A job that draws on several documents has no one outline to keep, so it keeps none, as a merge would need
     * each file's bookmarks shifted to its place.
     */
    private fun outlineOf(job: WorkbenchJob, byId: Map<DocumentId, WorkbenchSource>): List<PdfBookmark> {
        val ids = job.pages.mapNotNull { it.documentId }.distinct()
        if (ids.size != 1) return emptyList()
        val newIndexOf = HashMap<Int, Int>()
        job.pages.forEachIndexed { place, page -> if (page.documentId != null) newIndexOf.putIfAbsent(page.pageIndex, place) }
        return BookmarkRemap.remap(byId.getValue(ids.single()).info.bookmarks, newIndexOf)
    }

    // ---------------------------------------------------------------- composition

    /** One output page as the planner lays it out: its size, the pieces it draws, and the content it draws them with. */
    private class Sheet(val width: Float, val height: Float, val draws: List<Draw>)

    /** A source page placed on a sheet: the piece, and where it goes. */
    private class Draw(val piece: Int, val matrix: Affine)

    private fun compose(job: WorkbenchJob, byId: Map<DocumentId, WorkbenchSource>): WorkbenchPlan {
        val compositionSources = ArrayList<PdfCompositionSource>()
        val sourceIndex = HashMap<DocumentId, Int>()
        fun indexOf(source: WorkbenchSource): Int = sourceIndex.getOrPut(source.documentId) {
            compositionSources += PdfCompositionSource(source.path, source.password)
            compositionSources.lastIndex
        }
        val pieces = ArrayList<PdfPiece>()
        val pieceOf = HashMap<Pair<Int, Int>, Int>()
        fun pieceOfPage(source: WorkbenchSource, pageIndex: Int): Int {
            val key = Pair(indexOf(source), pageIndex)
            return pieceOf.getOrPut(key) {
                pieces += PdfPiece.SourcePage(source = key.first, page = pageIndex)
                pieces.lastIndex
            }
        }

        val watermarkPiece = job.stamps.watermark?.image?.let { mark ->
            pieces += mark.jpeg
            pieces.lastIndex
        }
        val overlayPiece = job.overlay?.let { overlay ->
            pieceOfPage(byId.getValue(overlay.documentId), overlay.pageIndex)
        }

        val sheets: List<Sheet> = when (val layout = job.layout) {
            WorkbenchLayout.Pages -> job.pages.map { page -> pagesSheet(job, page, byId, ::pieceOfPage, overlayPiece) }
            is WorkbenchLayout.NUp -> nUpSheets(job, layout, byId, ::pieceOfPage)
            is WorkbenchLayout.Booklet -> bookletSheets(job, layout, byId, ::pieceOfPage)
        }

        if (sheets.isEmpty()) return WorkbenchPlan.Failed(REASON_NO_PAGES)
        val total = sheets.size
        val watermark = job.stamps.watermark
        // Every stamp is drawn in Helvetica, so the text each one comes to must be encodable before anything is written.
        if (job.stamps.lines.any { line -> !ContentStream.isEncodable(StampTokens.expand(line.template, tokenValues(job, 0, total))) }) {
            return WorkbenchPlan.Failed(REASON_TEXT)
        }
        if (watermark?.text != null && !ContentStream.isEncodable(watermark.text)) return WorkbenchPlan.Failed(REASON_TEXT)

        val composed = ArrayList<ComposedPage>(total)
        for ((index, sheet) in sheets.withIndex()) {
            val content = ContentStream()
            val used = LinkedHashSet<Int>()
            if (watermark != null && !watermark.overContent) drawWatermark(content, used, watermark, sheet, watermarkPiece)
            for (draw in sheet.draws) {
                content.place(ContentStream.xobject(draw.piece), draw.matrix)
                used += draw.piece
            }
            if (watermark != null && watermark.overContent) drawWatermark(content, used, watermark, sheet, watermarkPiece)
            drawLines(content, job, sheet, index, total)
            composed += ComposedPage(
                widthPt = sheet.width,
                heightPt = sheet.height,
                content = content.toBytes(),
                pieces = used.toList(),
                // The watermark draws at opacity index 0, so the page names that one opacity when it has a watermark.
                alphas = listOfNotNull(watermark?.opacity),
                // Every source page placed on the sheet, with the matrix it is placed by, so its annotations follow it (FR-PDF-015).
                placements = sheet.draws.filter { isSourcePage(pieces[it.piece]) }.map { draw ->
                    PdfPlacement(draw.piece, draw.matrix.a, draw.matrix.b, draw.matrix.c, draw.matrix.d, draw.matrix.e, draw.matrix.f)
                },
            )
        }
        // A Pages layout writes one sheet per job page in the job's order, so the outline moves exactly as an assembly moves it.
        val bookmarks = if (job.layout == WorkbenchLayout.Pages) outlineOf(job, byId) else emptyList()
        return WorkbenchPlan.Composition(compositionSources, pieces, composed, bookmarks)
    }

    /** One output page of a [WorkbenchLayout.Pages] job: the page as it displays, its part, and the overlay if any. */
    private fun pagesSheet(
        job: WorkbenchJob,
        page: WorkbenchPage,
        byId: Map<DocumentId, WorkbenchSource>,
        pieceOf: (WorkbenchSource, Int) -> Int,
        overlayPiece: Int?,
    ): Sheet {
        val source = page.documentId?.let { byId.getValue(it) }
            ?: return Sheet(BLANK_PAGE_WIDTH_PT, BLANK_PAGE_HEIGHT_PT, emptyList())
        val shown = page.rotation ?: source.info.pages[page.pageIndex].rotation
        val frame = frameOf(source.info.pages[page.pageIndex], shown)
        val region = regionOf(page, frame, job.cropInsets) ?: frame
        val turned = turnOf(source.info.pages[page.pageIndex], shown)
        val base = Draw(pieceOf(source, page.pageIndex), turned.then(Affine.translate(-region.x0, -region.y0)))
        val width = region.width
        val height = region.height
        val overlay = job.overlay
        val over: Draw? = if (overlay != null && overlayPiece != null) {
            val overlaySource = byId.getValue(overlay.documentId)
            val overlayFrame = frameOf(overlaySource.info.pages[overlay.pageIndex], overlaySource.info.pages[overlay.pageIndex].rotation)
            Draw(overlayPiece, PageGeometry.fit(overlayFrame, Box(0f, 0f, width, height), overlay.fit))
        } else {
            null
        }
        val draws = if (over != null && overlay!!.underneath) listOf(over, base) else listOfNotNull(base, over)
        return Sheet(width, height, draws)
    }

    /** The sheets of an N-up layout: the sheet is the size of the first page, each cell takes one page fitted into it. */
    private fun nUpSheets(
        job: WorkbenchJob,
        layout: WorkbenchLayout.NUp,
        byId: Map<DocumentId, WorkbenchSource>,
        pieceOf: (WorkbenchSource, Int) -> Int,
    ): List<Sheet> {
        val first = job.pages.firstNotNullOfOrNull { page -> page.documentId?.let { id -> Pair(byId.getValue(id), page) } }
        val sheetW =
            first?.let { (source, page) ->
                frameOf(
                    source.info.pages[page.pageIndex],
                    page.rotation ?: source.info.pages[page.pageIndex].rotation,
                ).width
            }
                ?: BLANK_PAGE_WIDTH_PT
        val sheetH =
            first?.let { (source, page) ->
                frameOf(
                    source.info.pages[page.pageIndex],
                    page.rotation ?: source.info.pages[page.pageIndex].rotation,
                ).height
            }
                ?: BLANK_PAGE_HEIGHT_PT
        val cellW = (sheetW - 2 * layout.marginPt - (layout.columns - 1) * layout.gutterPt) / layout.columns
        val cellH = (sheetH - 2 * layout.marginPt - (layout.rows - 1) * layout.gutterPt) / layout.rows
        return Imposition.nUp(job.pages.size, layout.columns, layout.rows).map { places ->
            val draws = ArrayList<Draw>()
            for ((place, pageIndex) in places.withIndex()) {
                if (pageIndex == null) continue
                val page = job.pages[pageIndex]
                val source = page.documentId?.let { byId.getValue(it) } ?: continue
                val column = place % layout.columns
                val row = place / layout.columns
                val left = layout.marginPt + column * (cellW + layout.gutterPt)
                val top = sheetH - layout.marginPt - row * (cellH + layout.gutterPt)
                val cell = Box(left, top - cellH, left + cellW, top)
                draws += placed(source, page, pieceOf(source, page.pageIndex), cell, job.cropInsets)
            }
            Sheet(sheetW, sheetH, draws)
        }
    }

    /** The two faces of each booklet sheet: a face is two page-sized halves side by side, and each half takes one page. */
    private fun bookletSheets(
        job: WorkbenchJob,
        layout: WorkbenchLayout.Booklet,
        byId: Map<DocumentId, WorkbenchSource>,
        pieceOf: (WorkbenchSource, Int) -> Int,
    ): List<Sheet> {
        val first = job.pages.firstNotNullOfOrNull { page -> page.documentId?.let { id -> Pair(byId.getValue(id), page) } }
        val pageW =
            first?.let { (source, page) ->
                frameOf(
                    source.info.pages[page.pageIndex],
                    page.rotation ?: source.info.pages[page.pageIndex].rotation,
                ).width
            }
                ?: BLANK_PAGE_WIDTH_PT
        val pageH =
            first?.let { (source, page) ->
                frameOf(
                    source.info.pages[page.pageIndex],
                    page.rotation ?: source.info.pages[page.pageIndex].rotation,
                ).height
            }
                ?: BLANK_PAGE_HEIGHT_PT
        val faceW = 2 * pageW
        val leftHalf = Box(0f, 0f, pageW, pageH)
        val rightHalf = Box(pageW, 0f, faceW, pageH)

        fun face(side: Imposition.BookletSide): Sheet {
            val draws = ArrayList<Draw>()
            for ((index, half) in listOf(side.left to leftHalf, side.right to rightHalf)) {
                if (index == null) continue
                val page = job.pages[index]
                val source = page.documentId?.let { byId.getValue(it) } ?: continue
                draws += placed(source, page, pieceOf(source, page.pageIndex), half, job.cropInsets)
            }
            return Sheet(faceW, pageH, draws)
        }

        return Imposition.booklet(job.pages.size, layout.pagesPerSignature).flatMap { sheet ->
            listOf(face(sheet.front), face(sheet.back))
        }
    }

    /** A page drawn into [cell], turned as it shows and fitted into the cell. */
    private fun placed(source: WorkbenchSource, page: WorkbenchPage, piece: Int, cell: Box, insets: CropInsets?): Draw {
        val info = source.info.pages[page.pageIndex]
        val shown = page.rotation ?: info.rotation
        val frame = frameOf(info, shown)
        val region = regionOf(page, frame, insets) ?: frame
        return Draw(piece, turnOf(info, shown).then(PageGeometry.fit(region, cell, FitMode.FIT)))
    }

    private fun drawWatermark(content: ContentStream, used: MutableSet<Int>, mark: WatermarkMark, sheet: Sheet, imagePiece: Int?) {
        val centres = if (mark.tiled) {
            val (markW, markH) = markSize(mark)
            WatermarkLayout.tiles(sheet.width, sheet.height, markW, markH, gap = markH)
        } else {
            listOf(WatermarkLayout.centre(sheet.width, sheet.height))
        }
        val text = mark.text
        if (text != null) {
            for ((cx, cy) in centres) {
                content.text(
                    text,
                    mark.fontSize,
                    WatermarkLayout.about(cx, cy, mark.rotationDegrees, TextMetrics.width(text, mark.fontSize, mark.font), mark.fontSize),
                    alpha = 0,
                    font = mark.font,
                )
            }
        } else if (imagePiece != null && mark.image != null) {
            val (w, h) = markSize(mark)
            for ((cx, cy) in centres) {
                content.place(
                    ContentStream.xobject(imagePiece),
                    Affine.scale(w, h).then(WatermarkLayout.about(cx, cy, mark.rotationDegrees, w, h)),
                    alpha = 0,
                )
            }
            used += imagePiece
        }
    }

    /** The width and height of a watermark mark, in points. */
    private fun markSize(mark: WatermarkMark): Pair<Float, Float> {
        val text = mark.text
        if (text != null) return Pair(TextMetrics.width(text, mark.fontSize, mark.font), mark.fontSize)
        val image = mark.image ?: error("a watermark is text or an image")
        val (wPx, hPx) = Pair(image.jpeg.widthPx.toFloat(), image.jpeg.heightPx.toFloat())
        return Pair(image.widthPt, image.widthPt * hPx / wPx)
    }

    /** The values of the stamp tokens on output page [index] (zero-based) of [total]. */
    private fun tokenValues(job: WorkbenchJob, index: Int, total: Int): Map<String, String> = buildMap {
        put("page", (index + 1).toString())
        put("pages", total.toString())
        put("date", job.date)
        put("title", job.title)
        job.stamps.bates?.let { put("bates", it.format(index)) }
        job.stamps.exhibit?.let { put("exhibit", it.format(index)) }
    }

    private fun drawLines(content: ContentStream, job: WorkbenchJob, sheet: Sheet, index: Int, total: Int) {
        val values = tokenValues(job, index, total)
        for (line in job.stamps.lines) {
            val text = StampTokens.expand(line.template, values)
            if (text.isEmpty()) continue
            val width = TextMetrics.width(text, line.fontSize, line.font)
            val (x, y) = StampLayout.origin(line.anchor, sheet.width, sheet.height, line.marginPt, width, line.fontSize)
            content.text(text, line.fontSize, Affine.translate(x, y), font = line.font)
        }
    }

    /**
     * The displayed frame of [page] when it shows [rotation]. [PdfPageInfo] is the page as its source shows it, with its own /Rotate and
     * /UserUnit already applied (the native reader reports the crop box as the viewer shows it), so the frame is its size, with the sides
     * swapped for a quarter turn from the rotation it already shows.
     */
    private fun frameOf(page: PdfPageInfo, rotation: Int): Box {
        val turned = PageGeometry.normalise(rotation - page.rotation).let { it == 90 || it == 270 }
        return if (turned) Box(0f, 0f, page.heightPt, page.widthPt) else Box(0f, 0f, page.widthPt, page.heightPt)
    }

    /** The transform from the source's displayed frame to the frame it shows at [rotation]. */
    private fun turnOf(page: PdfPageInfo, rotation: Int): Affine {
        val turn = PageGeometry.normalise(rotation - page.rotation)
        return PageGeometry.displayTransform(Box(0f, 0f, page.widthPt, page.heightPt), turn)
    }

    private fun Box.toCropRegion(): PdfCropRegion = PdfCropRegion(x0, y0, x1, y1)

    private fun isSourcePage(piece: PdfPiece): Boolean = piece is PdfPiece.SourcePage

    /**
     * The part of a page an output keeps: its part (a half or a cell), or the whole displayed frame, then the job's margins taken off.
     * Null when the margins leave nothing.
     */
    fun regionOf(page: WorkbenchPage, frame: Box, insets: CropInsets?): Box? {
        val part = page.part?.boxIn(frame) ?: frame
        return if (insets == null) part else insets.apply(part)
    }

    /** The run key of a blank page, which no document id can equal, so consecutive blank pages form one run. */
    private val BLANK_KEY = Any()

    const val REASON_NO_PAGES = "pdf_no_pages"
    const val REASON_MISSING = "pdf_missing"
    const val REASON_OUTSIDE = "pdf_edit_invalid"
    const val REASON_NO_SOURCE = "pdf_no_source"
    const val REASON_OVERLAY_LAYOUT = "pdf_overlay_pages_only"
    const val REASON_TEXT = "pdf_stamp_text_unsupported"
    const val REASON_CROP = "pdf_crop_invalid"
}
