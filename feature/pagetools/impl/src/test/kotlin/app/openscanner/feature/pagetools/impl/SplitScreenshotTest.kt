// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.core.testing.TestViewModelFactory
import app.openscanner.core.ui.LocalViewModelFactoryProvider
import app.openscanner.engine.pdf.PdfOpenResult
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The split screen with a page-range choice and its part count showing (phase 3.5, screenshot tests, every theme variant). */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SplitScreenshotTest(private val variant: ThemeVariant) : PageToolScreenshotSetup() {
    private val screenshot = OsScreenshotRule(variant)

    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @Test
    fun rangesWithPartCount() {
        val id = DocumentId("doc")
        val tools = FakePdfToolApi().apply {
            add(testDocument("doc", "Report"))
            inspectAnswer = { _, _ -> PdfOpenResult.Opened(testInfo(5)) }
        }
        val viewModel = SplitViewModel(id, tools, NoPageThumbnails)
        viewModel.onAction(SplitAction.SetRanges("1-2, 4"))
        screenshot.setContent {
            LocalViewModelFactoryProvider(
                TestViewModelFactory(assisted = mapOf(SplitViewModel::class to { assistedFactoryOf(viewModel) })),
            ) {
                SplitScreen(documentId = id, onBack = {}, onDone = {})
            }
        }
        screenshot.capture("pdf_split_ranges")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
