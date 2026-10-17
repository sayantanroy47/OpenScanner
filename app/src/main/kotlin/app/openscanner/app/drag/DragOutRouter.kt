// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.drag

import android.net.Uri
import app.openscanner.core.ui.DragOutSource
import java.io.File

/** What a dragged item will be called and what kind of file it is, known without making the file. */
data class DragDescription(
    val displayName: String,
    val mimeType: String,
    /** The size in bytes, or null when it is not known until the file is made (a scan's export). */
    val sizeBytes: Long?,
)

/** A file made for a drag: where it is, and how the receiving app should name it. */
data class DragFile(
    val file: File,
    val mimeType: String,
    val displayName: String,
)

/**
 * Describes and makes what a drag carries (FR-UX-014). The app implements it over the library: a PDF document is its own PDF, a scan
 * is exported through the same exporter Share uses, and a page is its original picture.
 */
interface DragExports {
    /** The name, type and size of [item], without making it. Null when the item no longer exists. */
    suspend fun describe(item: DragItem): DragDescription?

    /** Makes the file for [item], when the receiving app opens it. Null when the item no longer exists. */
    suspend fun produce(item: DragItem): DragFile?
}

/**
 * Turns an address the receiving app asked for into what it may read. The token must have been issued for exactly the item the address
 * names, and must not have expired. Only then does the router touch the library, so an unknown or stale address never causes an export.
 */
class DragOutRouter(
    private val grants: DragGrants,
    private val exports: DragExports,
) {
    /** The description of the item at [segments], or null when the address is not granted. */
    suspend fun describe(segments: List<String>): DragDescription? = granted(segments)?.let { exports.describe(it) }

    /** The file for the item at [segments], or null when the address is not granted. The export happens here, and only here. */
    suspend fun produce(segments: List<String>): DragFile? = granted(segments)?.let { exports.produce(it) }

    private fun granted(segments: List<String>): DragItem? {
        val parsed = DragOutPaths.parse(segments) ?: return null
        return parsed.item.takeIf { grants.redeem(parsed.token, it) }
    }
}

/**
 * The app's [DragOutSource]: builds the content URI a drag carries, with a token issued for that drag. The token is minted when the drag
 * starts, so a document that has gone draws no drag and an address is never issued in advance.
 */
class AppDragOutSource(
    private val grants: DragGrants,
    private val authority: String,
) : DragOutSource {
    override fun documentUri(documentId: String): Uri = uriFor(DragItem.Document(documentId))

    override fun pageUri(documentId: String, pageId: String): Uri = uriFor(DragItem.Page(documentId, pageId))

    private fun uriFor(item: DragItem): Uri {
        val token = grants.issue(item)
        return Uri.Builder()
            .scheme("content")
            .authority(authority)
            .apply { DragOutPaths.pathOf(item, token).forEach { appendPath(it) } }
            .build()
    }
}
