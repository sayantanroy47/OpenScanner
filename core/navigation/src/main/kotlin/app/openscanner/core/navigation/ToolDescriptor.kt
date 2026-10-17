// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.navigation

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey

/**
 * The groups the Tools hub files tools under (FR-LIB-009). The order here is the order the hub shows them in; a group
 * with no tools is not shown, so a group only appears once a tool that works in it exists.
 */
enum class ToolGroup {
    SCAN,
    ORGANIZE,
    OPTIMIZE,
    CONVERT,
    EDIT,
    SIGN,
    SECURE,
    AI,
}

/**
 * One tool the Tools hub lists (FR-LIB-009, ADR-0014 extension point `tool`).
 *
 * A feature adds a tool by contributing one of these with `@ContributesIntoSet(AppScope::class)`. The hub receives every
 * contribution through the graph's multibinding, so no tool is listed by hand and a new phase's tools appear without the
 * hub changing. A contribution is a promise that [routeFor] opens a screen that works: a tool that is not built yet is
 * not contributed.
 *
 * Titles and subtitles are string resources of the contributing module, so each module keeps its own words.
 */
interface ToolDescriptor {
    /** A stable id, stored in the Recent list. It is never reused for another tool. */
    val id: String

    val group: ToolGroup

    /** The tool's name, as a string resource of the module that contributes it. */
    val titleRes: Int

    /** One line that says what the tool does, as a string resource of the module that contributes it. */
    val subtitleRes: Int

    val icon: ImageVector

    /** Lower comes first within its group. */
    val order: Int get() = 0

    /** True for a tool the Recommended row offers. */
    val recommended: Boolean get() = false

    /** True when the tool works on a document, so the hub asks which document first and then calls [routeFor]. */
    val needsDocument: Boolean get() = false

    /**
     * The screen this tool opens.
     *
     * [documentId] is the document the person chose when [needsDocument] is true, and is ignored otherwise. Returns null
     * when the tool needs a document and none was given, so the caller opens nothing rather than a broken screen.
     */
    fun routeFor(documentId: String?): NavKey?
}
