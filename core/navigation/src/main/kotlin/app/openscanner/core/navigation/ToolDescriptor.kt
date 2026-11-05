// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.navigation

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.model.Document

/**
 * The groups the Tools screens file tools under (R.6, the T1 groups): the order is the order they show in. A group with no
 * visible tool is not shown, so a heading only appears once a tool that works in it exists.
 *
 * [SCAN] holds the capture modes, which the camera also offers; [START] the jobs that start from nothing; [PAGES] the tools that
 * change a document's pages or structure; [SHARE] the tools that send, shrink or change the format of a copy; [PROTECT] signing,
 * passwords and evidence; [RECORDS] the expense ledger, warranties, people and application kits.
 */
enum class ToolGroup {
    SCAN,
    START,
    PAGES,
    SHARE,
    PROTECT,
    RECORDS,
}

/**
 * One tool the Tools screens list (FR-LIB-009, ADR-0014 extension point `tool`).
 *
 * A feature adds a tool by contributing one of these with `@ContributesIntoSet(AppScope::class)`. The Tools screens receive every
 * contribution through the graph's multibinding, so no tool is listed by hand and a new phase's tools appear without the hub
 * changing. A contribution is a promise that [routeFor] opens a screen that works: a tool that is not built yet is not
 * contributed.
 *
 * Titles and subtitles are string resources of the contributing module, so each module keeps its own words.
 */
interface ToolDescriptor {
    /**
     * A stable id, stored in the Recent list. It is never reused for another tool. A merged tool keeps the id of the tool it
     * absorbed as an alias: the usage store maps the old id to the new one (see `ToolsCatalog.canonicalId`).
     */
    val id: String

    val group: ToolGroup

    /** The tool's name, as a string resource of the module that contributes it. */
    val titleRes: Int

    /** One line that says what the tool does, as a string resource of the module that contributes it. */
    val subtitleRes: Int

    val icon: ImageVector

    /** Lower comes first within its group. */
    val order: Int get() = 0

    /** True when the tool sits behind the group's "more" line rather than in its first six. */
    val folded: Boolean get() = false

    /**
     * The id of the tool this one lives inside, or null. An advanced tool is not listed in a group of its own: it is reached
     * through the tool it belongs to (for example, Expert compression under Make smaller) and through search.
     */
    val advancedOf: String? get() = null

    /** True when the tool works on a document, so the hub asks which document first and then calls [routeFor]. */
    val needsDocument: Boolean get() = false

    /**
     * True for a document tool that works on a PDF file but is still offered for a scan: chosen for a scan, it opens [PdfCopyRoute]
     * first, which makes a PDF copy and then opens the tool on it. Only read when [needsDocument] is true.
     */
    val needsPdf: Boolean get() = false

    /**
     * True for a document tool that means nothing on a scan (removing a password, adding a text layer a scan already has): the hub
     * offers only PDF documents for it. Read when [needsDocument] is true, and for a [takesOptionalDocument] tool too, which is then
     * opened on the document only when it is a PDF (PDF to pictures, Merge).
     */
    val pdfOnly: Boolean get() = false

    /**
     * True for a tool that opens on a document when one is given but also works without one (PDF to pictures, Merge). Such a tool
     * is opened with the document the person is looking at when it is started from that document's All tools sheet, so it does not
     * open an empty picker (A12c-404). A tool that is not started from a document ignores this.
     */
    val takesOptionalDocument: Boolean get() = false

    /**
     * Whether this document tool applies to [document] as it is now, for the tools that need more than the kind of file (A12c-405:
     * the check-evidence tool applies only to a document that has a record). The hub hides a tool that does not apply. Default true,
     * so a tool that needs only [needsPdf] or [pdfOnly] is unchanged. Only read when [needsDocument] is true.
     */
    fun appliesTo(document: Document): Boolean = true

    /**
     * The screen this tool opens.
     *
     * [documentId] is the document the person chose when [needsDocument] is true, and is ignored otherwise. Returns null
     * when the tool needs a document and none was given, so the caller opens nothing rather than a broken screen.
     */
    fun routeFor(documentId: String?): NavKey?
}
