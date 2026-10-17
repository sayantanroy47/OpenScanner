// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.folder

import app.openscanner.feature.sendto.api.ReasonKeys
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import java.io.IOException

/**
 * Writes one finished file into the chosen folder, and proves it arrived (FR-SND-003, NFR-REL-003).
 *
 * The rules:
 *
 * - **Idempotent by content.** A file in the folder with the same name, the same size *and* the same SHA-256 is this send: a
 *   retry after the app died between writing the file and recording it returns that file and writes nothing. Name and size
 *   alone are not enough, because a document edited to the same size under the same name is a different file.
 * - **Verified before it counts.** After the write, the size the provider reports must equal the file's, or the new file is
 *   removed and the attempt is retried. Inbox mode relies on this: a local copy is only ever removed after this check passes.
 * - **A changed document is a new file.** A different hash under an existing name is written as a new file; the provider keeps
 *   the old one and renames the new one. Nothing in the folder is overwritten or deleted.
 *
 * @param folderUri the tree URI the person chose, or null when no folder has been chosen yet.
 * @param storeFor opens the store for that URI. The app passes [SafFolderStore]; tests pass an in-memory store.
 */
class FolderUploader(
    private val folderUri: suspend () -> String?,
    private val storeFor: (String) -> FolderStore,
) {
    suspend fun upload(request: UploadRequest): UploadResult {
        val uri = folderUri() ?: return UploadResult.Failed(REASON_NO_FOLDER)
        val store = storeFor(uri)
        return try {
            val size = request.file.length()
            store.childrenNamed(request.displayName)
                .firstOrNull { it.size == size && store.hashOf(it.id) == request.contentHash }
                ?.let { return UploadResult.Stored(remoteId = it.id, remoteSize = it.size) }

            val created = store.create(request.displayName, request.mimeType) { output ->
                request.file.inputStream().use { input -> input.copyTo(output) }
            } ?: return UploadResult.Retry(REASON_WRITE_FAILED)

            val written = store.sizeOf(created.id)
            if (written != size) {
                store.delete(created.id)
                return UploadResult.Retry(REASON_VERIFY_FAILED)
            }
            UploadResult.Stored(remoteId = created.id, remoteSize = written)
        } catch (permission: SecurityException) {
            // The grant on the folder was revoked, or never given: the person has to choose the folder again.
            UploadResult.Failed(REASON_PERMISSION_LOST)
        } catch (io: IOException) {
            UploadResult.Retry(REASON_WRITE_FAILED)
        }
    }

    companion object {
        const val REASON_NO_FOLDER = ReasonKeys.FOLDER_NOT_CHOSEN
        const val REASON_PERMISSION_LOST = ReasonKeys.FOLDER_PERMISSION_LOST
        const val REASON_WRITE_FAILED = ReasonKeys.FOLDER_WRITE_FAILED
        const val REASON_VERIFY_FAILED = ReasonKeys.FOLDER_VERIFY_FAILED
    }
}
