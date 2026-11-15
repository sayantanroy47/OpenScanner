// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.PdfCompression
import app.openscanner.engine.pdf.PdfImageInfo
import app.openscanner.engine.pdf.PdfImageTarget
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfReadResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * The expert compression panel (phase 5.5, FR-PDF-020): the image rows, the per-image targets, the file-wide switches, the size
 * preview and the in-place write. The fake tools answer what each test scripts; nothing is written.
 */
class ExpertCompressViewModelTest {
    private val id = DocumentId("doc")
    private lateinit var tools: FakePdfToolApi

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        tools = FakePdfToolApi().apply {
            add(testDocument("doc", "Scans", sizeBytes = 9_000_000L))
            inspectAnswer = { _, _ -> PdfOpenResult.Opened(testInfo(2)) }
            imagesAnswer = PdfReadResult.Read(listOf(scan(page = 0, name = "Im1", pixels = 2_400 to 3_200, drawnPt = 288f to 384f)))
        }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun scan(
        page: Int,
        name: String,
        pixels: Pair<Int, Int>,
        drawnPt: Pair<Float, Float>,
        stored: Long = 1_500_000L,
    ) = PdfImageInfo(
        pageIndex = page,
        resourceName = name,
        objectNumber = 40 + page,
        pixelWidth = pixels.first,
        pixelHeight = pixels.second,
        bitsPerComponent = 8,
        components = 3,
        storedBytes = stored,
        displayWidthPt = drawnPt.first,
        displayHeightPt = drawnPt.second,
    )

    private fun model() = ExpertCompressViewModel(id, tools)

    @Test
    fun `opening lists every image with its size and the resolution it is drawn at`() {
        val model = model()

        val row = model.state.value.rows.single()
        assertThat(model.state.value.status).isEqualTo(OrganizeStatus.READY)
        assertThat(row.key).isEqualTo("0/Im1")
        assertThat(row.pixelWidth).isEqualTo(2_400)
        assertThat(row.pixelHeight).isEqualTo(3_200)
        assertThat(row.dpi!!).isWithin(0.5f).of(600f)
        assertThat(row.targetDpi).isEqualTo(600)
        assertThat(row.touched).isFalse()
    }

    @Test
    fun `an in-place write shows its progress and Stop leaves the file as it was`() {
        tools.inPlaceGate = kotlinx.coroutines.CompletableDeferred()
        val model = model()

        model.onAction(ExpertCompressAction.Apply)
        assertThat(model.state.value.busy).isTrue()
        assertThat(model.state.value.progressDone).isEqualTo(1)
        assertThat(model.state.value.progressTotal).isEqualTo(4)

        model.onAction(ExpertCompressAction.Stop)

        assertThat(model.state.value.busy).isFalse()
        assertThat(model.state.value.applied).isFalse()
        assertThat(model.state.value.progressTotal).isEqualTo(0)
        assertThat(model.state.value.errorKey).isEqualTo(REASON_STOPPED)
        assertThat(tools.inPlaceCalls).isEmpty()
    }

    @Test
    fun `the title and the original size come from the document`() {
        val model = model()

        assertThat(model.state.value.title).isEqualTo("Scans")
        assertThat(model.state.value.originalBytes).isEqualTo(9_000_000L)
    }

    @Test
    fun `an image the page does not draw starts at the default resolution`() {
        val undrawn = scan(page = 1, name = "Form1", pixels = 800 to 600, drawnPt = 0f to 0f)

        val row = ExpertCompressViewModel.rowOf(undrawn)

        assertThat(row.dpi).isNull()
        assertThat(row.targetDpi).isEqualTo(ExpertCompressViewModel.DEFAULT_DPI)
        assertThat(row.quality).isEqualTo(ExpertCompressViewModel.DEFAULT_QUALITY)
    }

    @Test
    fun `a starting resolution above the writer's range is clamped to it`() {
        val sharp = scan(page = 0, name = "Huge", pixels = 12_000 to 12_000, drawnPt = 100f to 100f)

        val row = ExpertCompressViewModel.rowOf(sharp)

        assertThat(row.dpi!!).isWithin(0.5f).of(8_640f)
        assertThat(row.targetDpi).isEqualTo(PdfCompression.MAX_DPI)
    }

    @Test
    fun `a starting resolution below the writer's range is clamped to it`() {
        val tiny = scan(page = 0, name = "Tiny", pixels = 10 to 10, drawnPt = 720f to 720f)

        val row = ExpertCompressViewModel.rowOf(tiny)

        assertThat(row.dpi).isEqualTo(1f)
        assertThat(row.targetDpi).isEqualTo(PdfCompression.MIN_DPI)
    }

    @Test
    fun `every image starts untouched, so nothing is re-encoded until the person asks`() {
        tools.imagesAnswer = PdfReadResult.Read(
            listOf(
                scan(page = 0, name = "A", pixels = 1_000 to 1_000, drawnPt = 72f to 72f),
                scan(page = 1, name = "B", pixels = 1_000 to 1_000, drawnPt = 72f to 72f),
            ),
        )

        val model = model()

        assertThat(model.state.value.rows).hasSize(2)
        assertThat(model.state.value.rows.none { it.touched }).isTrue()
        assertThat(ExpertCompressViewModel.compressionOf(model.state.value).imageTargets).isEmpty()
    }

    @Test
    fun `setting a target marks only that image as touched`() {
        tools.imagesAnswer = PdfReadResult.Read(
            listOf(
                scan(page = 0, name = "A", pixels = 1_000 to 1_000, drawnPt = 72f to 72f),
                scan(page = 0, name = "B", pixels = 1_000 to 1_000, drawnPt = 72f to 72f),
            ),
        )
        val model = model()

        model.onAction(ExpertCompressAction.SetImage(key = "0/B", targetDpi = 150, quality = 75))

        val rows = model.state.value.rows.associateBy { it.key }
        assertThat(rows.getValue("0/B").touched).isTrue()
        assertThat(rows.getValue("0/B").targetDpi).isEqualTo(150)
        assertThat(rows.getValue("0/A").touched).isFalse()
    }

    @Test
    fun `setting a target for a key that is not in the document changes nothing`() {
        val model = model()
        val before = model.state.value.rows

        model.onAction(ExpertCompressAction.SetImage(key = "9/Nope", targetDpi = 150, quality = 75))

        assertThat(model.state.value.rows).isEqualTo(before)
    }

    @Test
    fun `keeping an image puts it back to its own bytes`() {
        val model = model()
        model.onAction(ExpertCompressAction.SetImage(key = "0/Im1", targetDpi = 150, quality = 50))

        model.onAction(ExpertCompressAction.KeepImage(key = "0/Im1"))

        assertThat(model.state.value.rows.single().touched).isFalse()
        assertThat(ExpertCompressViewModel.compressionOf(model.state.value).imageTargets).isEmpty()
    }

    @Test
    fun `a change clears the size measured for the old settings`() {
        val model = model()
        model.onAction(ExpertCompressAction.Preview)
        assertThat(model.state.value.predictedBytes).isEqualTo(tools.predictedBytes)

        model.onAction(ExpertCompressAction.SetSubsetFonts(on = true))

        assertThat(model.state.value.predictedBytes).isNull()
    }

    @Test
    fun `the preview measures the size the current settings would write`() {
        val model = model()
        model.onAction(ExpertCompressAction.SetImage(key = "0/Im1", targetDpi = 150, quality = 75))
        tools.predictedBytes = 420_000L

        model.onAction(ExpertCompressAction.Preview)

        assertThat(model.state.value.predictedBytes).isEqualTo(420_000L)
        assertThat(model.state.value.predicting).isFalse()
        val measured = tools.predictCalls.single()
        assertThat(measured!!.imageTargets.single().maxDpi).isEqualTo(150)
    }

    @Test
    fun `only touched images become targets, with their own displayed size`() {
        val model = model()
        model.onAction(ExpertCompressAction.SetImage(key = "0/Im1", targetDpi = 200, quality = 90))

        val compression = ExpertCompressViewModel.compressionOf(model.state.value)

        assertThat(compression.imageTargets).containsExactly(
            PdfImageTarget(
                pageIndex = 0,
                resourceName = "Im1",
                maxDpi = 200,
                jpegQuality = 90,
                displayWidthPt = 288f,
                displayHeightPt = 384f,
            ),
        )
    }

    @Test
    fun `the file-wide resolution and quality are the widest the writer allows`() {
        val compression = ExpertCompressViewModel.compressionOf(ExpertCompressUiState())

        assertThat(compression.maxDpi).isEqualTo(PdfCompression.MAX_DPI)
        assertThat(compression.jpegQuality).isEqualTo(PdfCompression.MAX_QUALITY)
        assertThat(compression.imageTargets).isEmpty()
    }

    @Test
    fun `targets and quality outside the writer's range are clamped when they are used`() {
        val state = ExpertCompressUiState(
            rows = listOf(
                ExpertCompressViewModel.rowOf(scan(page = 0, name = "A", pixels = 500 to 500, drawnPt = 72f to 72f))
                    .copy(targetDpi = 5_000, quality = 150, touched = true),
                ExpertCompressViewModel.rowOf(scan(page = 0, name = "B", pixels = 500 to 500, drawnPt = 72f to 72f))
                    .copy(targetDpi = 1, quality = 0, touched = true),
            ),
        )

        val targets = ExpertCompressViewModel.compressionOf(state).imageTargets.associateBy { it.resourceName }

        assertThat(targets.getValue("A").maxDpi).isEqualTo(PdfCompression.MAX_DPI)
        assertThat(targets.getValue("A").jpegQuality).isEqualTo(PdfCompression.MAX_QUALITY)
        assertThat(targets.getValue("B").maxDpi).isEqualTo(PdfCompression.MIN_DPI)
        assertThat(targets.getValue("B").jpegQuality).isEqualTo(PdfCompression.MIN_QUALITY)
    }

    @Test
    fun `the file-wide switches reach the writer`() {
        val model = model()

        model.onAction(ExpertCompressAction.SetSubsetFonts(on = true))
        model.onAction(ExpertCompressAction.SetObjectStreams(on = true))
        model.onAction(ExpertCompressAction.SetDropThumbnails(on = true))
        val compression = ExpertCompressViewModel.compressionOf(model.state.value)

        assertThat(compression.subsetFonts).isTrue()
        assertThat(compression.objectStreams).isTrue()
        assertThat(compression.dropThumbnails).isTrue()
    }

    @Test
    fun `the switches start off`() {
        val model = model()

        assertThat(model.state.value.subsetFonts).isFalse()
        assertThat(model.state.value.objectStreams).isFalse()
        assertThat(model.state.value.dropThumbnails).isFalse()
    }

    @Test
    fun `compressing in place writes the chosen settings over the file`() {
        val model = model()
        model.onAction(ExpertCompressAction.SetImage(key = "0/Im1", targetDpi = 300, quality = 90))
        model.onAction(ExpertCompressAction.SetObjectStreams(on = true))

        model.onAction(ExpertCompressAction.Apply)

        assertThat(tools.inPlaceCalls).hasSize(1)
        val written = tools.inPlaceCalls.single()
        assertThat(written.objectStreams).isTrue()
        assertThat(written.imageTargets.single().maxDpi).isEqualTo(300)
        assertThat(model.state.value.applied).isTrue()
        assertThat(model.state.value.busy).isFalse()
        // The size before stays the size before; the size after is its own figure.
        assertThat(model.state.value.originalBytes).isEqualTo(9_000_000L)
        assertThat(model.state.value.errorKey).isNull()
    }

    @Test
    fun `after an in-place compress a second one is not started`() {
        val model = model()
        model.onAction(ExpertCompressAction.Apply)

        model.onAction(ExpertCompressAction.Apply)

        assertThat(tools.inPlaceCalls).hasSize(1)
    }

    @Test
    fun `a failed in-place compress keeps the panel open and says why`() {
        tools.inPlaceResult = OsResult.failure(OsError.Failed("pdf_snapshot_failed"))
        val model = model()

        model.onAction(ExpertCompressAction.Apply)

        assertThat(model.state.value.applied).isFalse()
        assertThat(model.state.value.busy).isFalse()
        assertThat(model.state.value.errorKey).isEqualTo("pdf_snapshot_failed")
    }

    @Test
    fun `dismissing a message clears it`() {
        tools.inPlaceResult = OsResult.failure(OsError.Failed("pdf_write_failed"))
        val model = model()
        model.onAction(ExpertCompressAction.Apply)

        model.onAction(ExpertCompressAction.DismissMessage)

        assertThat(model.state.value.errorKey).isNull()
    }

    @Test
    fun `a measurement that writes nothing still ends the measuring state`() {
        val model = model()
        tools.predictedBytes = 0L
        model.onAction(ExpertCompressAction.Preview)

        assertThat(model.state.value.predicting).isFalse()
        assertThat(model.state.value.predictedBytes).isEqualTo(0L)
    }

    @Test
    fun `an encrypted file asks for its password`() {
        tools.inspectAnswer = { _, _ -> PdfOpenResult.PasswordRequired }

        val model = model()

        assertThat(model.state.value.status).isEqualTo(OrganizeStatus.PASSWORD_REQUIRED)
        assertThat(model.state.value.rows).isEmpty()
    }

    @Test
    fun `a wrong password is reported, not accepted`() {
        tools.inspectAnswer = { _, _ -> PdfOpenResult.WrongPassword }

        val model = model()

        assertThat(model.state.value.status).isEqualTo(OrganizeStatus.WRONG_PASSWORD)
    }

    @Test
    fun `unlocking opens the file with the password and lists its images`() {
        tools.inspectAnswer = { _, password ->
            when (password) {
                null -> PdfOpenResult.PasswordRequired
                "open-sesame" -> PdfOpenResult.Opened(testInfo(2))
                else -> PdfOpenResult.WrongPassword
            }
        }
        val model = model()
        assertThat(model.state.value.status).isEqualTo(OrganizeStatus.PASSWORD_REQUIRED)

        model.onAction(ExpertCompressAction.Unlock(password = "open-sesame"))

        assertThat(model.state.value.status).isEqualTo(OrganizeStatus.READY)
        assertThat(model.state.value.rows).hasSize(1)
    }

    @Test
    fun `an unreadable image list fails the panel with the reason`() {
        tools.imagesAnswer = PdfReadResult.Unreadable("pdf_unreadable")

        val model = model()

        assertThat(model.state.value.status).isEqualTo(OrganizeStatus.FAILED)
        assertThat(model.state.value.errorKey).isEqualTo("pdf_unreadable")
    }

    @Test
    fun `a document that is not in the library fails the panel`() {
        tools = FakePdfToolApi()

        val model = model()

        assertThat(model.state.value.status).isEqualTo(OrganizeStatus.FAILED)
        assertThat(model.state.value.errorKey).isEqualTo("pdf_missing")
    }

    @Test
    fun `the row key is the page and the resource name, so two pages can each have an image of that name`() {
        assertThat(ExpertCompressViewModel.keyOf(2, "Im1")).isEqualTo("2/Im1")
        assertThat(ExpertCompressViewModel.keyOf(0, "Im1")).isNotEqualTo(ExpertCompressViewModel.keyOf(1, "Im1"))
    }

    @Test
    fun `a row keeps the stored size the image takes now`() {
        val row = ExpertCompressViewModel.rowOf(scan(page = 0, name = "A", pixels = 500 to 500, drawnPt = 72f to 72f, stored = 77_000L))

        assertThat(row.storedBytes).isEqualTo(77_000L)
        assertThat(row.pixelWidth).isEqualTo(500)
    }
}
