// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.drive

import android.content.Context
import android.content.Intent
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.feature.sendto.api.UploadDestination
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import app.openscanner.feature.sendto.api.DestinationConnection

/**
 * What Google Docs and Google Sheets share (FR-SND-014): the Drive sign-in, and the upload of a body the destination makes from
 * the library and Drive converts to a Google file on arrival.
 *
 * Neither has a sign-in of its own. [isOffered], [connection], the connect, finish and disconnect steps are Drive's, so a person
 * who has connected Drive has connected these, and a build without a Drive client id offers neither.
 *
 * The queue's [UploadRequest.file] is the exported file the queue prepared, and it is not sent: the body comes from the document,
 * named by [UploadRequest.documentId]. Its name is the request's display name without the extension; the body's hash is the
 * `os_hash`, so a retry of the same text is recognised and not written twice (NFR-REL-003). A body is small, so there is no
 * resumable session to continue and [UploadRequest.resumeToken] is not used.
 */
abstract class GoogleConvertedDestination(
    private val drive: DriveDestination,
    protected val content: DocumentContent,
) : UploadDestination {
    /** The Google type Drive converts the body to, for example `application/vnd.google-apps.document`. */
    protected abstract val convertedMimeType: String

    /** The MIME type of the body that is sent, which Drive reads as the source of the conversion. */
    protected abstract val bodyMimeType: String

    /** The reason key for a document with nothing to make the Google file from. */
    protected abstract val noContentReason: String

    /** The body for [document], or null when the document has nothing this destination makes a file from. */
    protected abstract suspend fun bodyOf(id: DocumentId, document: Document): ByteArray?

    override fun isOffered(): Boolean = drive.isOffered()

    override suspend fun connection(): DestinationConnection = drive.connection()

    override fun connectIntent(context: Context): Intent? = drive.connectIntent(context)

    override suspend fun finishConnect(): Boolean = drive.finishConnect()

    override suspend fun disconnect() = drive.disconnect()

    override suspend fun upload(request: UploadRequest): UploadResult {
        if (!isOffered()) return UploadResult.Failed(DriveReasons.CLIENT_REFUSED)
        val documentId = request.documentId ?: return UploadResult.Failed(DriveReasons.DOCUMENT_MISSING)
        val id = DocumentId(documentId)
        val document = content.document(id) ?: return UploadResult.Failed(DriveReasons.DOCUMENT_MISSING)
        val body = bodyOf(id, document) ?: return UploadResult.Failed(noContentReason)
        return drive.store(
            DriveUpload(
                name = request.displayName.substringBeforeLast('.', request.displayName),
                subfolder = request.subfolder,
                contentHash = sha256Hex(body),
                media = Media.bytes(bodyMimeType, body),
                conflict = request.conflict,
                convertTo = convertedMimeType,
                onProgress = request.onProgress,
            ),
        )
    }
}
