// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.drive

import android.content.Context
import androidx.compose.ui.graphics.vector.ImageVector
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.UploadDestination
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/**
 * The recognised text of a document as a Google Doc (FR-SND-014), in the Drive sign-in.
 *
 * The Doc has the document's title, then a heading for each page that has text and the page's paragraphs (see [GoogleDocBody]).
 * A document with no recognised text is not sent: the upload fails with [DriveReasons.DOCS_NO_TEXT].
 */
@ContributesIntoSet(AppScope::class, binding<UploadDestination>())
@SingleIn(AppScope::class)
class GoogleDocsDestination internal constructor(
    drive: DriveDestination,
    content: DocumentContent,
    private val pageHeading: (Int) -> String,
) : GoogleConvertedDestination(drive, content) {
    @Inject
    constructor(context: Context, drive: DriveDestination, content: DocumentContent) : this(
        drive = drive,
        content = content,
        pageHeading = { number -> context.getString(R.string.os_destinations_drive_google_docs_page_heading, number) },
    )

    override val id: String = DestinationIds.GOOGLE_DOCS

    override val order: Int = ORDER

    override val icon: ImageVector get() = OsIcons.Share

    override fun label(context: Context): String = context.getString(R.string.os_destinations_drive_google_docs_label)

    override val convertedMimeType: String = DOC_MIME

    override val bodyMimeType: String = "text/html"

    override val noContentReason: String = DriveReasons.DOCS_NO_TEXT

    override suspend fun bodyOf(id: DocumentId, document: Document): ByteArray? {
        val pages = content.pageTexts(id).mapIndexedNotNull { index, text ->
            text.takeIf { it.isNotBlank() }?.let { index + 1 to it }
        }
        if (pages.isEmpty()) return null
        return GoogleDocBody.html(document.title, pages, pageHeading).toByteArray(Charsets.UTF_8)
    }

    private companion object {
        const val ORDER = 31
        const val DOC_MIME = "application/vnd.google-apps.document"
    }
}
