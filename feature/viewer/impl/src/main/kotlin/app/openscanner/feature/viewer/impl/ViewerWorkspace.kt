// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.layout.OsWindowClass
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.adaptive.LocalOsWindowSize
import app.openscanner.core.ui.viewer.ViewerPageOverlay
import app.openscanner.feature.viewer.impl.R as ViewerR

/**
 * The viewer's workspace (FR-VWR-011): the open PDFs as tabs, and, on an expanded window, a second document beside the first.
 *
 * A PDF opened from the library becomes a tab and comes to the front. The partner is chosen from the tab strip with "Side by side";
 * on a compact or medium window the partner is kept but not shown, so the window stays one pane.
 */
@Composable
fun ViewerWorkspaceScreen(
    documentId: DocumentId,
    tabs: ViewerTabs,
    library: ViewerLibrary,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** The page tools of phase 3.5 for the viewer's overflow menu. Null shows none. */
    toolMenu: ViewerToolMenu? = null,
    /** The page layers features contributed (M3 3.4), drawn over each document's pages. */
    overlays: List<ViewerPageOverlay> = emptyList(),
    /** Opens the screen a page tool goes to. */
    onOpenTool: (NavKey) -> Unit = {},
    /** The viewer for one open document. The app draws the viewer for it; a test may draw any content in its place. */
    pane: (@Composable (DocumentId, Modifier, () -> Unit) -> Unit)? = null,
) {
    LaunchedEffect(documentId) { tabs.open(documentId) }
    val state by tabs.state.collectAsStateWithLifecycle()
    val wide = LocalOsWindowSize.current.width == OsWindowClass.EXPANDED
    val paneContent: @Composable (DocumentId, Modifier, () -> Unit) -> Unit = pane ?: { id, paneModifier, paneBack ->
        PdfViewerScreen(
            source = ViewerSource.Library(id),
            onBack = paneBack,
            modifier = paneModifier,
            overlays = overlays,
            toolMenu = toolMenu,
            onOpenTool = onOpenTool,
        )
    }
    WorkspaceLayout(
        state = state,
        wide = wide,
        titleOf = { id -> titleOf(library, id) },
        onSelect = { tabs.select(it) },
        onClose = { id ->
            if (state.tabs.size <= 1) onBack() else tabs.close(id)
        },
        onPartner = { tabs.setPartner(it) },
        pane = paneContent,
        onBack = onBack,
        modifier = modifier,
    )
}

/**
 * The workspace given its tabs and the pane to draw for each open document. [pane] receives the document, a modifier that gives it
 * its share of the window, and the back action for that pane. The screen passes the viewer; a screenshot test passes plain panes.
 */
@Composable
fun WorkspaceLayout(
    state: ViewerTabsState,
    wide: Boolean,
    titleOf: @Composable (DocumentId) -> String,
    onSelect: (DocumentId) -> Unit,
    onClose: (DocumentId) -> Unit,
    onPartner: (DocumentId?) -> Unit,
    pane: @Composable (DocumentId, Modifier, () -> Unit) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val panes = state.panes(wide)
    // The tab strip clears the status bar; the padding is consumed here, so the viewer under it does not add the bar again.
    Column(
        modifier = modifier.fillMaxSize().background(OsTheme.colors.background)
            .then(if (state.tabs.size > 1) Modifier.statusBarsPadding() else Modifier),
    ) {
        if (state.tabs.size > 1) {
            TabStrip(
                state = state,
                wide = wide,
                titleOf = titleOf,
                onSelect = onSelect,
                onClose = onClose,
                onPartner = onPartner,
            )
        }
        val shown = panes.ifEmpty { listOfNotNull(state.active) }
        Row(modifier = Modifier.fillMaxWidth().fillMaxHeight()) {
            for (id in shown) {
                // The partner pane leaves the view when it goes back; the document in front leaves the viewer.
                val isPartner = wide && id == state.partner && id != state.active
                pane(id, Modifier.weight(1f).fillMaxHeight()) { if (isPartner) onPartner(null) else onBack() }
            }
        }
    }
}

@Composable
private fun TabStrip(
    state: ViewerTabsState,
    wide: Boolean,
    titleOf: @Composable (DocumentId) -> String,
    onSelect: (DocumentId) -> Unit,
    onClose: (DocumentId) -> Unit,
    onPartner: (DocumentId?) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = STRIP_GUTTER, vertical = STRIP_TOP),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (id in state.tabs) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OsChip(
                    text = titleOf(id).ifBlank { stringResource(ViewerR.string.os_feature_viewer_impl_pro_workspace_tabs) },
                    selected = id == state.active,
                    onClick = { onSelect(id) },
                )
                OsIconButton(
                    icon = OsIcons.Close,
                    contentDescription = stringResource(ViewerR.string.os_feature_viewer_impl_pro_workspace_close_tab),
                    onClick = { onClose(id) },
                    size = CLOSE_SIZE,
                )
            }
        }
        if (wide && state.tabs.size > 1) {
            OsChip(
                text = stringResource(
                    if (state.partner == null) {
                        ViewerR.string.os_feature_viewer_impl_pro_workspace_side_by_side
                    } else {
                        ViewerR.string.os_feature_viewer_impl_pro_workspace_single
                    },
                ),
                selected = state.partner != null,
                onClick = {
                    onPartner(
                        if (state.partner == null) {
                            state.tabs.firstOrNull { it != state.active }
                        } else {
                            null
                        },
                    )
                },
            )
        }
    }
}

/** The document's title for its tab. Empty until the library has read it. */
@Composable
private fun titleOf(library: ViewerLibrary, id: DocumentId): String {
    val title by produceState(initialValue = "", id) { value = library.title(id).orEmpty() }
    return title
}

private val STRIP_GUTTER = 16.dp
private val STRIP_TOP = 8.dp
private val CLOSE_SIZE = 40.dp
