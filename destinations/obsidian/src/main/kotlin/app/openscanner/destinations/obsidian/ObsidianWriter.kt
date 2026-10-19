// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.obsidian

import app.openscanner.feature.sendto.api.ConflictPolicy
import app.openscanner.feature.sendto.api.ReasonKeys
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import java.io.IOException
import kotlin.time.Instant

/**
 * Writes a document into the vault as a note and its file (FR-SND-015): `<folder>/attachments/<file>` and `<folder>/<title>.md`,
 * where `<folder>` is the send's subfolder or `OpenScanner`, under the vault the person chose.
 *
 * The rules, which are the destination's, not the queue's (D5):
 *
 * - **A retry is not a conflict.** A file already there with the same size and SHA-256 is this send. Its note is completed if it is
 *   missing and left alone if it is there, and the send is reported stored.
 * - **The conflict policy applies to both files.** [ConflictPolicy.KEEP_BOTH] writes beside an existing name as `Name (2).pdf` or
 *   `Name (2).md`, and the note embeds the file under the name it was given. [ConflictPolicy.REPLACE] removes the existing file of the
 *   name. [ConflictPolicy.SKIP] leaves the existing file and reports the send done.
 * - **Verified before it counts.** A file whose size the provider does not report back as written is removed, and the send retried.
 * - **The result's id is the note's path in the vault**, relative to the vault's folder. That is what "Open in Obsidian" needs.
 */
internal object ObsidianWriter {
    private const val NOTE_MIME = "text/markdown"
    private const val MAX_SUFFIX = 1000

    fun write(store: ObsidianStore, request: UploadRequest, document: ObsidianDocument?): UploadResult {
        val facts = document ?: fallbackDocument(request)
        return try {
            writeFiles(store, request, facts)
        } catch (permission: SecurityException) {
            // The grant on the vault was revoked, or never given: the person has to choose the folder again.
            UploadResult.Failed(ReasonKeys.FOLDER_PERMISSION_LOST)
        } catch (io: IOException) {
            UploadResult.Retry(ReasonKeys.FOLDER_WRITE_FAILED)
        }
    }

    /** A send with no library document behind it: the note has the file's name and its modified time, and no text. */
    fun fallbackDocument(request: UploadRequest): ObsidianDocument = ObsidianDocument(
        id = request.contentHash,
        title = "",
        createdAt = Instant.fromEpochMilliseconds(request.file.lastModified()),
        docType = "unknown",
        pageCount = 0,
        tags = emptyList(),
        text = "",
    )

    private fun writeFiles(store: ObsidianStore, request: UploadRequest, document: ObsidianDocument): UploadResult {
        val segments = ObsidianNote.folderSegments(request.subfolder)
        val folder = segments.fold(store.root) { parent, segment -> store.folder(parent, segment) }
        val attachments = store.folder(folder, ObsidianNote.ATTACHMENTS)
        val size = request.file.length()
        val wanted = ObsidianNote.sanitize(request.displayName)
        val title = ObsidianNote.titleOf(document.title, request.displayName)
        val noteName = ObsidianNote.noteFileName(title)

        val taken = store.filesNamed(attachments, wanted)
        val isRetry = taken.any { it.size == size && store.hashOf(it.id) == request.contentHash }
        if (!isRetry) {
            val name = when {
                taken.isEmpty() -> wanted
                request.conflict == ConflictPolicy.SKIP -> return UploadResult.Stored(
                    remoteId = ObsidianNote.relativePath(segments, noteName),
                    remoteSize = taken.first().size,
                )

                request.conflict == ConflictPolicy.REPLACE -> {
                    taken.forEach { store.delete(it.id) }
                    wanted
                }

                else -> uniqueName(store, attachments, wanted)
            }
            val created = store.create(attachments, name, request.mimeType) { output ->
                request.file.inputStream().use { input -> input.copyTo(output) }
            } ?: return UploadResult.Retry(ReasonKeys.FOLDER_WRITE_FAILED)
            if (store.sizeOf(created.id) != size) {
                store.delete(created.id)
                return UploadResult.Retry(ReasonKeys.FOLDER_VERIFY_FAILED)
            }
            return finish(store, folder, segments, document, title, noteName, name, request.conflict, size)
        }
        return finish(store, folder, segments, document, title, noteName, wanted, request.conflict, size)
    }

    private fun finish(
        store: ObsidianStore,
        folder: String,
        segments: List<String>,
        document: ObsidianDocument,
        title: String,
        noteName: String,
        attachment: String,
        policy: ConflictPolicy,
        size: Long,
    ): UploadResult {
        val text = ObsidianNote.render(
            title = title,
            createdAt = document.createdAt,
            docType = document.docType,
            pages = document.pageCount,
            tags = ObsidianNote.tagsOf(document.tags),
            id = document.id,
            attachment = attachment,
            text = document.text,
        )
        return when (val note = writeNote(store, folder, noteName, text.toByteArray(Charsets.UTF_8), policy)) {
            is Note.Failed -> note.result
            is Note.Kept -> UploadResult.Stored(remoteId = ObsidianNote.relativePath(segments, note.name), remoteSize = size)
        }
    }

    /** The note under [noteName], written unless the same note is already there. */
    private fun writeNote(store: ObsidianStore, folder: String, noteName: String, bytes: ByteArray, policy: ConflictPolicy): Note {
        val hash = sha256Hex(bytes)
        val taken = store.filesNamed(folder, noteName)
        if (taken.any { it.size == bytes.size.toLong() && store.hashOf(it.id) == hash }) return Note.Kept(noteName)
        val name = when {
            taken.isEmpty() -> noteName
            policy == ConflictPolicy.SKIP -> return Note.Kept(taken.first().name)
            policy == ConflictPolicy.REPLACE -> {
                taken.forEach { store.delete(it.id) }
                noteName
            }

            else -> uniqueName(store, folder, noteName)
        }
        val created = store.create(folder, name, NOTE_MIME) { output -> output.write(bytes) }
            ?: return Note.Failed(UploadResult.Retry(ReasonKeys.FOLDER_WRITE_FAILED))
        if (store.sizeOf(created.id) != bytes.size.toLong()) {
            store.delete(created.id)
            return Note.Failed(UploadResult.Retry(ReasonKeys.FOLDER_VERIFY_FAILED))
        }
        return Note.Kept(name)
    }

    /** `Name (2).ext`, `Name (3).ext`, … : the first that is free under [parent]. */
    private fun uniqueName(store: ObsidianStore, parent: String, name: String): String {
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val extension = if (dot > 0) name.substring(dot) else ""
        for (number in 2..MAX_SUFFIX) {
            val candidate = "$stem ($number)$extension"
            if (store.filesNamed(parent, candidate).isEmpty()) return candidate
        }
        return "$stem (${System.nanoTime()})$extension"
    }

    private sealed interface Note {
        class Kept(val name: String) : Note

        class Failed(val result: UploadResult) : Note
    }
}
