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

/** The remove-password screen for an opened encrypted document (phase 3.5, screenshot tests, every theme variant). */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UnlockScreenshotTest(private val variant: ThemeVariant) : PageToolScreenshotSetup() {
    private val screenshot = OsScreenshotRule(variant)

    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @Test
    fun encryptedDocumentOpened() {
        val id = DocumentId("doc")
        val tools = FakePdfToolApi().apply {
            add(testDocument("doc", "Locked form"))
            inspectAnswer = { _, _ -> PdfOpenResult.Opened(testInfo(2, encrypted = true)) }
        }
        val viewModel = UnlockViewModel(id, tools)
        screenshot.setContent {
            LocalViewModelFactoryProvider(
                TestViewModelFactory(assisted = mapOf(UnlockViewModel::class to { assistedFactoryOf(viewModel) })),
            ) {
                UnlockScreen(documentId = id, onBack = {}, onDone = {})
            }
        }
        screenshot.capture("pdf_unlock_encrypted")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
