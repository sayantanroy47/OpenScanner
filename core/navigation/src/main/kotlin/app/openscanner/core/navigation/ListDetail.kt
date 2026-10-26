// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.navigation

import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.navigation3.ListDetailSceneStrategy
import androidx.navigation3.runtime.NavKey

/*
 * List-detail on wide windows (FR-UX-008, FR-VWR-011).
 *
 * A list screen (Library, Settings) is the list pane of a scene and a detail (a document, a settings section) is its
 * detail pane. On a medium or expanded window the scene shows both side by side. On a compact window the scene has one
 * pane, so the navigation host draws the top entry alone exactly as it did before adaptive layouts: the stack, Back and
 * the transitions are the same on a phone.
 *
 * The metadata is attached to the entries, not to the screens, so a feature says which role it plays and never names
 * the scene library.
 */

/** The metadata that makes a screen the list pane of a list-detail scene. */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
fun listPaneMetadata(): Map<String, Any> = ListDetailSceneStrategy.listPane()

/** The metadata that makes a screen the detail pane of the list beneath it. */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
fun detailPaneMetadata(): Map<String, Any> = ListDetailSceneStrategy.detailPane()

/**
 * Keys that open beside their list on a wide window. Everything else takes the whole window. A Settings room (R.13) opens in the
 * detail pane beside the rooms' tiles, as a section did before.
 */
fun NavKey.isDetailRoute(): Boolean =
    this is DocumentRoute || this is SettingsSectionRoute || this is SettingsGroupRoute ||
        this is SettingsAdvancedRoute || this is SettingsNetworkRoute

/**
 * Opens [key] from a list. When a detail of the same kind is already on top of the stack, it is replaced rather than
 * stacked under the new one, so the list never grows a column of documents that Back has to walk through.
 */
fun AppNavigator.openDetail(key: NavKey) {
    val top = current
    if (top != null && top.isDetailRoute() && top::class == key::class) {
        replaceTop(key)
    } else {
        goTo(key)
    }
}

/**
 * The top-level destination the dock highlights for this stack.
 *
 * On a wide window a detail keeps its list's destination: `[Library, Document]` highlights Library, because the list is
 * still on screen beside the document. On a compact window only the top entry counts, as before.
 */
fun List<NavKey>.dockDestination(wide: Boolean): DockDestination? {
    DockDestination.forRoute(lastOrNull())?.let { return it }
    if (!wide) return null
    // On a wide window a screen opened from a stop (Find's timeline, a tool) keeps that stop highlighted, as a document does.
    lastOrNull()?.dockSubStop()?.let { return it }
    val listIndex = indexOfLast { DockDestination.forRoute(it) != null }
    if (listIndex < 0) return null
    val details = subList(listIndex + 1, size)
    if (details.isEmpty() || !details.all { it.isDetailRoute() }) return null
    return DockDestination.forRoute(this[listIndex])
}
