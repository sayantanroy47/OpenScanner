// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.navigation

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.model.Document

/**
 * A tool that can be applied to a document (ADR-0014, the `DocumentAction` extension point).
 *
 * A contribution says what it is (id, label, icon), when it applies to a document, and where it goes. The document screen, the
 * tools hub and any other entry point collect every contribution through Metro's `Set<DocumentAction>`, so none of them names a
 * tool, and a new tool is one class in its own module.
 *
 * The contract lives here rather than in `core:ui` because a destination is a [NavKey], and `core:ui` sits below navigation.
 */
interface DocumentAction {
    /** A stable identifier, such as `pdf.compress`. Never shown to the user. */
    val id: String

    /** Where the action sits in a list of actions; lower comes first. */
    val order: Int get() = 0

    /** The label's string resource, owned by the module that contributes the action. */
    val labelRes: Int

    /** The action's icon. */
    val icon: ImageVector

    /** Whether the action applies to [document] as it is now (for example, only to PDF documents). */
    fun isAvailable(document: Document): Boolean

    /** The screen the action opens for [document]. */
    fun destination(document: Document): NavKey
}
