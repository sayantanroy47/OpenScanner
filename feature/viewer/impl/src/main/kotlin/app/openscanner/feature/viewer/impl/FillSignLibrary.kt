// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.data.document.DocumentFileChanges
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.form.FillProfileRepository
import app.openscanner.core.data.signature.SignatureAssetRecord
import app.openscanner.core.data.signature.SignatureRepository
import app.openscanner.core.domain.extract.DocumentFields
import app.openscanner.core.domain.extract.DocumentFieldsRepository
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.forms.ProfileField
import app.openscanner.engine.pdf.PdfOverlay
import app.openscanner.engine.pdf.PdfOverlayWriter
import app.openscanner.engine.pdf.PdfWriteException
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.File
import java.io.IOException

/**
 * What Fill & Sign needs from the rest of the app (M4 4.1): the encrypted "My Profile" and the recent entries, the signature library the
 * pictures come from, and the two writes that change a document's file. An interface so the session can be tested without a database.
 *
 * Every write keeps a version of the file first, as the signature finalise does (M3 3.4), so a change can be looked back at.
 */
interface FillSignLibrary {
    /** The "My Profile" values by profile-field name; empty when none is kept. */
    suspend fun profile(): Map<String, String>

    suspend fun saveProfile(values: Map<String, String>)

    /** The values typed into the form field [fieldName] before, newest first. */
    suspend fun recentEntries(fieldName: String): List<String>

    suspend fun saveRecentEntries(fieldName: String, entries: List<String>)

    /**
     * The values read off the library's scanned cards and passports (the document fields the scan stage keeps), by profile-field name,
     * the first document that has each value winning. Empty when no scan has been read.
     */
    suspend fun scannedValues(): Map<String, String>

    /** The signatures, initials and stamps in the library, as the library lists them. */
    suspend fun signatures(): List<SignatureAssetRecord>

    /** The picture of a library entry as PNG bytes, or null when it is missing. */
    suspend fun picture(assetId: String): ByteArray?

    /** The file a flattened copy of the document is written to before [replaceFile] takes it over; null when there is no file. */
    suspend fun flattenedCopyTarget(id: DocumentId): File?

    /** Draws [overlays] onto the document's file. False when there is nothing to draw or the file cannot be written; the file is then as it was. */
    suspend fun drawOnFile(id: DocumentId, overlays: List<PdfOverlay>): Boolean

    /** Replaces the document's file with [copy] and removes [copy]. False when the file cannot be replaced. */
    suspend fun replaceFile(id: DocumentId, copy: File): Boolean
}

@Inject
@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
class DocumentFillSignLibrary(
    private val profiles: FillProfileRepository,
    private val signatureRepository: SignatureRepository,
    private val writer: PdfOverlayWriter,
    private val documents: DocumentRepository,
    private val fieldsOfScans: DocumentFieldsRepository,
    private val changes: DocumentFileChanges,
) : FillSignLibrary {
    override suspend fun profile(): Map<String, String> = profiles.profile()

    override suspend fun saveProfile(values: Map<String, String>) = profiles.saveProfile(values)

    override suspend fun recentEntries(fieldName: String): List<String> = profiles.recentEntries(fieldName)

    override suspend fun saveRecentEntries(fieldName: String, entries: List<String>) =
        profiles.saveRecentEntries(fieldName, entries)

    override suspend fun scannedValues(): Map<String, String> {
        val found = LinkedHashMap<String, String>()
        fun offer(field: ProfileField, value: String?) {
            val text = value?.trim().orEmpty()
            if (text.isNotEmpty()) found.putIfAbsent(field.name, text)
        }
        for (id in documents.allDocumentIds()) {
            when (val scan = fieldsOfScans.get(id)) {
                is DocumentFields.Passport -> {
                    val mrz = scan.mrz
                    offer(ProfileField.PASSPORT_NUMBER, mrz.documentNumber)
                    offer(ProfileField.FIRST_NAME, mrz.givenNames)
                    offer(ProfileField.LAST_NAME, mrz.surname)
                    offer(ProfileField.FULL_NAME, listOf(mrz.givenNames, mrz.surname).filter { it.isNotBlank() }.joinToString(" "))
                }
                is DocumentFields.Contact -> {
                    val draft = scan.draft
                    offer(ProfileField.FULL_NAME, draft.name)
                    offer(ProfileField.EMAIL, draft.emails.firstOrNull())
                    offer(ProfileField.PHONE, draft.phones.firstOrNull()?.number)
                    offer(ProfileField.ADDRESS, draft.address)
                }
                null -> Unit
            }
        }
        return found
    }

    override suspend fun signatures(): List<SignatureAssetRecord> = signatureRepository.library()

    override suspend fun picture(assetId: String): ByteArray? = signatureRepository.picture(assetId)

    override suspend fun flattenedCopyTarget(id: DocumentId): File? =
        documents.pdfFile(id)?.let { file -> File(file.parentFile, "${file.nameWithoutExtension}.flattened.tmp") }

    override suspend fun drawOnFile(id: DocumentId, overlays: List<PdfOverlay>): Boolean {
        if (overlays.isEmpty()) return false
        val file = documents.pdfFile(id) ?: return false
        if (documents.snapshot(id, FILL_REASON).getOrNull() == null) return false
        return try {
            writer.apply(file, overlays)
            changes.publish(id)
            true
        } catch (refused: PdfWriteException) {
            false
        }
    }

    override suspend fun replaceFile(id: DocumentId, copy: File): Boolean {
        val file = documents.pdfFile(id) ?: return false
        if (documents.snapshot(id, FILL_REASON).getOrNull() == null) return false
        return try {
            copy.copyTo(file, overwrite = true)
            copy.delete()
            changes.publish(id)
            true
        } catch (failure: IOException) {
            false
        }
    }

    private companion object {
        /** The reason a version is recorded under, as the version history shows it. */
        const val FILL_REASON = "fill-sign"
    }
}
