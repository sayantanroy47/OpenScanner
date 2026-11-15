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

/** The merge screen with two library documents in it, one of them locked (phase 3.5, screenshot tests, every theme variant). */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MergeScreenshotTest(private val variant: ThemeVariant) : PageToolScreenshotSetup() {
    private val screenshot = OsScreenshotRule(variant)

    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @Test
    fun twoDocumentsOneLocked() {
        val tools = FakePdfToolApi().apply {
            add(testDocument("a", "Invoice March"))
            add(testDocument("b", "Receipts 2026"))
            inspectAnswer = { id, _ -> if (id == DocumentId("b")) PdfOpenResult.PasswordRequired else PdfOpenResult.Opened(testInfo(4)) }
        }
        val viewModel = MergeViewModel(androidx.lifecycle.SavedStateHandle(), tools, FakePdfLibrary())
        viewModel.onAction(MergeAction.Add(DocumentId("a")))
        viewModel.onAction(MergeAction.Add(DocumentId("b")))
        screenshot.setContent {
            LocalViewModelFactoryProvider(TestViewModelFactory(MergeViewModel::class to { viewModel })) {
                MergeScreen(initialDocumentId = null, onBack = {}, onDone = {})
            }
        }
        screenshot.capture("pdf_merge_two_documents")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
