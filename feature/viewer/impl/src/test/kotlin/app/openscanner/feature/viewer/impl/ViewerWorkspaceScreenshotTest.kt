// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The viewer's workspace (FR-VWR-011): two documents side by side on a wide window, with their tab strip, and one document on a
 * compact window. The panes are plain pages here; the viewer itself is drawn by [PdfViewerScreenshotTest].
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

    private val quarterly = DocumentId("quarterly")
    private val invoice = DocumentId("invoice")

    @Composable
    private fun titleOf(id: DocumentId): String = if (id == quarterly) "Quarterly report" else "Invoice 2026-01"

    @Composable
    private fun PlainPane(id: DocumentId, modifier: Modifier) {
        Box(modifier = modifier.background(OsTheme.colors.surface).padding(16.dp)) {
            Column {
                Text(text = titleOf(id), color = OsTheme.colors.ink)
                Text(text = "Page 1 of 3", color = OsTheme.colors.inkMuted)
            }
        }
    }

    private fun content(state: ViewerTabsState, wide: Boolean) {
        screenshot.setContent {
            Box(Modifier.fillMaxSize().background(OsTheme.colors.background)) {
                WorkspaceLayout(
                    state = state,
                    wide = wide,
                    titleOf = { id -> titleOf(id) },
                    onSelect = {},
                    onClose = {},
                    onPartner = {},
                    pane = { id, modifier, _ -> PlainPane(id, modifier) },
                    onBack = {},
                )
            }
        }
    }

    @Test
    fun two_documents_side_by_side_on_a_wide_window() {
        content(
            ViewerTabsState(tabs = listOf(quarterly, invoice), active = invoice, partner = quarterly),
            wide = true,
        )
        screenshot.capture("viewer_workspace_side_by_side")
    }

    @Test
    fun one_document_on_a_compact_window_keeps_the_partner_for_later() {
        content(
            ViewerTabsState(tabs = listOf(quarterly, invoice), active = invoice, partner = quarterly),
            wide = false,
        )
        screenshot.capture("viewer_workspace_compact")
    }
}
