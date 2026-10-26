// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.folder

import app.openscanner.feature.sendto.api.ConflictPolicy
import app.openscanner.feature.sendto.api.ReasonKeys
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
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
 * - **Verified before it counts.** After the write, the size the provider reports must equal the file's; a provider that reports no
 *   size is checked by reading the bytes back instead. A new file that fails the check is removed and the attempt is retried. Inbox
 *   mode relies on this: a local copy is only ever removed after this check passes.
 * - **A name that is taken follows the policy** ([UploadRequest.conflict], a destination profile's choice):
 *   - [ConflictPolicy.KEEP_BOTH] writes the file beside the other one under a free name, and nothing is overwritten. The default.
 *   - [ConflictPolicy.REPLACE] writes the new copy beside the file that has the name, checks it, and only then removes that file and
 *     gives the new copy its name. A copy cut short leaves the existing file as it was.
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
            val partialName = temporaryNameOf(request.displayName)
            // A retry after the app died before it recorded the send finds its file under the name it asked for, under the name the
            // provider gave it to avoid a clash ("Name (1).ext"), or under the temporary name a write left when it was not renamed.
            val everything = store.children()
            val candidates = everything.filter {
                it.name == request.displayName || it.name == partialName || copyNameOf(request.displayName).matches(it.name)
            }
            val taken = everything.mapTo(HashSet()) { it.name }
            candidates
                .firstOrNull { (it.size == size || it.size < 0) && store.hashOf(it.id) == request.contentHash }
                ?.let { match ->
                    // A whole copy left under the temporary name by a process that died before its rename takes its name now.
                    if (match.name == partialName) store.rename(match.id, freeNameOf(request.displayName, taken))
                    return UploadResult.Stored(remoteId = match.id, remoteSize = size)
                }
            // A temporary file that is not this send's content is what a killed write left: it is removed, so its name is free.
            candidates.filter { it.name == partialName }.forEach { store.delete(it.id) }

            val sameName = candidates.filter { it.name == request.displayName }
            when (request.conflict) {
                ConflictPolicy.SKIP -> sameName.firstOrNull()?.let { return UploadResult.Stored(remoteId = it.id, remoteSize = it.size) }
                ConflictPolicy.REPLACE -> sameName.firstOrNull()?.let { return replace(store, it, request) }
                ConflictPolicy.KEEP_BOTH -> Unit
            }
            val name = if (request.conflict == ConflictPolicy.KEEP_BOTH) freeNameOf(request.displayName, taken) else request.displayName

            // The copy is written under a temporary name and takes its own name only once it is whole and checked, so a write killed part
            // way never shows as a file of the person's name.
            val created = store.create(partialName, request.mimeType) { output ->
                request.file.inputStream().use { input -> input.copyTo(output) }
            } ?: return UploadResult.Retry(REASON_WRITE_FAILED)

            if (!holdsContent(store, created.id, size, request.contentHash)) {
                store.delete(created.id)
                return UploadResult.Retry(REASON_VERIFY_FAILED)
            }
            // A provider that refuses the rename keeps the checked copy under its temporary name, where a retry finds it by its content.
            store.rename(created.id, name)
            UploadResult.Stored(remoteId = created.id, remoteSize = size)
        } catch (permission: SecurityException) {
            // The grant on the folder was revoked, or never given: the person has to choose the folder again.
            UploadResult.Failed(REASON_PERMISSION_LOST)
        } catch (io: IOException) {
            UploadResult.Retry(REASON_WRITE_FAILED)
        }
    }

    /**
     * Replaces [old] with the new copy. The new copy is written beside it first, under a temporary name, and is checked. Only then
     * does [old] go and the new copy take its name, so a copy cut short leaves the person's existing file as it was.
     */
    private fun replace(store: FolderStore, old: FolderChild, request: UploadRequest): UploadResult {
        val size = request.file.length()
        val created = store.create(temporaryNameOf(request.displayName), request.mimeType) { output ->
            request.file.inputStream().use { input -> input.copyTo(output) }
        } ?: return UploadResult.Retry(REASON_WRITE_FAILED)
        if (!holdsContent(store, created.id, size, request.contentHash)) {
            store.delete(created.id)
            return UploadResult.Retry(REASON_VERIFY_FAILED)
        }
        store.delete(old.id)
        // A provider that will not rename leaves the copy under its temporary name: it is the send's file all the same, and it is kept.
        store.rename(created.id, request.displayName)
        return UploadResult.Stored(remoteId = created.id, remoteSize = size)
    }

    /**
     * Whether the file [id] holds the new content: the size the provider reports when it reports one, else the bytes read back. A
     * size is never assumed to be missing and a copy is never removed on a size the provider could not give.
     */
    private fun holdsContent(store: FolderStore, id: String, size: Long, contentHash: String): Boolean {
        val reported = store.sizeOf(id)
        return if (reported != null) reported == size else store.hashOf(id) == contentHash
    }

    /**
     * The first name beside [name] that no file in [taken] has: "Name (2).ext", then "Name (3).ext". Chosen here rather than left to the
     * provider, so a copy under a temporary name can be given its final name by a rename that a clash does not refuse.
     */
    private fun freeNameOf(name: String, taken: Set<String>): String {
        if (name !in taken) return name
        val stem = name.substringBeforeLast('.', name)
        val extension = name.substring(stem.length)
        for (number in 2..MAX_SUFFIX) {
            val candidate = "$stem ($number)$extension"
            if (candidate !in taken) return candidate
        }
        return "$stem (${System.nanoTime()})$extension"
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
        /** The name a copy the provider renamed to avoid a clash has: "Name (2).ext" beside "Name.ext". */
        internal fun copyNameOf(name: String): Regex {
            val stem = name.substringBeforeLast('.', name)
            val extension = if (stem == name) "" else name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
            return Regex(Regex.escape(stem) + " \\(\\d+\\)" + Regex.escape(extension))
        }

        /** The name a copy has while it is being written, and while a Replace's new copy waits for the old file to go: a hidden name. */
        internal fun temporaryNameOf(name: String): String = ".$name.partial"

        /** The highest "(n)" a clash is numbered to before the name falls back to a time-based one. */
        private const val MAX_SUFFIX = 1000

        const val REASON_NO_FOLDER = ReasonKeys.FOLDER_NOT_CHOSEN
        const val REASON_PERMISSION_LOST = ReasonKeys.FOLDER_PERMISSION_LOST
        const val REASON_WRITE_FAILED = ReasonKeys.FOLDER_WRITE_FAILED
        const val REASON_VERIFY_FAILED = ReasonKeys.FOLDER_VERIFY_FAILED
    }
}
