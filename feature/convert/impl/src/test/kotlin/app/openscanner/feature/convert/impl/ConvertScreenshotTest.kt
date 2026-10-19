// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import app.openscanner.core.domain.convert.ArchivalFormat
import app.openscanner.core.domain.convert.ArchivalOptions
import app.openscanner.core.domain.convert.ConversionFailure
import app.openscanner.core.domain.convert.ImageSource
import app.openscanner.core.domain.convert.ImagesToPdfOptions
import app.openscanner.core.navigation.FlowKind
import app.openscanner.core.domain.importing.StagedFile
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.engine.office.OfficeFormat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The two conversion screens in the variant matrix (M1 plan 1.1-11): the empty and filled Images to PDF, a finished one and
 * a failed one, and the PDF to pictures screen with a PDF chosen. Each is drawn from a plain state. Baselines are not recorded
 * in the implementation pass.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ConvertScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `DesignGalleryScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private val pictures = listOf(
        ImageSource(File("scan-1.jpg"), "Receipt front.jpg"),
        ImageSource(File("scan-2.jpg"), "Receipt back.jpg"),
    )

    @Test
    fun imagesToPdfEmpty() {
        screenshot.setContent {
            ImagesToPdfContent(state = ImagesToPdfUiState(), onAction = {}, onBack = {}, onDone = {})
        }
        screenshot.capture("images_to_pdf_empty")
    }

    @Test
    fun imagesToPdfWithPictures() {
        screenshot.setContent {
            ImagesToPdfContent(
                state = ImagesToPdfUiState(plan = ImagesToPdfPlan(images = pictures, options = ImagesToPdfOptions())),
                onAction = {},
                onBack = {},
                onDone = {},
            )
        }
        screenshot.capture("images_to_pdf_pictures")
    }

    @Test
    fun imagesToPdfFailed() {
        screenshot.setContent {
            ImagesToPdfContent(
                state = ImagesToPdfUiState(
                    plan = ImagesToPdfPlan(images = pictures),
                    phase = ConvertPhase.Failed(ConversionFailure.NO_READABLE_IMAGES),
                ),
                onAction = {},
                onBack = {},
                onDone = {},
            )
        }
        screenshot.capture("images_to_pdf_failed")
    }

    @Test
    fun pdfToImagesChooseFile() {
        screenshot.setContent {
            PdfToImagesContent(state = PdfToImagesUiState(), onAction = {}, onBack = {})
        }
        screenshot.capture("pdf_to_images_choose")
    }

    @Test
    fun pdfToImagesWithSource() {
        screenshot.setContent {
            PdfToImagesContent(
                state = PdfToImagesUiState(
                    source = StagedFile(File("report.pdf"), "Quarterly report.pdf"),
                    pageCount = 12,
                ),
                onAction = {},
                onBack = {},
            )
        }
        screenshot.capture("pdf_to_images_source")
    }

    @Test
    fun pdfToOfficeChooseFile() {
        screenshot.setContent {
            PdfToOfficeContent(state = PdfToOfficeUiState(), onAction = {}, onBack = {})
        }
        screenshot.capture("pdf_to_office_choose")
    }

    @Test
    fun pdfToOfficeWithSource() {
        screenshot.setContent {
            PdfToOfficeContent(
                state = PdfToOfficeUiState(
                    source = StagedFile(File("report.pdf"), "Quarterly report.pdf"),
                    pageCount = 12,
                    format = OfficeFormat.MARKDOWN,
                ),
                onAction = {},
                onBack = {},
            )
        }
        screenshot.capture("pdf_to_office_source")
    }

    @Test
    fun archivalImagesChooseFile() {
        screenshot.setContent {
            ArchivalImagesContent(state = ArchivalImagesUiState(), onAction = {}, onBack = {})
        }
        screenshot.capture("archival_images_choose")
    }

    @Test
    fun archivalImagesTiffWithSource() {
        screenshot.setContent {
            ArchivalImagesContent(
                state = ArchivalImagesUiState(
                    source = StagedFile(File("report.pdf"), "Quarterly report.pdf"),
                    pageCount = 12,
                    options = ArchivalOptions(format = ArchivalFormat.TIFF_G4),
                ),
                onAction = {},
                onBack = {},
            )
        }
        screenshot.capture("archival_images_tiff_source")
    }

    @Test
    fun flowToPdfChooseFile() {
        screenshot.setContent {
            FlowToPdfContent(state = FlowToPdfUiState(kind = FlowKind.EPUB), onAction = {}, onBack = {})
        }
        screenshot.capture("flow_to_pdf_choose")
    }

    @Test
    fun flowToPdfWebAddress() {
        screenshot.setContent {
            FlowToPdfContent(
                state = FlowToPdfUiState(kind = FlowKind.WEB, url = "https://example.org/article"),
                onAction = {},
                onBack = {},
            )
        }
        screenshot.capture("flow_to_pdf_web")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
