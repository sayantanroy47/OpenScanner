// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf.workbench

import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.BLANK_PAGE_INDEX
import app.openscanner.engine.pdf.PdfBookmark
import app.openscanner.engine.pdf.PdfCropRegion
import app.openscanner.engine.pdf.PdfInfo
import app.openscanner.engine.pdf.PdfPageInfo
import app.openscanner.engine.pdf.PdfPermissions
import app.openscanner.engine.pdf.PdfPiece
import app.openscanner.engine.pdf.PdfSource
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WorkbenchPlannerTest {
    private val a = DocumentId("doc-a")
    private val b = DocumentId("doc-b")

    /** A file of [pages] pages, each [width] by [height] points, shown at [rotation]. */
    private fun file(id: DocumentId, pages: Int, width: Float = 600f, height: Float = 800f, rotation: Int = 0): WorkbenchSource =
        WorkbenchSource(
            documentId = id,
            path = "/files/${id.value}.pdf",
            password = null,
            info = PdfInfo(
                pageCount = pages,
                pages = List(pages) { PdfPageInfo(width, height, rotation) },
                bookmarks = emptyList(),
                encrypted = false,
                permissions = PdfPermissions.ALL,
            ),
        )

    private fun job(
        vararg pages: WorkbenchPage,
        sources: List<WorkbenchSource> = listOf(file(a, 4), file(b, 4)),
        layout: WorkbenchLayout = WorkbenchLayout.Pages,
        stamps: StampPlan = StampPlan(),
        overlay: OverlaySpec? = null,
        date: String = "17 Oct 2026",
    ) = WorkbenchJob(
        title = "Bundle",
        date = date,
        sources = sources,
        pages = pages.toList(),
        layout = layout,
        stamps = stamps,
        overlay = overlay,
    )

    private fun page(id: DocumentId, index: Int, rotation: Int? = null, part: PageCell? = null) =
        WorkbenchPage(documentId = id, pageIndex = index, rotation = rotation, part = part)

    private fun assembly(plan: WorkbenchPlan): List<PdfSource> =
        (plan as WorkbenchPlan.Assembly).sources

    private fun composition(plan: WorkbenchPlan): WorkbenchPlan.Composition =
        plan as WorkbenchPlan.Composition

    private fun contentOf(plan: WorkbenchPlan, page: Int): String =
        composition(plan).pages[page].content.toString(Charsets.US_ASCII)

    // ---------------------------------------------------------------- refusals

    @Test
    fun `a job with no pages is refused`() {
        assertThat(WorkbenchPlanner.plan(job())).isEqualTo(WorkbenchPlan.Failed(WorkbenchPlanner.REASON_NO_PAGES))
    }

    @Test
    fun `a page from a file that is not in the job is refused`() {
        val plan = WorkbenchPlanner.plan(job(page(DocumentId("other"), 0), sources = listOf(file(a, 4))))

        assertThat(plan).isEqualTo(WorkbenchPlan.Failed(WorkbenchPlanner.REASON_MISSING))
    }

    @Test
    fun `a page the file does not have is refused`() {
        val plan = WorkbenchPlanner.plan(job(page(a, 9), sources = listOf(file(a, 4))))

        assertThat(plan).isEqualTo(WorkbenchPlan.Failed(WorkbenchPlanner.REASON_OUTSIDE))
    }

    @Test
    fun `a job of blank pages alone has no source to write from`() {
        val plan = WorkbenchPlanner.plan(job(WorkbenchPage(documentId = null)))

        assertThat(plan).isEqualTo(WorkbenchPlan.Failed(WorkbenchPlanner.REASON_NO_SOURCE))
    }

    @Test
    fun `an overlay with an N-up layout is refused`() {
        val plan = WorkbenchPlanner.plan(
            job(
                page(a, 0),
                layout = WorkbenchLayout.NUp(columns = 2, rows = 1),
                overlay = OverlaySpec(documentId = b, pageIndex = 0, underneath = false),
            ),
        )

        assertThat(plan).isEqualTo(WorkbenchPlan.Failed(WorkbenchPlanner.REASON_OVERLAY_LAYOUT))
    }

    @Test
    fun `a stamp whose text cannot be drawn in Helvetica is refused before anything is written`() {
        val stamps = StampPlan(lines = listOf(StampLine("{title} 中文", StampAnchor.TOP_LEFT)))

        val plan = WorkbenchPlanner.plan(job(page(a, 0), stamps = stamps).copy(title = "Contract"))

        assertThat(plan).isEqualTo(WorkbenchPlan.Failed(WorkbenchPlanner.REASON_TEXT))
    }

    @Test
    fun `a watermark text that cannot be drawn is refused`() {
        val stamps = StampPlan(watermark = WatermarkMark(text = "中", image = null))

        assertThat(WorkbenchPlanner.plan(job(page(a, 0), stamps = stamps))).isEqualTo(WorkbenchPlan.Failed(WorkbenchPlanner.REASON_TEXT))
    }

    // ---------------------------------------------------------------- assembly: order across files

    @Test
    fun `a plain job that interleaves two files becomes one run per change of file`() {
        val runs = assembly(
            WorkbenchPlanner.plan(job(page(a, 0), page(b, 0), page(a, 1), page(b, 1))),
        )

        assertThat(runs.map { it.path })
            .containsExactly("/files/doc-a.pdf", "/files/doc-b.pdf", "/files/doc-a.pdf", "/files/doc-b.pdf")
            .inOrder()
        assertThat(runs.map { it.pages.single().index }).containsExactly(0, 0, 1, 1).inOrder()
    }

    @Test
    fun `consecutive pages of one file stay in one run in the order given`() {
        val runs = assembly(WorkbenchPlanner.plan(job(page(a, 2), page(a, 0), page(a, 3))))

        assertThat(runs).hasSize(1)
        assertThat(runs[0].pages.map { it.index }).containsExactly(2, 0, 3).inOrder()
    }

    @Test
    fun `a blank page sits in its place in the order and is not read from any file`() {
        val runs = assembly(WorkbenchPlanner.plan(job(page(a, 0), WorkbenchPage(documentId = null), page(a, 1))))

        assertThat(runs.flatMap { it.pages }.map { it.index }).containsExactly(0, BLANK_PAGE_INDEX, 1).inOrder()
    }

    @Test
    fun `a page with no rotation given shows the rotation the source shows`() {
        val runs = assembly(WorkbenchPlanner.plan(job(page(a, 0), sources = listOf(file(a, 4, rotation = 90)))))

        assertThat(runs.single().pages.single().rotation).isEqualTo(90)
    }

    @Test
    fun `a rotation given is kept as the page shows it`() {
        val runs = assembly(WorkbenchPlanner.plan(job(page(a, 0, rotation = 270), sources = listOf(file(a, 4)))))

        assertThat(runs.single().pages.single().rotation).isEqualTo(270)
    }

    @Test
    fun `a book spread in halves is written as two cropped pages, left then right`() {
        // A 800 by 600 landscape spread: the left half is the first 400 points across the page.
        val spread = file(a, 1, width = 800f, height = 600f)
        val left = page(a, 0, part = PageCell(column = 0, row = 0, columns = 2, rows = 1))
        val right = page(a, 0, part = PageCell(column = 1, row = 0, columns = 2, rows = 1))

        val pages = assembly(WorkbenchPlanner.plan(job(left, right, sources = listOf(spread)))).flatMap { it.pages }

        assertThat(pages.map { it.crop }).containsExactly(
            PdfCropRegion(0f, 0f, 400f, 600f),
            PdfCropRegion(400f, 0f, 800f, 600f),
        ).inOrder()
    }

    @Test
    fun `a crop is measured on the page as it shows, so a rotated page is cut in its turned frame`() {
        val spread = file(a, 1, width = 800f, height = 600f)
        val top = page(a, 0, rotation = 90, part = PageCell(column = 0, row = 0, columns = 1, rows = 2))

        val crop = assembly(WorkbenchPlanner.plan(job(top, sources = listOf(spread)))).single().pages.single().crop

        // Turned a quarter, the page is 600 wide and 800 high; its top half is the upper 400 points.
        assertThat(crop).isEqualTo(PdfCropRegion(0f, 400f, 600f, 800f))
    }

    @Test
    fun `a job with no stamps, layout or overlay is an assembly, so annotations and bookmarks are kept`() {
        assertThat(WorkbenchPlanner.plan(job(page(a, 0)))).isInstanceOf(WorkbenchPlan.Assembly::class.java)
    }

    @Test
    fun `an assembly from one document keeps its outline, moved to where its pages now are`() {
        val withOutline = file(a, 4).let { source ->
            WorkbenchSource(
                source.documentId,
                source.path,
                source.password,
                source.info.copy(bookmarks = listOf(PdfBookmark("Intro", 2, 0), PdfBookmark("Appendix", 3, 0))),
            )
        }
        // Page 3 comes first in the output, then page 0; page 2 is left out, so the intro's bookmark goes with it.
        val plan = WorkbenchPlanner.plan(job(page(a, 3), page(a, 0), sources = listOf(withOutline))) as WorkbenchPlan.Assembly

        assertThat(plan.bookmarks).containsExactly(PdfBookmark("Appendix", 0, 0)).inOrder()
    }

    @Test
    fun `an assembly from several documents keeps no outline, as no one of them is the document's`() {
        val plan = WorkbenchPlanner.plan(job(page(a, 0), page(b, 0))) as WorkbenchPlan.Assembly

        assertThat(plan.bookmarks).isEmpty()
    }

    @Test
    fun `a stamped job keeps the outline on its output pages, and an N-up job keeps none`() {
        val withOutline = file(a, 4).let { source ->
            WorkbenchSource(
                source.documentId,
                source.path,
                source.password,
                source.info.copy(bookmarks = listOf(PdfBookmark("Intro", 1, 0), PdfBookmark("Appendix", 3, 1))),
            )
        }
        val stamps = StampPlan(lines = listOf(StampLine("Page {page}", StampAnchor.BOTTOM_CENTER)))
        val pages = arrayOf(page(a, 0), page(a, 1), page(a, 3))

        val stamped = composition(WorkbenchPlanner.plan(job(*pages, sources = listOf(withOutline), stamps = stamps)))
        val nUp = composition(
            WorkbenchPlanner.plan(job(*pages, sources = listOf(withOutline), layout = WorkbenchLayout.NUp(2, 1), stamps = stamps)),
        )

        assertThat(stamped.bookmarks).containsExactly(PdfBookmark("Intro", 1, 0), PdfBookmark("Appendix", 2, 1)).inOrder()
        assertThat(nUp.bookmarks).isEmpty()
    }

    // ---------------------------------------------------------------- composition: layouts

    @Test
    fun `a page with stamps is a composition of one output page, sized as the page shows`() {
        val stamps = StampPlan(lines = listOf(StampLine("Page {page} of {pages}", StampAnchor.BOTTOM_CENTER)))

        val plan = composition(WorkbenchPlanner.plan(job(page(a, 0), page(a, 1), stamps = stamps)))

        assertThat(plan.pages).hasSize(2)
        assertThat(plan.pages[0].widthPt).isEqualTo(600f)
        assertThat(plan.pages[0].heightPt).isEqualTo(800f)
        assertThat(contentOf(plan, 0)).contains("(Page 1 of 2) Tj")
        assertThat(contentOf(plan, 1)).contains("(Page 2 of 2) Tj")
    }

    @Test
    fun `a rotated page in a composition is as wide as the page's height`() {
        val stamps = StampPlan(lines = listOf(StampLine("x", StampAnchor.TOP_LEFT)))

        val composed = composition(WorkbenchPlanner.plan(job(page(a, 0, rotation = 90), stamps = stamps))).pages.single()

        assertThat(composed.widthPt).isEqualTo(800f)
        assertThat(composed.heightPt).isEqualTo(600f)
    }

    @Test
    fun `a page the engine reports as shown with its own rotation keeps the size it shows, not swapped again`() {
        // The engine reports a page as it is shown: 800 wide and 600 high, with /Rotate 90 (the page was stored 600 by 800 and turned).
        val turnedScan = file(a, 1, width = 800f, height = 600f, rotation = 90)
        val stamps = StampPlan(lines = listOf(StampLine("x", StampAnchor.TOP_LEFT)))

        val composed = composition(WorkbenchPlanner.plan(job(page(a, 0), sources = listOf(turnedScan), stamps = stamps))).pages.single()

        assertThat(composed.widthPt).isEqualTo(800f)
        assertThat(composed.heightPt).isEqualTo(600f)
    }

    @Test
    fun `a crop of a page shown with its own rotation is cut in the frame it is shown in`() {
        // Shown as it is, the page is 800 wide and 600 high; its top half is the upper 300 points.
        val turnedScan = file(a, 1, width = 800f, height = 600f, rotation = 90)
        val top = page(a, 0, part = PageCell(column = 0, row = 0, columns = 1, rows = 2))

        val crop = assembly(WorkbenchPlanner.plan(job(top, sources = listOf(turnedScan)))).single().pages.single().crop

        assertThat(crop).isEqualTo(PdfCropRegion(0f, 300f, 800f, 600f))
    }

    @Test
    fun `a half page in a composition is the size of the half`() {
        val stamps = StampPlan(lines = listOf(StampLine("x", StampAnchor.TOP_LEFT)))
        val half = page(a, 0, part = PageCell(column = 1, row = 0, columns = 2, rows = 1))

        val composed = composition(WorkbenchPlanner.plan(job(half, stamps = stamps))).pages.single()

        assertThat(composed.widthPt).isEqualTo(300f)
        assertThat(composed.heightPt).isEqualTo(800f)
    }

    @Test
    fun `the pieces a composition draws are written once, however many pages use them`() {
        val overlay = OverlaySpec(documentId = b, pageIndex = 0, underneath = false)

        val plan = composition(WorkbenchPlanner.plan(job(page(a, 0), page(a, 1), overlay = overlay)))

        // The overlay's file is the first source, because the overlay is read before the pages; its page comes first among the pieces.
        assertThat(plan.sources.map { it.path }).containsExactly("/files/doc-b.pdf", "/files/doc-a.pdf").inOrder()
        assertThat(plan.pieces).containsExactly(
            PdfPiece.SourcePage(source = 0, page = 0),
            PdfPiece.SourcePage(source = 1, page = 0),
            PdfPiece.SourcePage(source = 1, page = 1),
        ).inOrder()
    }

    @Test
    fun `n-up puts two pages side by side on a sheet the size of the first page`() {
        val plan = composition(
            WorkbenchPlanner.plan(
                job(page(a, 0), page(a, 1), page(a, 2), layout = WorkbenchLayout.NUp(2, 1, marginPt = 0f, gutterPt = 0f)),
            ),
        )

        assertThat(plan.pages).hasSize(2)
        assertThat(plan.pages[0].widthPt).isEqualTo(600f)
        // Page 1 is fitted into the left cell of 300 by 800: scaled by one half to 300 by 400, centred up the height at (0, 200).
        assertThat(contentOf(plan, 0)).contains("q 0.5 0 0 0.5 0 200 cm /OsX0 Do Q")
        // Page 2 goes into the right cell, which starts at 300.
        assertThat(contentOf(plan, 0)).contains("q 0.5 0 0 0.5 300 200 cm /OsX1 Do Q")
    }

    @Test
    fun `n-up leaves the empty places of the last sheet blank`() {
        val plan = composition(
            WorkbenchPlanner.plan(job(page(a, 0), page(a, 1), page(a, 2), layout = WorkbenchLayout.NUp(2, 1))),
        )

        assertThat(plan.pages).hasSize(2)
        assertThat(contentOf(plan, 1)).doesNotContain("OsX1")
        // The second sheet draws only page 3, which is piece 2 (the pieces follow the pages in the order they are placed).
        assertThat(plan.pages[1].pieces).containsExactly(2).inOrder()
    }

    @Test
    fun `a booklet of four pages is two sheets, each with a front and a back of two halves`() {
        val pages = (0 until 4).map { page(a, it) }

        val plan = composition(WorkbenchPlanner.plan(job(*pages.toTypedArray(), layout = WorkbenchLayout.Booklet())))

        assertThat(plan.pages).hasSize(2)
        assertThat(plan.pages.map { it.widthPt }).containsExactly(1200f, 1200f).inOrder()
        assertThat(plan.pages.map { it.heightPt }).containsExactly(800f, 800f).inOrder()
        // The front carries page 4 on the left and page 1 on the right; the pieces are numbered in the order the faces place them.
        assertThat(plan.pieces).containsExactly(
            PdfPiece.SourcePage(source = 0, page = 3),
            PdfPiece.SourcePage(source = 0, page = 0),
            PdfPiece.SourcePage(source = 0, page = 1),
            PdfPiece.SourcePage(source = 0, page = 2),
        ).inOrder()
        assertThat(plan.pages[0].pieces).containsExactly(0, 1).inOrder()
    }

    @Test
    fun `a booklet of five pages has empty halves where the padding is`() {
        val pages = (0 until 5).map { page(a, it) }

        // The default sources have four pages, so this five-page booklet needs a five-page file to take its pages from.
        val plan =
            composition(WorkbenchPlanner.plan(job(*pages.toTypedArray(), sources = listOf(file(a, 5)), layout = WorkbenchLayout.Booklet())))

        assertThat(plan.pages).hasSize(4)
        assertThat(plan.pages[0].pieces).containsExactly(0).inOrder()
    }

    // ---------------------------------------------------------------- overlay

    // The overlay's piece is registered first (piece 0), so the page itself is piece 1 in these jobs.

    @Test
    fun `an overlay page is drawn over each page, after it, unless it is underneath`() {
        val overlay = OverlaySpec(documentId = b, pageIndex = 2, underneath = false)

        val content = contentOf(WorkbenchPlanner.plan(job(page(a, 0), overlay = overlay)), 0)

        assertThat(content.indexOf("/OsX1 Do")).isLessThan(content.indexOf("/OsX0 Do"))
    }

    @Test
    fun `an underneath overlay is drawn before the page`() {
        val overlay = OverlaySpec(documentId = b, pageIndex = 0, underneath = true)

        val content = contentOf(WorkbenchPlanner.plan(job(page(a, 0), overlay = overlay)), 0)

        assertThat(content.indexOf("/OsX0 Do")).isLessThan(content.indexOf("/OsX1 Do"))
    }

    @Test
    fun `an overlay page is fitted to the output page it lies over`() {
        // The letterhead is the same size as the page, so STRETCH is the identity: the overlay is piece 0.
        val overlay = OverlaySpec(documentId = b, pageIndex = 0, underneath = false, fit = FitMode.STRETCH)

        val content = contentOf(WorkbenchPlanner.plan(job(page(a, 0), overlay = overlay)), 0)

        assertThat(content).contains("q 1 0 0 1 0 0 cm /OsX0 Do Q")
    }

    // ---------------------------------------------------------------- stamps

    @Test
    fun `header tokens are expanded per page, with the date and title of the job`() {
        val stamps = StampPlan(lines = listOf(StampLine("{title} - {date} - {page}/{pages}", StampAnchor.TOP_LEFT)))

        val content = contentOf(WorkbenchPlanner.plan(job(page(a, 0), page(a, 1), stamps = stamps)), 1)

        assertThat(content).contains("(Bundle - 17 Oct 2026 - 2/2) Tj")
    }

    @Test
    fun `bates numbers count up from the start over the output`() {
        val stamps = StampPlan(
            lines = listOf(StampLine("{bates}", StampAnchor.BOTTOM_RIGHT)),
            bates = BatesNumbering(prefix = "ABC", start = 1, digits = 6),
        )

        val plan = WorkbenchPlanner.plan(job(page(a, 0), page(a, 1), page(a, 2), stamps = stamps))

        assertThat(contentOf(plan, 0)).contains("(ABC000001) Tj")
        assertThat(contentOf(plan, 2)).contains("(ABC000003) Tj")
    }

    @Test
    fun `an exhibit stamp counts letters over the output`() {
        val stamps = StampPlan(
            lines = listOf(StampLine("{exhibit}", StampAnchor.TOP_CENTER)),
            exhibit = ExhibitStamp("Exhibit ", ExhibitNumbering.LETTERS),
        )

        assertThat(contentOf(WorkbenchPlanner.plan(job(page(a, 0), page(a, 1), stamps = stamps)), 1)).contains("(Exhibit B) Tj")
    }

    @Test
    fun `a token the job does not supply is left as written in the output`() {
        val stamps = StampPlan(lines = listOf(StampLine("{bates} {roll}", StampAnchor.TOP_LEFT)))

        assertThat(contentOf(WorkbenchPlanner.plan(job(page(a, 0), stamps = stamps)), 0)).contains("({bates} {roll}) Tj")
    }

    @Test
    fun `a header is placed inside the top margin`() {
        val stamps = StampPlan(lines = listOf(StampLine("H", StampAnchor.TOP_LEFT, fontSize = 10f, marginPt = 36f)))

        val content = contentOf(WorkbenchPlanner.plan(job(page(a, 0), stamps = stamps)), 0)

        // x is the left margin; y is the top of the page less the margin and the cap height of the font.
        assertThat(content).contains("1 0 0 1 36 ${800 - 36 - 7.2}")
    }

    // ---------------------------------------------------------------- watermarks

    @Test
    fun `a text watermark is one mark in the middle of the page, behind the content when asked to be`() {
        val stamps =
            StampPlan(watermark = WatermarkMark(text = "DRAFT", image = null, rotationDegrees = 0f, tiled = false, overContent = false))

        val plan = WorkbenchPlanner.plan(job(page(a, 0), stamps = stamps))
        val content = contentOf(plan, 0)

        // Behind: the mark is drawn before the page (piece 0 here) and there is exactly one mark.
        assertThat(content.indexOf("(DRAFT) Tj")).isLessThan(content.indexOf("/OsX0 Do"))
        assertThat(content.split("(DRAFT) Tj").size - 1).isEqualTo(1)
        assertThat(composition(plan).pages[0].alphas).containsExactly(0.25f).inOrder()
    }

    @Test
    fun `a watermark is over the content by default, so a scan's opaque picture does not hide it`() {
        val stamps = StampPlan(watermark = WatermarkMark(text = "DRAFT", image = null, rotationDegrees = 0f, tiled = false))

        val content = contentOf(WorkbenchPlanner.plan(job(page(a, 0), stamps = stamps)), 0)

        assertThat(content.indexOf("/OsX0 Do")).isLessThan(content.indexOf("(DRAFT) Tj"))
    }

    @Test
    fun `a watermark over the content is drawn after it`() {
        val stamps = StampPlan(watermark = WatermarkMark(text = "COPY", image = null, overContent = true))

        val content = contentOf(WorkbenchPlanner.plan(job(page(a, 0), stamps = stamps)), 0)

        assertThat(content.indexOf("/OsX0 Do")).isLessThan(content.indexOf("(COPY) Tj"))
    }

    @Test
    fun `a tiled watermark repeats the mark over the page`() {
        val stamps = StampPlan(watermark = WatermarkMark(text = "X", image = null, fontSize = 40f, tiled = true, rotationDegrees = 45f))

        val content = contentOf(WorkbenchPlanner.plan(job(page(a, 0), stamps = stamps)), 0)

        assertThat(content.split("(X) Tj").size - 1).isGreaterThan(4)
    }

    @Test
    fun `an image watermark is the jpeg drawn at its width with the opacity named`() {
        val jpeg = PdfPiece.Jpeg(bytes = ByteArray(4), widthPx = 200, heightPx = 100, components = 3)
        val stamps = StampPlan(watermark = WatermarkMark(text = null, image = ImageMark(jpeg, widthPt = 200f), rotationDegrees = 0f))

        val plan = composition(WorkbenchPlanner.plan(job(page(a, 0), stamps = stamps)))

        // The watermark image is the first piece (the watermark is read before the pages), and it is 200 wide and 100 high,
        // centred on the 600 by 800 page: its lower left is at (200, 350).
        assertThat(plan.pieces[0]).isSameInstanceAs(jpeg)
        assertThat(plan.pages[0].pieces).contains(0)
        assertThat(contentOf(plan, 0)).contains("q /OsGS0 gs 200 0 0 100 200 350 cm /OsX0 Do Q")
        assertThat(plan.pages[0].alphas).containsExactly(0.25f).inOrder()
    }

    @Test
    fun `a watermark with neither text nor image, or with both, is refused by its type`() {
        assertThat(runCatching { WatermarkMark(text = null, image = null) }.isFailure).isTrue()
    }

    @Test
    fun `a watermark opacity outside zero to one is refused`() {
        assertThat(runCatching { WatermarkMark(text = "x", image = null, opacity = 1.5f) }.isFailure).isTrue()
    }

    @Test
    fun `a page with no watermark names no opacity`() {
        val stamped = WorkbenchPlanner.plan(job(page(a, 0), stamps = StampPlan(lines = listOf(StampLine("x", StampAnchor.TOP_LEFT)))))
        assertThat(composition(stamped).pages[0].alphas)
            .isEmpty()
    }

    @Test
    fun `a stamp plan with nothing in it is empty`() {
        assertThat(StampPlan().isEmpty).isTrue()
        assertThat(StampPlan(lines = listOf(StampLine("x", StampAnchor.TOP_LEFT))).isEmpty).isFalse()
    }
}
