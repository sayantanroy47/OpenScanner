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

/** The password and permissions screen with a matching password typed (phase 3.5, screenshot tests, every theme variant). */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProtectScreenshotTest(private val variant: ThemeVariant) : PageToolScreenshotSetup() {
    private val screenshot = OsScreenshotRule(variant)

    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @Test
    fun passwordsMatchedWithPermissions() {
        val id = DocumentId("doc")
        val tools = FakePdfToolApi().apply {
            add(testDocument("doc", "Tax return"))
            inspectAnswer = { _, _ -> PdfOpenResult.Opened(testInfo(2)) }
        }
        val viewModel = ProtectViewModel(id, tools)
        viewModel.onAction(ProtectAction.SetUserPassword("open-sesame"))
        viewModel.onAction(ProtectAction.SetConfirmation("open-sesame"))
        viewModel.onAction(ProtectAction.SetPermission(PermissionSwitch.PRINT, allowed = false))
        screenshot.setContent {
            LocalViewModelFactoryProvider(
                TestViewModelFactory(assisted = mapOf(ProtectViewModel::class to { assistedFactoryOf(viewModel) })),
            ) {
                ProtectScreen(documentId = id, onBack = {}, onDone = {})
            }
        }
        screenshot.capture("pdf_protect_matched")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
