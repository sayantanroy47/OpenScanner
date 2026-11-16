// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.TestViewModelFactory
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.core.ui.LocalViewModelFactoryProvider
import app.openscanner.engine.pdf.PdfImageInfo
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfReadResult
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The expert compression panel with one image changed and the size measured (phase 5.5, screenshot tests, every theme variant).
 * Written without a build: the baselines are not recorded here, the orchestrator's pass records them.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExpertCompressScreenshotTest(private val variant: ThemeVariant) : PageToolScreenshotSetup() {
    private val screenshot = OsScreenshotRule(variant)

    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @Test
    fun imageChangedAndSizeMeasured() {
        val id = DocumentId("doc")
        val tools = FakePdfToolApi().apply {
            add(testDocument("doc", "Scans", sizeBytes = 9_000_000L))
            inspectAnswer = { _, _ -> PdfOpenResult.Opened(testInfo(2)) }
            imagesAnswer = PdfReadResult.Read(
                listOf(
                    PdfImageInfo(
                        pageIndex = 0,
                        resourceName = "Im1",
                        objectNumber = 40,
                        pixelWidth = 2_400,
                        pixelHeight = 3_200,
                        bitsPerComponent = 8,
                        components = 3,
                        storedBytes = 1_500_000L,
                        displayWidthPt = 288f,
                        displayHeightPt = 384f,
                    ),
                ),
            )
            predictedBytes = 420_000L
        }
        val viewModel = ExpertCompressViewModel(id, tools)
        viewModel.onAction(ExpertCompressAction.SetImage(key = "0/Im1", targetDpi = 150, quality = 75))
        viewModel.onAction(ExpertCompressAction.Preview)
        screenshot.setContent {
            LocalViewModelFactoryProvider(
                TestViewModelFactory(assisted = mapOf(ExpertCompressViewModel::class to { assistedFactoryOf(viewModel) })),
            ) {
                ExpertCompressScreen(documentId = id, onBack = {}, onDone = {})
            }
        }
        screenshot.capture("pdf_expert_compress_changed")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
