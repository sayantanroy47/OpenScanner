// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.data.document.DocumentFileChanges
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.form.FillProfileRepository
import app.openscanner.core.data.signature.SignatureAssetRecord
import app.openscanner.core.data.signature.SignatureRepository
import app.openscanner.core.domain.extract.DocumentFields
import app.openscanner.core.domain.extract.DocumentFieldsRepository
import app.openscanner.core.domain.extract.ScanTextExtractor
import app.openscanner.core.domain.extract.ScanTextFields
import app.openscanner.core.domain.proactive.ProactiveStore
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.engine.pdf.PdfOverlay
import app.openscanner.engine.pdf.PdfOverlayWriter
import app.openscanner.engine.pdf.PdfWriteException
import app.openscanner.engine.pdf.forms.ProfileField
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfSource
import app.openscanner.engine.pdf.viewer.TileRequest
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.ceil
import kotlin.math.max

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
     * The values read off the library's scans, by profile-field name, the first document that has each value winning: first the fields
     * of its cards and passports the scan stage kept, then the values its recognised text gives by rules (FR-FRM-005). Each carries the
     * title of the scan it came from, so a suggestion can say where it was read (A12b-025). Empty when no scan has been read.
     */
    suspend fun scannedValues(): Map<String, ScannedValue>

    /** The signatures, initials and stamps in the library, as the library lists them. */
    suspend fun signatures(): List<SignatureAssetRecord>

    /** The picture of a library entry as PNG bytes, or null when it is missing. */
    suspend fun picture(assetId: String): ByteArray?

    /** The file a flattened copy of the document is written to before [replaceFile] takes it over; null when there is no file. */
    suspend fun flattenedCopyTarget(id: DocumentId): File?

    /** Keeps a version of the document's file before changes are written into it. False when the version cannot be kept. */
    suspend fun keepVersion(id: DocumentId): Boolean

    /** Draws [overlays] onto the document's file. False when there is nothing to draw or the file cannot be written; the file is then as it was. */
    suspend fun drawOnFile(id: DocumentId, overlays: List<PdfOverlay>): Boolean

    /** Replaces the document's file with [copy] and removes [copy]. False when the file cannot be replaced. */
    suspend fun replaceFile(id: DocumentId, copy: File): Boolean

    /**
     * True when [id] is a scan that has no PDF file yet: its PDF copy has to be made before Fill & Sign can write into it. A
     * refused write is then reported as that step, not as a missing or unwritable file (A4c-013).
     */
    suspend fun needsPdfCopy(id: DocumentId): Boolean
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
    private val proactive: ProactiveStore,
    private val changes: DocumentFileChanges,
    private val engine: PdfEngine,
    private val dispatchers: AppDispatchers,
) : FillSignLibrary {
    override suspend fun profile(): Map<String, String> = profiles.profile()

    override suspend fun saveProfile(values: Map<String, String>) = profiles.saveProfile(values)

    override suspend fun recentEntries(fieldName: String): List<String> = profiles.recentEntries(fieldName)

    override suspend fun saveRecentEntries(fieldName: String, entries: List<String>) =
        profiles.saveRecentEntries(fieldName, entries)

    override suspend fun scannedValues(): Map<String, ScannedValue> {
        val found = LinkedHashMap<String, ScannedValue>()
        // Each value keeps the title of the scan it was read off, so the suggestion can name it (A12b-025).
        fun offer(field: ProfileField, value: String?, source: String) {
            val text = value?.trim().orEmpty()
            if (text.isNotEmpty()) found.putIfAbsent(field.name, ScannedValue(text, source))
        }
        // The person's live documents, most recent first: trashed documents and drafts are not read for values.
        val recent = documents.observeRecent(SCANNED_DOCUMENTS).first()
        // The fields the scan stage kept come first: they were read off a card or a passport, so they are the surer values.
        for (document in recent) {
            val source = document.title
            when (val scan = fieldsOfScans.get(document.id)) {
                is DocumentFields.Passport -> {
                    val mrz = scan.mrz
                    offer(ProfileField.PASSPORT_NUMBER, mrz.documentNumber, source)
                    offer(ProfileField.FIRST_NAME, mrz.givenNames, source)
                    offer(ProfileField.LAST_NAME, mrz.surname, source)
                    offer(ProfileField.FULL_NAME, listOf(mrz.givenNames, mrz.surname).filter { it.isNotBlank() }.joinToString(" "), source)
                }

                is DocumentFields.Contact -> {
                    val draft = scan.draft
                    offer(ProfileField.FULL_NAME, draft.name, source)
                    offer(ProfileField.EMAIL, draft.emails.firstOrNull(), source)
                    offer(ProfileField.PHONE, draft.phones.firstOrNull()?.number, source)
                    offer(ProfileField.ADDRESS, draft.address, source)
                }

                null -> {
                    Unit
                }
            }
        }
        // The recognised text of each scan gives what those fields did not hold.
        for (document in recent) {
            val text = proactive.pageTextOf(document.id)
            if (text.isBlank()) continue
            for ((field, value) in ScanTextExtractor.extract(text).profileEntries()) offer(field, value, document.title)
        }
        return found
    }

    override suspend fun signatures(): List<SignatureAssetRecord> = signatureRepository.library()

    override suspend fun picture(assetId: String): ByteArray? = signatureRepository.picture(assetId)

    override suspend fun flattenedCopyTarget(id: DocumentId): File? =
        documents.pdfFile(id)?.let { file -> File(file.parentFile, "${file.nameWithoutExtension}.flattened.tmp") }

    override suspend fun keepVersion(id: DocumentId): Boolean = documents.snapshot(id, FILL_REASON).getOrNull() != null

    override suspend fun needsPdfCopy(id: DocumentId): Boolean =
        documents.document(id)?.kind == DocumentKind.SCAN && documents.pdfFile(id) == null

    override suspend fun drawOnFile(id: DocumentId, overlays: List<PdfOverlay>): Boolean {
        if (overlays.isEmpty()) return false
        val file = documents.pdfFile(id) ?: return false
        if (documents.snapshot(id, FILL_REASON).getOrNull() == null) return false
        return try {
            writer.apply(file, overlays)
            refreshCover(id, file)
            changes.publish(id)
            true
        } catch (refused: PdfWriteException) {
            false
        }
    }

    /**
     * Brings the library's cover and size of [id] up to date with the file it was written over, as the signature finalise does (M3 3.4,
     * FR-SIG-004). A cover that cannot be drawn keeps the one the document has: it does not undo the write.
     */
    private suspend fun refreshCover(id: DocumentId, file: File) {
        val cover = runCatching { coverOf(file) }.getOrNull()
        documents.refreshPdfCover(id, cover)
    }

    /** The first page of [file] as a JPEG, the size a library thumbnail is drawn at. Null when the page cannot be drawn. */
    private suspend fun coverOf(file: File): ByteArray? = withContext(dispatchers.default) {
        val document = engine.open(PdfSource.FilePath(file))
        try {
            val page = document.pageSize(0)
            if (page.width <= 0f || page.height <= 0f) return@withContext null
            val scale = COVER_EDGE_PX / max(page.width, page.height)
            val width = ceil(page.width * scale).toInt().coerceAtLeast(1)
            val height = ceil(page.height * scale).toInt().coerceAtLeast(1)
            val tile = document.renderTile(
                TileRequest(page = 0, scale = scale, left = 0, top = 0, width = width, height = height),
            ) ?: return@withContext null
            val bitmap = createBitmap(tile.width, tile.height, Bitmap.Config.ARGB_8888).also {
                it.copyPixelsFromBuffer(ByteBuffer.wrap(tile.rgba))
            }
            try {
                val output = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, COVER_QUALITY, output)
                output.toByteArray()
            } finally {
                bitmap.recycle()
            }
        } finally {
            document.close()
        }
    }

    override suspend fun replaceFile(id: DocumentId, copy: File): Boolean {
        try {
            val file = documents.pdfFile(id) ?: return false
            if (documents.snapshot(id, FILL_REASON).getOrNull() == null) return false
            // The copy is staged beside the document and then moved over it, so a copy that fails part way leaves the file
            // as it was.
            withContext(dispatchers.io) {
                val staged = File(file.parentFile, "${file.name}.replacing.tmp")
                try {
                    copy.copyTo(staged, overwrite = true)
                    Files.move(
                        staged.toPath(),
                        file.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                } finally {
                    staged.delete()
                }
            }
            refreshCover(id, file)
            changes.publish(id)
            return true
        } catch (failure: IOException) {
            return false
        } finally {
            copy.delete()
        }
    }

    private companion object {
        /** The reason a version is recorded under, as the version history shows it. */
        const val FILL_REASON = "fill-sign"

        /** How many of the library's documents are read for values, so a long library stays quick to open. */
        const val SCANNED_DOCUMENTS = 200

        /** The cover's longest side in pixels: a library thumbnail, not a page to read. */
        const val COVER_EDGE_PX = 480f
        const val COVER_QUALITY = 85
    }
}

/**
 * The "My Profile" entries a scan's text gives, in the order the profile lists them (FR-FRM-005). A value the text does not hold is left out.
 */
internal fun ScanTextFields.profileEntries(): List<Pair<ProfileField, String>> = listOfNotNull(
    fullName?.let { ProfileField.FULL_NAME to it },
    firstName?.let { ProfileField.FIRST_NAME to it },
    lastName?.let { ProfileField.LAST_NAME to it },
    address?.let { ProfileField.ADDRESS to it },
    email?.let { ProfileField.EMAIL to it },
    phone?.let { ProfileField.PHONE to it },
    dateOfBirth?.let { ProfileField.DATE_OF_BIRTH to it },
    postcode?.let { ProfileField.POSTCODE to it },
    iban?.let { ProfileField.IBAN to it },
)
