// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.core.ui.adaptive.LocalOsWindowSize
import app.openscanner.core.ui.adaptive.OsWindowSize
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Two documents side by side on an expanded window, and one on a compact window, drawn through [ViewerWorkspaceScreen] with the
 * real viewer ([PdfViewerContent]) as each pane (FR-VWR-011). Written, not run; baselines are not recorded.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerWorkspaceScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private val contract = DocumentId("contract")
    private val invoice = DocumentId("invoice")
    private val library = FixtureLibrary(mapOf(contract to "Contract", invoice to "Invoice 2026-01"))
    private val states = mapOf(contract to fixtureViewer("Contract"), invoice to fixtureViewer("Invoice 2026-01"))

    private fun workspace(windowWidthDp: Float, partner: Boolean) {
        val tabs = ViewerTabs()
        tabs.open(contract)
        tabs.open(invoice)
        if (partner) tabs.setPartner(contract)
        screenshot.setContent {
            CompositionLocalProvider(
                LocalOsWindowSize provides OsWindowSize(widthDp = windowWidthDp, heightDp = WINDOW_HEIGHT_DP),
            ) {
                Box(Modifier.fillMaxSize().background(OsTheme.colors.background)) {
                    ViewerWorkspaceScreen(
                        documentId = invoice,
                        tabs = tabs,
                        library = library,
                        onBack = {},
                        pane = { id, paneModifier, _ ->
                            PdfViewerContent(
                                state = checkNotNull(states[id]),
                                images = emptyMap(),
                                onAction = {},
                                onBack = {},
                                onOpenExternal = {},
                                modifier = paneModifier,
                            )
                        },
                    )
                }
            }
        }
    }

    @Test
    fun two_documents_side_by_side_on_an_expanded_window() {
        workspace(windowWidthDp = EXPANDED_WIDTH_DP, partner = true)
        screenshot.capture("viewer_workspace_side_by_side")
    }

    @Test
    fun one_document_on_a_compact_window_while_the_partner_waits() {
        workspace(windowWidthDp = COMPACT_WIDTH_DP, partner = true)
        screenshot.capture("viewer_workspace_compact")
    }

    companion object {
        /** Robolectric needs a public static method that lists the variants; each one runs the whole class. */
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all

        private const val EXPANDED_WIDTH_DP = 1280f
        private const val COMPACT_WIDTH_DP = 360f
        private const val WINDOW_HEIGHT_DP = 800f
    }
}
