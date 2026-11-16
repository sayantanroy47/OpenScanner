// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf.workbench

import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.PdfCropRegion
import app.openscanner.engine.pdf.PdfInfo
import app.openscanner.engine.pdf.PdfPageInfo
import app.openscanner.engine.pdf.PdfPermissions
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Crop margins, the three standard fonts, and the placements annotation carry follows. */
class PlannerAdditionsTest {
    private val a = DocumentId("doc-a")

    private fun file(pages: Int = 2, width: Float = 600f, height: Float = 800f): WorkbenchSource = WorkbenchSource(
        documentId = a,
        path = "/files/a.pdf",
        password = null,
        info = PdfInfo(
            pageCount = pages,
            pages = List(pages) { PdfPageInfo(width, height, 0) },
            bookmarks = emptyList(),
            encrypted = false,
            permissions = PdfPermissions.ALL,
        ),
    )

    private fun job(
        vararg pages: WorkbenchPage,
        insets: CropInsets? = null,
        layout: WorkbenchLayout = WorkbenchLayout.Pages,
        stamps: StampPlan = StampPlan(),
    ) = WorkbenchJob(
        title = "t",
        date = "d",
        sources = listOf(file()),
        pages = pages.toList(),
        layout = layout,
        stamps = stamps,
        cropInsets = insets,
    )

    private fun page(index: Int) = WorkbenchPage(documentId = a, pageIndex = index)

    // ---------------------------------------------------------------- crop margins

    @Test
    fun `crop margins take each edge in, and the page keeps what is inside`() {
        val inset = CropInsets(leftPt = 10f, bottomPt = 20f, rightPt = 30f, topPt = 40f).apply(Box(0f, 0f, 600f, 800f))

        assertThat(inset).isEqualTo(Box(10f, 20f, 570f, 760f))
    }

    @Test
    fun `margins that leave no area leave nothing`() {
        assertThat(CropInsets(300f, 0f, 300f, 0f).apply(Box(0f, 0f, 600f, 800f))).isNull()
    }

    @Test
    fun `a negative margin is refused`() {
        assertThat(runCatching { CropInsets(-1f, 0f, 0f, 0f) }.isFailure).isTrue()
    }

    @Test
    fun `an assembly with margins crops every page to its inset`() {
        val plan = WorkbenchPlanner.plan(job(page(0), insets = CropInsets(100f, 0f, 0f, 0f))) as WorkbenchPlan.Assembly

        assertThat(plan.sources.single().pages.single().crop).isEqualTo(PdfCropRegion(100f, 0f, 600f, 800f))
    }

    @Test
    fun `no margins leaves an assembly's pages uncropped`() {
        val plan = WorkbenchPlanner.plan(job(page(0))) as WorkbenchPlan.Assembly

        assertThat(plan.sources.single().pages.single().crop).isNull()
    }

    @Test
    fun `margins that take a page to nothing refuse the whole job before anything is written`() {
        val plan = WorkbenchPlanner.plan(job(page(0), insets = CropInsets(400f, 0f, 400f, 0f)))

        assertThat(plan).isEqualTo(WorkbenchPlan.Failed(WorkbenchPlanner.REASON_CROP))
    }

    @Test
    fun `margins apply to a composition's output page too, which is the inset size`() {
        val stamps = StampPlan(lines = listOf(StampLine("x", StampAnchor.TOP_LEFT)))

        val composed = (
            WorkbenchPlanner.plan(job(page(0), insets = CropInsets(100f, 50f, 0f, 0f), stamps = stamps))
                as WorkbenchPlan.Composition
        ).pages.single()

        assertThat(composed.widthPt).isWithin(1e-3f).of(500f)
        assertThat(composed.heightPt).isWithin(1e-3f).of(750f)
    }

    // ---------------------------------------------------------------- fonts

    @Test
    fun `helvetica, times and courier have their own resource names and base fonts`() {
        assertThat(StampFont.HELVETICA.resourceName).isEqualTo("OsF1")
        assertThat(StampFont.TIMES.resourceName).isEqualTo("OsF2")
        assertThat(StampFont.COURIER.resourceName).isEqualTo("OsF3")
        assertThat(StampFont.TIMES.pdfBaseFont).isEqualTo("Times-Roman")
        assertThat(StampFont.COURIER.pdfBaseFont).isEqualTo("Courier")
    }

    @Test
    fun `times widths are the standard ones, a is 444 and space 250`() {
        assertThat(TextMetrics.width("a", 1000f, StampFont.TIMES)).isWithin(1e-3f).of(444f)
        assertThat(TextMetrics.width(" ", 1000f, StampFont.TIMES)).isWithin(1e-3f).of(250f)
    }

    @Test
    fun `courier is monospaced at 600 for every character`() {
        assertThat(TextMetrics.width("iW.", 1000f, StampFont.COURIER)).isWithin(1e-3f).of(1800f)
    }

    @Test
    fun `a stamp in times draws with the times resource`() {
        val stamps = StampPlan(lines = listOf(StampLine("Hi", StampAnchor.TOP_LEFT, font = StampFont.TIMES)))

        val content = (WorkbenchPlanner.plan(job(page(0), stamps = stamps)) as WorkbenchPlan.Composition).pages.single().content
            .toString(Charsets.US_ASCII)

        assertThat(content).contains("/OsF2 9 Tf")
    }

    // ---------------------------------------------------------------- placements for annotation carry

    @Test
    fun `a composed page lists each source page it places with the matrix it draws it by`() {
        val stamps = StampPlan(lines = listOf(StampLine("x", StampAnchor.TOP_LEFT)))

        val composed = (
            WorkbenchPlanner.plan(
                job(page(0), page(1), layout = WorkbenchLayout.NUp(columns = 2, rows = 1, marginPt = 0f, gutterPt = 0f), stamps = stamps),
            ) as WorkbenchPlan.Composition
        ).pages.single()

        assertThat(composed.placements).hasSize(2)
        // The first page is fitted into the left cell of 300 by 800: half size, centred up the height at (0, 200).
        val first = composed.placements[0]
        assertThat(first.a).isWithin(1e-4f).of(0.5f)
        assertThat(first.d).isWithin(1e-4f).of(0.5f)
        assertThat(first.f).isWithin(1e-4f).of(200f)
        // The second page goes into the right cell, which starts at 300.
        assertThat(composed.placements[1].e).isWithin(1e-4f).of(300f)
    }

    @Test
    fun `a page with no source drawn, such as a blank, lists no placements`() {
        val stamps = StampPlan(lines = listOf(StampLine("x", StampAnchor.TOP_LEFT)))

        val composed = (
            WorkbenchPlanner.plan(job(WorkbenchPage(documentId = null), page(0), stamps = stamps))
                as WorkbenchPlan.Composition
        ).pages.first()

        assertThat(composed.placements).isEmpty()
    }

    @Test
    fun `a page with a crop region is placed with a translation to the region`() {
        val stamps = StampPlan(lines = listOf(StampLine("x", StampAnchor.TOP_LEFT)))
        val right = WorkbenchPage(documentId = a, pageIndex = 0, part = PageCell(column = 1, row = 0, columns = 2, rows = 1))

        val placement = (WorkbenchPlanner.plan(job(right, stamps = stamps)) as WorkbenchPlan.Composition).pages.single().placements.single()

        // The right half starts 300 points across, so the page is drawn 300 points to the left.
        assertThat(placement.e).isWithin(1e-4f).of(-300f)
        assertThat(placement.f).isWithin(1e-4f).of(0f)
    }
}
