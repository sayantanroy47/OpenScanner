// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/**
 * All tools, in the six groups of the Tools screens (R.6). Opened from a document's "Do more" sheet, which passes its id so that
 * the tools that need a document are opened on it, and from the Tools stop with no document.
 *
 * [openToolId] is a tool Find named (R.6 fix): the screen opens it at once, so a tool that needs a document asks which document
 * first, from the same chooser the Tools stop shows, instead of opening empty.
 */
@Serializable
data class AllToolsRoute(val documentId: String? = null, val openToolId: String? = null) : NavKey

/**
 * The step before a PDF tool on a scan (critique 2026-10-26, P0): a scan has pages, not a PDF file, so a tool that needs the file
 * asks "Make a PDF copy?", makes the copy beside the scan, and then opens on the copy. The scan itself is never changed.
 *
 * Exactly one of [actionId] (a `DocumentAction` from a "Do more" sheet) and [toolId] (a `ToolDescriptor` from the Tools screens)
 * names the tool to open afterwards.
 */
@Serializable
data class PdfCopyRoute(val documentId: String, val actionId: String? = null, val toolId: String? = null) : NavKey
