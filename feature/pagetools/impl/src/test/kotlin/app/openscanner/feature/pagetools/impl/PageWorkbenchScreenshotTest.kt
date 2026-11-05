// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.core.testing.TestViewModelFactory
import app.openscanner.core.ui.LocalViewModelFactoryProvider
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The page workbench on its order tab and its stamps tab, over every theme variant (phase 5.1). The baselines are not recorded in this
 * pass; the orchestrator records them with the rest of the build.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PageWorkbenchScreenshotTest(private val variant: ThemeVariant) {
    private val screenshot = OsScreenshotRule(variant)

    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private fun workbench(tab: WorkbenchTab): PageWorkbenchViewModel {
        val api = FakePdfWorkbenchApi().apply {
            documents.value = listOf(testDocument("report", "Report"), testDocument("letter", "Letter"))
        }
        val viewModel = PageWorkbenchViewModel(api, NoPageThumbnails, FakePdfLibrary())
        viewModel.onAction(PageWorkbenchAction.Start(DocumentId("report"), null))
        viewModel.onAction(PageWorkbenchAction.SetTab(tab))
        return viewModel
    }

    @Test
    fun gridWithOrderTab() {
        val viewModel = workbench(WorkbenchTab.ORDER)
        screenshot.setContent {
            LocalViewModelFactoryProvider(TestViewModelFactory(PageWorkbenchViewModel::class to { viewModel })) {
                PageWorkbenchScreen(initialDocumentId = null, initialTab = null, onBack = {}, onOpenDocument = {})
            }
        }
        screenshot.capture("pdf_workbench_order")
    }

    @Test
    fun stampsTab() {
        val viewModel = workbench(WorkbenchTab.STAMPS)
        screenshot.setContent {
            LocalViewModelFactoryProvider(TestViewModelFactory(PageWorkbenchViewModel::class to { viewModel })) {
                PageWorkbenchScreen(initialDocumentId = null, initialTab = null, onBack = {}, onOpenDocument = {})
            }
        }
        screenshot.capture("pdf_workbench_stamps")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
