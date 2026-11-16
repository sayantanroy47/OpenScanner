// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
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
    /** The page a search hit is on, for the document's own tab to open on (ViewerRoute.page); null when not from a search. */
    startPage: Int? = null,
    /** The words of that search, for the document's own tab to mark (ViewerRoute.query). */
    startQuery: String? = null,
    /** The viewer for one open document. The app draws the viewer for it; a test may draw any content in its place. */
    pane: (@Composable (DocumentId, Modifier, () -> Unit) -> Unit)? = null,
) {
    LaunchedEffect(documentId) { tabs.open(documentId) }
    val state by tabs.state.collectAsStateWithLifecycle()
    val wide = LocalOsWindowSize.current.width == OsWindowClass.EXPANDED
    // Each tab's viewer keeps its ViewModel in the tab's own store, so a closed tab clears its ViewModel and the document it has open.
    // A test that draws its own panes has no use for the stores.
    val stores: ViewerTabStores? = if (pane == null) viewModel<ViewerTabStores>() else null
    LaunchedEffect(state.tabs) { stores?.retain(state.tabs) }
    val paneContent: @Composable (DocumentId, Modifier, () -> Unit) -> Unit = pane ?: { id, paneModifier, paneBack ->
        val owner = stores?.let { kept -> remember(kept, id) { kept.ownerOf(id) } }
        val screen: @Composable () -> Unit = {
            PdfViewerScreen(
                source = ViewerSource.Library(id),
                onBack = paneBack,
                modifier = paneModifier,
                overlays = overlays,
                toolMenu = toolMenu,
                onOpenTool = onOpenTool,
                // Only the tab the search hit was opened for opens on its page.
                startPage = if (id == documentId) startPage else null,
                startQuery = if (id == documentId) startQuery else null,
            )
        }
        // Without a store of its own (a test's panes) the viewer uses whatever owner is already in scope.
        if (owner != null) CompositionLocalProvider(LocalViewModelStoreOwner provides owner, content = screen) else screen()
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
 * The ViewModel stores of the viewer's tabs: one store for each open document, which holds that document's viewer ViewModel. Clearing a
 * store clears the ViewModel, whose close releases the document. The stores belong to the workspace's own ViewModel, so they survive a
 * rotation, and every store is cleared when the workspace leaves the screen.
 */
internal class ViewerTabStores : ViewModel() {
    private val owners = HashMap<DocumentId, ViewModelStoreOwner>()

    /** The store of tab [id], made the first time the tab is drawn and kept while the tab is open. */
    fun ownerOf(id: DocumentId): ViewModelStoreOwner = owners.getOrPut(id) { TabStore() }

    /** Clears the stores of the tabs that are no longer open, so their viewers are closed. */
    fun retain(open: Collection<DocumentId>) {
        val keep = open.toSet()
        owners.keys.filter { it !in keep }.forEach { id -> owners.remove(id)?.let { it.viewModelStore.clear() } }
    }

    override fun onCleared() {
        owners.values.forEach { it.viewModelStore.clear() }
        owners.clear()
    }

    private class TabStore : ViewModelStoreOwner {
        override val viewModelStore: ViewModelStore = ViewModelStore()
    }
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
    // The tab strip clears the status bar. Compose does not consume an inset for the children of a padding modifier, so the bar is consumed
    // here as well: the pane under the strip (its own systemBarsPadding) does not pad for the bar a second time (R07c-019).
    Column(
        modifier = modifier.fillMaxSize().background(OsTheme.colors.background)
            .then(
                if (state.tabs.size > 1) Modifier.statusBarsPadding().consumeWindowInsets(WindowInsets.statusBars) else Modifier,
            ),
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
            // Keyed by document, so closing a tab does not hand its title and button state to the tab after it.
            key(id) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val title = titleOf(id).ifBlank { stringResource(ViewerR.string.os_feature_viewer_impl_pro_workspace_tabs) }
                    val closeLabel = stringResource(ViewerR.string.os_feature_viewer_impl_pro_workspace_close_tab)
                    TabChip(
                        text = title,
                        selected = id == state.active,
                        onClick = { onSelect(id) },
                    )
                    OsIconButton(
                        icon = OsIcons.Close,
                        contentDescription = tabCloseLabel(title, closeLabel),
                        onClick = { onClose(id) },
                        size = CLOSE_SIZE,
                    )
                }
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

/**
 * The label of a tab's close button: the tab's own name first, then what the button does, so TalkBack says which tab it closes and not
 * "Close tab" for every one of them (A7d-022).
 */
internal fun tabCloseLabel(title: String, closeLabel: String): String = "$title, $closeLabel"

/**
 * A tab's pill (R.fixB2): the look of [OsChip], with its title on one line that ends in an ellipsis past [TAB_MAX_WIDTH], so the start
 * of a long title stays readable. OsChip has no line limit, so a long title did not end in one.
 */
@Composable
private fun TabChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val colors = OsTheme.colors
    val pill = RoundedCornerShape(percent = 50)
    Box(
        modifier = Modifier
            .defaultMinSize(minHeight = TAB_TOUCH_HEIGHT)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { this.selected = selected },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = TAB_MAX_WIDTH)
                .defaultMinSize(minHeight = TAB_PILL_HEIGHT)
                .then(
                    if (selected) {
                        // Raised paper, the same lift the chip gives its chosen pill.
                        Modifier
                            .shadow(1.dp, pill)
                            .clip(pill)
                            .background(colors.paper)
                            .border(1.dp, colors.inkFaint, pill)
                    } else {
                        Modifier
                            .clip(pill)
                            .background(colors.field)
                    },
                )
                .padding(horizontal = 14.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                color = if (selected) colors.ink else colors.inkMuted,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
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
// The close control is a touch target of its own, so it keeps the 48 dp minimum the tab's pill does not give it.
private val CLOSE_SIZE = 48.dp

/** A tab's pill is at most this wide, padding included; a longer title ends in an ellipsis (R.fixB2). */
private val TAB_MAX_WIDTH = 200.dp

/** The tab's touch target and the pill drawn inside it: the same 48 dp and 40 dp as [OsChip]. */
private val TAB_TOUCH_HEIGHT = 48.dp
private val TAB_PILL_HEIGHT = 40.dp
