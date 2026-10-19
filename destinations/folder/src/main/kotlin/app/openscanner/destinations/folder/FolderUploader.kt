// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.folder

import app.openscanner.feature.sendto.api.ConflictPolicy
import app.openscanner.feature.sendto.api.ReasonKeys
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import java.io.File
import java.io.IOException

/**
 * Writes one finished file into the chosen folder, and proves it arrived (FR-SND-003, FR-SND-008, NFR-REL-003).
 *
 * The rules:
 *
 * - **Idempotent by content.** A file in the folder with the same name, the same size *and* the same SHA-256 is this send: a
 *   retry after the app died between writing the file and recording it returns that file and writes nothing. Name and size
 *   alone are not enough, because a document edited to the same size under the same name is a different file. This check comes
 *   before the conflict policy, so a retry is never a conflict whatever the policy says (D5).
 * - **Verified before it counts.** After the write, the size the provider reports must equal the file's, or the new file is
 *   removed and the attempt is retried. Inbox mode relies on this: a local copy is only ever removed after this check passes.
 * - **A name that is taken follows the policy** ([UploadRequest.conflict], a destination profile's choice):
 *   - [ConflictPolicy.KEEP_BOTH] writes the file beside the other one under a free name, and nothing is overwritten. The default.
 *   - [ConflictPolicy.REPLACE] overwrites the file that has the name, and verifies the size as for a new file.
 *   - [ConflictPolicy.SKIP] leaves the file that has the name alone and reports the send as stored, with that file's id.
 * - **A subfolder is created on demand.** [UploadRequest.subfolder] names folders under the chosen one, each created when it is
 *   not there yet and reused when it is.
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
        return try {
            val store = folderFor(storeFor(uri), request.subfolder) ?: return UploadResult.Retry(REASON_WRITE_FAILED)
            val size = request.file.length()
            val sameName = store.childrenNamed(request.displayName)
            sameName
                .firstOrNull { it.size == size && store.hashOf(it.id) == request.contentHash }
                ?.let { return UploadResult.Stored(remoteId = it.id, remoteSize = it.size) }

            when (request.conflict) {
                ConflictPolicy.SKIP -> sameName.firstOrNull()?.let { return UploadResult.Stored(remoteId = it.id, remoteSize = it.size) }
                ConflictPolicy.REPLACE -> sameName.firstOrNull()?.let { return replace(store, it.id, request.file) }
                ConflictPolicy.KEEP_BOTH -> Unit
            }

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

    /** Writes [file] over the file [id] and checks the size the provider then reports, as for a new file. */
    private fun replace(store: FolderStore, id: String, file: File): UploadResult {
        val size = file.length()
        if (!store.overwrite(id) { output -> file.inputStream().use { input -> input.copyTo(output) } }) {
            return UploadResult.Retry(REASON_WRITE_FAILED)
        }
        val written = store.sizeOf(id)
        if (written != size) return UploadResult.Retry(REASON_VERIFY_FAILED)
        return UploadResult.Stored(remoteId = id, remoteSize = written)
    }

    /** The folder [subfolder] names under [root], created where it is missing; null when the provider refuses to make one. */
    private fun folderFor(root: FolderStore, subfolder: String?): FolderStore? {
        var store = root
        val segments = subfolder.orEmpty().split('/').map { it.trim() }.filter { it.isNotEmpty() }
        for (segment in segments) {
            store = store.directory(segment) ?: return null
        }
        return store
    }

    companion object {
        const val REASON_NO_FOLDER = ReasonKeys.FOLDER_NOT_CHOSEN
        const val REASON_PERMISSION_LOST = ReasonKeys.FOLDER_PERMISSION_LOST
        const val REASON_WRITE_FAILED = ReasonKeys.FOLDER_WRITE_FAILED
        const val REASON_VERIFY_FAILED = ReasonKeys.FOLDER_VERIFY_FAILED
    }
}
