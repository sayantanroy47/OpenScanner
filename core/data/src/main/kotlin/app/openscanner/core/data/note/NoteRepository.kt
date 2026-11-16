// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.note

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.common.catchingUnlessCancelled
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.database.NoteDao
import app.openscanner.core.database.NoteEntity
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentNote
import app.openscanner.core.model.Ids
import app.openscanner.core.model.NoteId
import app.openscanner.core.model.NoteKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Text notes and voice notes on a document (FR-LIB-014).
 *
 * Only this class writes the `document_note` table and the `notes/` folder of a document. A voice note's recording is written
 * to the document's own folder first, and the row is written after the file is whole, so a row never names a file that is not
 * there. A failed insert removes the file it just wrote.
 *
 * **Edits and deletes are undoable (schema 21).** [editText] returns the words it replaced, so the undo can write them back.
 * [delete] hides the note and keeps its row and recording; [restore] shows it again. The recording is removed only by
 * [purgeDeletedBefore], once no undo can reach it, so an undo never finds its audio gone.
 */
class NoteRepository(
    private val notes: NoteDao,
    private val fileStore: FileStore,
    private val dispatchers: AppDispatchers,
    /** The wall clock; a test passes a fixed one. */
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    /** The kept notes on one document, oldest first. */
    fun observeOf(document: DocumentId): Flow<List<DocumentNote>> =
        notes.observeOf(document.value).map { rows -> rows.map(NoteEntity::toDomain) }

    /** Adds a typed note. A blank note, or one longer than [NoteText.MAX_LENGTH], is refused. */
    suspend fun addText(document: DocumentId, body: String): OsResult<DocumentNote> = withContext(dispatchers.io) {
        val clean = NoteText.clean(body) ?: return@withContext OsResult.failure(OsError.Failed("error_note_text"))
        catchingUnlessCancelled {
            val stamp = now()
            val row = NoteEntity(
                id = Ids.note().value,
                documentId = document.value,
                kind = NoteKind.TEXT.name,
                body = clean,
                audioPath = null,
                durationMs = null,
                createdAt = stamp,
                updatedAt = stamp,
            )
            notes.insert(row)
            row.toDomain()
        }.fold({ OsResult.success(it) }, { OsResult.failure(OsError.Failed("error_note_save", it)) })
    }

    /**
     * Changes the words of a text note and returns the words it had before, so the caller can undo the change with another
     * [editText]. A voice note has no words to change, so it is refused.
     */
    suspend fun editText(note: NoteId, body: String): OsResult<String> = withContext(dispatchers.io) {
        val row = notes.byId(note.value) ?: return@withContext OsResult.failure(OsError.NotFound)
        if (row.kind != NoteKind.TEXT.name) return@withContext OsResult.failure(OsError.Failed("error_note_not_text"))
        val clean = NoteText.clean(body) ?: return@withContext OsResult.failure(OsError.Failed("error_note_text"))
        catchingUnlessCancelled { notes.update(row.copy(body = clean, updatedAt = now())) }
            .fold({ OsResult.success(row.body.orEmpty()) }, { OsResult.failure(OsError.Failed("error_note_save", it)) })
    }

    /**
     * Keeps a finished recording as a voice note. [source] is the temporary file the recorder wrote; it is copied into the document's
     * folder and left for the caller to delete. [durationMs] is what the recorder measured.
     */
    suspend fun addVoice(document: DocumentId, source: File, durationMs: Long): OsResult<DocumentNote> =
        withContext(dispatchers.io) {
            if (!source.isFile || source.length() <= 0L) {
                return@withContext OsResult.failure(OsError.Failed("error_note_recording_empty"))
            }
            val id = Ids.note()
            val target = fileStore.voiceNoteFile(document, id.value)
            val copied = source.inputStream().use { input -> fileStore.writeAtomically(target, input) }
            if (copied.getOrNull() == null) {
                return@withContext OsResult.failure(OsError.Failed("error_note_save"))
            }
            runCatching {
                val stamp = now()
                val row = NoteEntity(
                    id = id.value,
                    documentId = document.value,
                    kind = NoteKind.VOICE.name,
                    body = null,
                    audioPath = target.absolutePath,
                    durationMs = durationMs.coerceAtLeast(0L),
                    createdAt = stamp,
                    updatedAt = stamp,
                )
                notes.insert(row)
                row.toDomain()
            }.fold(
                { OsResult.success(it) },
                { throwable ->
                    // The recording goes even when the add was cancelled: the delete runs outside the cancelled job, then the
                    // cancel is passed on rather than reported as a failed save.
                    withContext(NonCancellable) { fileStore.deleteFile(target.absolutePath) }
                    if (throwable is CancellationException) throw throwable
                    OsResult.failure(OsError.Failed("error_note_save", throwable))
                },
            )
        }

    /**
     * Deletes the voice-note recordings that no note row names (R14a-017): [addVoice] writes the file before its row, so a death
     * between the two leaves a recording nothing lists. A file written less than [graceMillis] ago is kept, as it may belong to an add
     * running now. Meant for the startup sweep; returns how many files were removed.
     */
    suspend fun sweepOrphanRecordings(graceMillis: Long = ORPHAN_GRACE_MILLIS): Int = withContext(dispatchers.io) {
        val cutoff = now() - graceMillis
        val candidates = fileStore.documentDirectories()
            .flatMap { dir -> File(dir, "notes").listFiles().orEmpty().filter { it.isFile && it.lastModified() < cutoff } }
        if (candidates.isEmpty()) return@withContext 0
        // The ids are read after the listing: a row written in between names a file that is then kept.
        val known = notes.allIds().toSet()
        candidates.count { file -> file.nameWithoutExtension !in known && file.delete() }
    }

    private companion object {
        /** How old a recording with no row must be before the sweep removes it: longer than any add takes. */
        const val ORPHAN_GRACE_MILLIS: Long = 10 * 60 * 1000L
    }

    /** Hides a note, keeping its row and recording so [restore] can show it again. */
    suspend fun delete(note: NoteId): OsResult<Unit> = withContext(dispatchers.io) {
        if (notes.byId(note.value) == null) return@withContext OsResult.failure(OsError.NotFound)
        catchingUnlessCancelled { notes.markDeleted(note.value, now()) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_note_delete", it)) })
    }

    /** Shows a deleted note again: the undo of [delete]. */
    suspend fun restore(note: NoteId): OsResult<Unit> = withContext(dispatchers.io) {
        if (notes.byId(note.value) == null) return@withContext OsResult.failure(OsError.NotFound)
        catchingUnlessCancelled { notes.unmarkDeleted(note.value) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_note_restore", it)) })
    }

    /**
     * Removes the notes deleted before [cutoff] for good: their rows, and the recordings they name. Returns how many were removed.
     * Called when a notes screen opens, so an old deletion is cleared the next time the person looks at the notes.
     */
    suspend fun purgeDeletedBefore(cutoff: Long): Int = withContext(dispatchers.io) {
        val gone = notes.deletedBefore(cutoff)
        gone.forEach { row ->
            row.audioPath?.let { fileStore.deleteFile(it) }
            notes.delete(row.id)
        }
        gone.size
    }
}

/** The rules a note's words follow, kept apart so they can be tested without a database. */
object NoteText {
    /** Longer than this is not a note a person wrote by hand; it is a file, and belongs in a document. */
    const val MAX_LENGTH: Int = 10_000

    /** The note's words with the ends trimmed, or null when nothing is left or the note is too long. */
    fun clean(body: String): String? {
        val trimmed = body.trim()
        return if (trimmed.isEmpty() || trimmed.length > MAX_LENGTH) null else trimmed
    }
}

/** Maps a row to the domain note. An unknown kind is read as text, so a newer build's row still shows its words. */
internal fun NoteEntity.toDomain(): DocumentNote = DocumentNote(
    id = NoteId(id),
    documentId = DocumentId(documentId),
    kind = catchingUnlessCancelled { NoteKind.valueOf(kind) }.getOrDefault(NoteKind.TEXT),
    body = body,
    audioPath = audioPath,
    durationMs = durationMs,
    createdAt = Instant.fromEpochMilliseconds(createdAt),
    updatedAt = Instant.fromEpochMilliseconds(updatedAt),
)
