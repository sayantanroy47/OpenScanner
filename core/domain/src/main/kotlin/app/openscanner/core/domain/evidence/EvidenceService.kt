// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.evidence

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.evidence.CounterSigner
import app.openscanner.core.evidence.EvidenceBundle
import app.openscanner.core.evidence.EvidenceManifest
import app.openscanner.core.evidence.EvidenceManifests
import app.openscanner.core.evidence.EvidenceNote
import app.openscanner.core.evidence.EvidencePageInput
import app.openscanner.core.evidence.EvidenceSealer
import app.openscanner.core.evidence.EvidenceSigner
import app.openscanner.core.evidence.EvidenceVerdict
import app.openscanner.core.evidence.EvidenceVerifier
import app.openscanner.core.evidence.PageDigest
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.Page
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Evidence for a document: sealing it, keeping the record beside it, and checking it later (M1 1.23-02, 1.23-04, FR-SEC-005).
 *
 * **Sealing** hashes every page's original as it is on disk, writes the manifest with the time, the phone and app that made it
 * and - when the person allowed it - where, signs those exact bytes with the evidence key, and keeps the manifest, the
 * signature, the key and the key's attestation chain in the document's own `evidence/` folder. It happens **once**, when the scan
 * is finished: a record that was signed is not signed over again, because a second signature over different pages would say the
 * pages were always those. Pages added afterwards show up as "added" when it is checked, which is the truth.
 *
 * **Checking** reads the record back and compares every original with the hash that was signed.
 */
class EvidenceService(
    private val documents: DocumentRepository,
    private val fileStore: FileStore,
    private val signer: EvidenceSigner,
    private val app: () -> EvidenceManifest.AppInfo,
    private val device: () -> EvidenceManifest.DeviceInfo,
    private val dispatchers: AppDispatchers,
    private val now: () -> Instant = { Instant.now() },
    /** The key for counter-signatures, which needs the screen lock; null in a build or test without one (1.23-04). */
    private val counterSigner: CounterSigner? = null,
) {
    /** Why [documentId] cannot be counter-signed now, as a message key; null when it can (or already is). */
    suspend fun counterSignBlocker(documentId: DocumentId): String? = withContext(dispatchers.io) {
        val signer = counterSigner ?: return@withContext "evidence_countersign_unavailable"
        if (bundleOf(documentId) == null) return@withContext "evidence_not_sealed"
        when (signer.unavailable()) {
            CounterSigner.Unavailable.NO_SCREEN_LOCK -> "evidence_countersign_no_lock"
            null -> null
        }
    }

    /**
     * Adds the counter-signature to [documentId]'s record. Fails with [CounterSigner.NeedsUnlock] (as the error's cause) when
     * the person has to confirm their screen lock first; the screen asks, and calls this again.
     */
    suspend fun countersign(documentId: DocumentId): OsResult<EvidenceBundle> = withContext(dispatchers.io) {
        val signer =
            counterSigner ?: return@withContext OsResult.failure(OsError.Failed("evidence_countersign_unavailable"))
        val bundle = bundleOf(documentId) ?: return@withContext OsResult.failure(OsError.NotFound)
        val signature = try {
            signer.sign(bundle.manifest)
        } catch (failure: CounterSigner.NeedsUnlock) {
            return@withContext OsResult.failure(OsError.Failed("evidence_countersign_unlock", failure))
        } catch (failure: Exception) {
            return@withContext OsResult.failure(OsError.Failed("evidence_sign_failed", failure))
        }
        val signed = bundle.countersigned(signature, signer.publicKeyDer())
        val dir = evidenceDir(documentId).apply { mkdirs() }
        for (name in listOf(EvidenceBundle.COUNTER_SIGNATURE, EvidenceBundle.COUNTER_KEY)) {
            val bytes = signed.files().getValue(name)
            if (fileStore.writeAtomically(File(dir, name.substringAfterLast('/')), bytes).errorOrNull() != null) {
                return@withContext OsResult.failure(OsError.Failed("evidence_write_failed"))
            }
        }
        OsResult.success(signed)
    }

    /** Seals [documentId] if it is an evidence document that has not been sealed. True when it sealed one just now. */
    suspend fun sealIfNeeded(documentId: DocumentId): Boolean = withContext(dispatchers.io) {
        val document = documents.document(documentId) ?: return@withContext false
        if (document.docType != DocumentType.EVIDENCE || documents.isDraft(documentId)) return@withContext false
        if (bundleOf(documentId) != null) return@withContext false
        seal(documentId).isSuccess
    }

    /** Seals [documentId] now, over whatever pages it has, whatever kind of document it is. */
    suspend fun seal(documentId: DocumentId): OsResult<EvidenceBundle> = withContext(dispatchers.io) {
        val pages = documents.pages(documentId)
        if (pages.isEmpty()) return@withContext OsResult.failure(OsError.NotFound)
        val note = readNote(documentId)
        val manifest = EvidenceManifests.build(
            documentId = documentId.value,
            createdAt = iso(now()),
            app = app(),
            device = device(),
            location = note?.location,
            stamp = note?.stamp == true,
            pages = pages.mapIndexed { index, page -> input(index, page) },
        )
        val bundle = runCatching { EvidenceSealer.seal(manifest, signer) }.getOrElse {
            return@withContext OsResult.failure(OsError.Failed("evidence_sign_failed", it))
        }
        val dir = evidenceDir(documentId).apply { mkdirs() }
        for ((name, bytes) in bundle.files()) {
            val target = File(dir, name.substringAfterLast('/'))
            if (fileStore.writeAtomically(target, bytes).errorOrNull() != null) {
                return@withContext OsResult.failure(OsError.Failed("evidence_write_failed"))
            }
        }
        OsResult.success(bundle)
    }

    /** The record kept for [documentId], or null when it was never sealed (or its files are unreadable). */
    suspend fun bundleOf(documentId: DocumentId): EvidenceBundle? = withContext(dispatchers.io) {
        val dir = evidenceDir(documentId)
        if (!File(dir, "manifest.json").isFile) return@withContext null
        val files = EvidenceBundle.NAMES.associate { name ->
            name to File(dir, name.substringAfterLast('/')).takeIf { it.isFile }?.readBytes()
        }.filterValues { it != null }.mapValues { it.value!! }
        EvidenceBundle.from(files)
    }

    /** Checks [documentId]'s record against the originals on disk now; null when there is no record. */
    suspend fun verify(documentId: DocumentId): EvidenceVerdict? = withContext(dispatchers.io) {
        val bundle = bundleOf(documentId) ?: return@withContext null
        val pages = documents.pages(documentId)
        val digests = pages.mapIndexedNotNull { index, page ->
            File(page.originalPath).takeIf { it.isFile }
                ?.let { EvidenceManifest.pageFile(index) to PageDigest.of(it) }
        }.toMap()
        EvidenceVerifier.verify(bundle, digests, expectedKeyFingerprint = null)
    }

    /**
     * Checks an evidence ZIP read from [input] (an export, or one that arrived from someone else): the record's files are read, and
     * every page is hashed as it streams past, so a ZIP of fifty photographs is never held in memory. Null when the ZIP has no record.
     */
    suspend fun verifyExport(input: java.io.InputStream): EvidenceVerdict? = withContext(dispatchers.io) {
        val files = HashMap<String, ByteArray>()
        val digests = HashMap<String, PageDigest>()
        java.util.zip.ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                when {
                    entry.name in EvidenceBundle.NAMES -> files[entry.name] = zip.readBytes()
                    entry.name.startsWith("pages/") -> digests[entry.name] = PageDigest.of(zip)
                }
            }
        }
        val bundle = EvidenceBundle.from(files) ?: return@withContext null
        EvidenceVerifier.verify(bundle, digests)
    }

    /** The note kept for [documentId] while it was taken: where, and whether it is stamped; null when none was made. */
    suspend fun noteOf(documentId: DocumentId): EvidenceNote? = withContext(dispatchers.io) { readNote(documentId) }

    /** This phone's evidence key, as the fingerprint a verdict reports, so "signed by this phone" can be said. */
    fun ownKeyFingerprint(): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(signer.publicKeyDer()).let { bytes ->
            bytes.joinToString("") { "%02x".format(it) }
        }

    /** The pages' originals and the record's files as an export's entries: `pages/page-001.jpg` ... and `evidence/...`. */
    suspend fun exportEntries(documentId: DocumentId): List<Pair<String, File>>? = withContext(dispatchers.io) {
        val bundle = bundleOf(documentId) ?: return@withContext null
        val manifest = EvidenceManifests.read(bundle.manifest) ?: return@withContext null
        val pages = documents.pages(documentId)
        val dir = evidenceDir(documentId)
        val record = bundle.files().keys.mapNotNull { name ->
            File(dir, name.substringAfterLast('/')).takeIf { it.isFile }?.let { name to it }
        }
        // The pages that were signed, by the names the manifest gives them; a page added since is left out of the signed set.
        val signed = manifest.pages.mapNotNull { entry ->
            pages.getOrNull(entry.index)?.let { entry.file to File(it.originalPath) }
        }
        signed + record
    }

    /** What is known at capture time and kept for the seal: where, and whether the renders carry a stamp. */
    suspend fun note(documentId: DocumentId, location: EvidenceManifest.LocationInfo?, stamp: Boolean) =
        withContext(dispatchers.io) {
            val file = File(evidenceDir(documentId).apply { mkdirs() }, NOTE)
            val text = EvidenceNote(location, stamp).let(EvidenceNote.Companion::encode)
            fileStore.writeText(file, text)
        }

    private fun readNote(documentId: DocumentId): EvidenceNote? {
        val file = File(evidenceDir(documentId), NOTE)
        if (!file.isFile) return null
        return runCatching { file.readText() }.getOrNull()?.let(EvidenceNote.Companion::decode)
    }

    private fun input(index: Int, page: Page): EvidencePageInput {
        val original = File(page.originalPath)
        return EvidencePageInput(
            index = index,
            original = original,
            recipeSha256 = EvidenceManifests.sha256Hex(page.recipe.contentHash().toByteArray(Charsets.UTF_8)),
            capturedAt = iso(Instant.ofEpochMilli(original.lastModified().takeIf { it > 0 } ?: now().toEpochMilli())),
        )
    }

    private fun evidenceDir(documentId: DocumentId): File = File(fileStore.documentDir(documentId), "evidence")

    private fun iso(instant: Instant): String = instant.truncatedTo(ChronoUnit.SECONDS).toString()

    private companion object {
        const val NOTE = "note.json"
    }
}
