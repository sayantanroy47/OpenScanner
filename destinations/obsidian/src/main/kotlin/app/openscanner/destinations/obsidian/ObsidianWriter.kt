// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.obsidian

import app.openscanner.feature.sendto.api.ConflictPolicy
import app.openscanner.feature.sendto.api.FolderUnavailableException
import app.openscanner.feature.sendto.api.ReasonKeys
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import app.openscanner.feature.sendto.api.isOutOfSpace
import java.io.IOException
import java.io.OutputStream
import kotlin.time.Instant

/**
 * Writes a document into the vault as a note and its file (FR-SND-015): `<folder>/attachments/<file>` and `<folder>/<title>.md`,
 * where `<folder>` is the send's subfolder or `OpenScanner`, under the vault the person chose.
 *
 * The rules, which are the destination's, not the queue's (D5):
 *
 * - **A retry is not a conflict.** A file already there with the same size and SHA-256 is this send, under the name it asked for or
 *   under the name the vault gave it to avoid a clash. Its note is completed if it is missing and left alone if it is there, and the
 *   send is reported stored.
 * - **The conflict policy applies to both files.** [ConflictPolicy.KEEP_BOTH] writes beside an existing name as `Name (2).pdf` or
 *   `Name (2).md`, and the note embeds the file under the name it was given. [ConflictPolicy.REPLACE] writes the new copy beside the
 *   existing one, checks it, and only then removes the existing file and gives the new copy its name. [ConflictPolicy.SKIP] leaves the
 *   existing file and reports the send done.
 * - **Verified before it counts.** A new file must show the new size; a vault that reports no size is checked by reading the bytes
 *   back. A file that does not check is removed, and the send retried.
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
        } catch (gone: FolderUnavailableException) {
            // The vault's folder is no longer there (an SD card removed, its root gone): the person chooses it again.
            UploadResult.Failed(ReasonKeys.FOLDER_GONE)
        } catch (io: IOException) {
            // A full phone is not cured by trying again: the person frees space and sends again.
            if (isOutOfSpace(io)) {
                UploadResult.Failed(ReasonKeys.FOLDER_STORAGE_FULL)
            } else {
                UploadResult.Retry(ReasonKeys.FOLDER_WRITE_FAILED)
            }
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

        // A retry after a lost record finds its file under the name it asked for, under the name the vault gave it to avoid a clash, or
        // under the temporary name a write left behind when it was not renamed.
        val partialName = temporaryNameOf(wanted)
        val candidates = store.listAll(attachments).filter {
            it.name == wanted || it.name == partialName || copyNameOf(wanted).matches(it.name)
        }
        candidates.firstOrNull { matches(store, it, size, request.contentHash) }?.let { copy ->
            // A whole copy left under the temporary name by a process that died before its rename takes its name now.
            val named = if (copy.name == partialName) renamed(store, attachments, copy, wanted) else copy.name
            return finish(store, folder, segments, document, title, noteName, named, request.conflict, size)
        }
        // A temporary file that is not this send's content is what a killed write left: it is removed, so its name is free.
        candidates.filter { it.name == partialName }.forEach { store.delete(it.id) }

        val taken = candidates.filter { it.name == wanted }
        val name = when {
            taken.isEmpty() -> wanted

            request.conflict == ConflictPolicy.SKIP -> return UploadResult.Stored(
                remoteId = ObsidianNote.relativePath(segments, noteName),
                remoteSize = taken.first().size,
            )

            request.conflict == ConflictPolicy.REPLACE -> wanted

            else -> freeName(store, attachments, wanted)
        }
        val replaced = if (request.conflict == ConflictPolicy.REPLACE) taken else emptyList()
        return when (
            val written = writeChecked(store, attachments, name, replaced, request.mimeType, size, request.contentHash) { output ->
                request.file.inputStream().use { input -> input.copyTo(output) }
            }
        ) {
            is Written.Refused -> written.result
            is Written.Named -> finish(store, folder, segments, document, title, noteName, written.name, request.conflict, size)
        }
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

    /** The note under [noteName], written unless the same note is already there (under that name or a renamed copy of it). */
    private fun writeNote(store: ObsidianStore, folder: String, noteName: String, bytes: ByteArray, policy: ConflictPolicy): Note {
        val hash = sha256Hex(bytes)
        val size = bytes.size.toLong()
        val partialName = temporaryNameOf(noteName)
        val candidates = store.listAll(folder).filter {
            it.name == noteName || it.name == partialName || copyNameOf(noteName).matches(it.name)
        }
        candidates.firstOrNull { matches(store, it, size, hash) }?.let { copy ->
            val named = if (copy.name == partialName) renamed(store, folder, copy, noteName) else copy.name
            return Note.Kept(named)
        }
        candidates.filter { it.name == partialName }.forEach { store.delete(it.id) }

        val taken = candidates.filter { it.name == noteName }
        if (taken.isNotEmpty() && policy == ConflictPolicy.SKIP) return Note.Kept(taken.first().name)
        val name = when {
            taken.isEmpty() -> noteName
            policy == ConflictPolicy.REPLACE -> noteName
            else -> freeName(store, folder, noteName)
        }
        val replaced = if (policy == ConflictPolicy.REPLACE) taken else emptyList()
        return when (val written = writeChecked(store, folder, name, replaced, NOTE_MIME, size, hash) { it.write(bytes) }) {
            is Written.Refused -> Note.Failed(written.result)
            is Written.Named -> Note.Kept(written.name)
        }
    }

    /**
     * Writes a new file [name] under [parent] and checks it. The copy is written under a temporary name and takes [name] only once it
     * is whole and checked, so a write killed part way never shows as a file of that name. Under Replace, the files in [replaced] go
     * after the new one is checked and before it takes the name. A vault that will not rename keeps the checked copy under its
     * temporary name, where a retry finds it by its content.
     */
    private fun writeChecked(
        store: ObsidianStore,
        parent: String,
        name: String,
        replaced: List<ObsidianFile>,
        mimeType: String,
        size: Long,
        contentHash: String,
        write: (OutputStream) -> Unit,
    ): Written {
        val created = store.create(parent, temporaryNameOf(name), mimeType, write)
            ?: return Written.Refused(UploadResult.Retry(ReasonKeys.FOLDER_WRITE_FAILED))
        if (!holdsContent(store, created.id, size, contentHash)) {
            store.delete(created.id)
            return Written.Refused(UploadResult.Retry(ReasonKeys.FOLDER_VERIFY_FAILED))
        }
        replaced.forEach { store.delete(it.id) }
        return Written.Named(if (store.rename(created.id, name)) name else created.name)
    }

    /** Gives the checked copy [copy] under [parent] its own [name] (or a free name beside it), and returns the name it has. */
    private fun renamed(store: ObsidianStore, parent: String, copy: ObsidianFile, name: String): String {
        val free = freeName(store, parent, name)
        return if (store.rename(copy.id, free)) free else copy.name
    }

    /**
     * Whether the file [id] holds the new content: the size the vault reports when it reports one, else the bytes read back. A copy is
     * never removed on a size the vault could not give.
     */
    private fun holdsContent(store: ObsidianStore, id: String, size: Long, contentHash: String): Boolean {
        val reported = store.sizeOf(id)
        return if (reported != null) reported == size else store.hashOf(id) == contentHash
    }

    /** Whether [file] is the send's content: its size matches (or the vault reports none) and its bytes hash to [hash]. */
    private fun matches(store: ObsidianStore, file: ObsidianFile, size: Long, hash: String): Boolean =
        (file.size == size || file.size < 0) && store.hashOf(file.id) == hash

    /**
     * [name] when no file under [parent] has it, else `Name (2).ext`, `Name (3).ext`, … : the first that is free. The folder is listed
     * once for all the numbers, not once per number.
     */
    private fun freeName(store: ObsidianStore, parent: String, name: String): String {
        val taken = store.listAll(parent).mapTo(HashSet()) { it.name }
        if (name !in taken) return name
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val extension = if (dot > 0) name.substring(dot) else ""
        for (number in 2..MAX_SUFFIX) {
            val candidate = "$stem ($number)$extension"
            if (candidate !in taken) return candidate
        }
        return "$stem (${System.nanoTime()})$extension"
    }

    /** The name a copy the vault renamed to avoid a clash has: "Name (2).ext" beside "Name.ext". */
    private fun copyNameOf(name: String): Regex {
        val stem = name.substringBeforeLast('.', name)
        val extension = if (stem == name) "" else name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        return Regex(Regex.escape(stem) + " \\(\\d+\\)" + Regex.escape(extension))
    }

    /** The name a Replace's new copy has while the old file is still there: a hidden name that no other file takes. */
    private fun temporaryNameOf(name: String): String {
        // The extension stays last: a document provider adds the MIME type's extension to a name that does not end in it, so ".x.pdf.partial"
        // would be stored as ".x.pdf.partial.pdf" and never found again by its name.
        val dot = name.lastIndexOf('.')
        return if (dot > 0) ".${name.substring(0, dot)}.partial${name.substring(dot)}" else ".$name.partial"
    }

    private sealed interface Written {
        class Named(val name: String) : Written

        class Refused(val result: UploadResult) : Written
    }

    private sealed interface Note {
        class Kept(val name: String) : Note

        class Failed(val result: UploadResult) : Note
    }
}
