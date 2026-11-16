// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.TestViewModelFactory
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.core.ui.LocalViewModelFactoryProvider
import app.openscanner.engine.pdf.PdfOpenResult
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The page organizer with a three-page document, every theme variant (phase 3.5, screenshot tests). Baselines are not recorded in the
 * phase build; the orchestrator records them.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PageOrganizeScreenshotTest(private val variant: ThemeVariant) : PageToolScreenshotSetup() {
    private val screenshot = OsScreenshotRule(variant)

    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @Test
    fun readyWithThreePages() {
        val id = DocumentId("doc")
        val tools = FakePdfToolApi().apply {
            add(testDocument("doc", "Contract"))
            inspectAnswer = { _, _ -> PdfOpenResult.Opened(testInfo(3)) }
        }
        val viewModel =
            PageOrganizeViewModel(
                id,
                androidx.lifecycle.SavedStateHandle(),
                tools,
                FakeSignaturePlacements(),
                NoPageThumbnails,
                FakePdfLibrary(),
            )
        screenshot.setContent {
            LocalViewModelFactoryProvider(
                TestViewModelFactory(assisted = mapOf(PageOrganizeViewModel::class to { assistedFactoryOf(viewModel) })),
            ) {
                PageOrganizeScreen(documentId = id, onBack = {})
            }
        }
        screenshot.capture("pdf_organize_ready")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
