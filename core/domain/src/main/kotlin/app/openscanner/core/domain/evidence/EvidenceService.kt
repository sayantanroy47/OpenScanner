// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.evidence

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsLog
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
        // A phone with no screen lock cannot make the key, so the attempt would only fail as a signing error: the reason is said first (A1b-024).
        if (signer.unavailable() == CounterSigner.Unavailable.NO_SCREEN_LOCK) {
            return@withContext OsResult.failure(OsError.Failed("evidence_countersign_no_lock"))
        }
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
        // Hashing the originals reads them from disk: one that has gone (a file removed by hand, a restore that lost it) must end the
        // seal as a failure. Thrown here, it would end the processing pipeline that seals the document after its text is read.
        val manifest = runCatching {
            // The times the pages were taken, as the database has them. A page without one is dated by its file (A8-010).
            val captured = documents.capturedAtOf(documentId)
            EvidenceManifests.build(
                documentId = documentId.value,
                createdAt = iso(now()),
                app = app(),
                device = device(),
                location = note?.location,
                stamp = note?.stamp == true,
                pages = pages.mapIndexed { index, page -> input(index, page, captured[page.id.value]) },
            )
        }.getOrElse {
            return@withContext OsResult.failure(OsError.Failed("evidence_sign_failed", it))
        }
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
        val current = pages.map { page -> File(page.originalPath).takeIf { it.isFile }?.let { PageDigest.of(it) } }
        val signedPages = EvidenceManifests.read(bundle.manifest)?.pages ?: emptyList()
        val signed = signedPages.map { Triple(it.index, it.file, it.sha256) }
        EvidenceVerifier.verify(bundle, matchPages(signed, current), expectedKeyFingerprint = null)
    }

    /**
     * The digests to check a record against, keyed by the names it signed the pages under. A page is matched to the signed page with
     * the same content wherever it now sits: a page taken out of the middle is then reported as missing, and the pages after it are
     * not all reported as altered. A signed page whose content is nowhere is compared with the page at its own position, so an edited
     * original is still reported as altered. A page the record never signed is reported as added.
     *
     * @param signed each signed page as (its index, its file name, its SHA-256).
     * @param current each page's digest now, in order; null where the original cannot be read.
     */
    private fun matchPages(signed: List<Triple<Int, String, String>>, current: List<PageDigest?>): Map<String, PageDigest> {
        val matched = matchIndexes(signed, current)
        val digests = LinkedHashMap<String, PageDigest>()
        for ((file, at) in matched) digests[file] = current[at]!!
        val usedAt = matched.values.toHashSet()
        val signedNames = signed.mapTo(HashSet()) { it.second }
        current.forEachIndexed { at, digest ->
            if (at in usedAt || digest == null) return@forEachIndexed
            val name = EvidenceManifest.pageFile(at).takeIf { it !in signedNames } ?: "added/page-${at + 1}.jpg"
            digests[name] = digest
        }
        return digests
    }

    /**
     * The position in [current] of the page each signed file is matched to, keyed by the signed file's name: the page with the same
     * content wherever it now sits, else the page at the signed page's own position. A position is used once. Shared by the check and the
     * export, so an export names each page the way the check will read it.
     */
    private fun matchIndexes(signed: List<Triple<Int, String, String>>, current: List<PageDigest?>): Map<String, Int> {
        val matched = LinkedHashMap<String, Int>()
        val used = BooleanArray(current.size)
        for ((_, file, sha256) in signed) {
            val at = current.indices.firstOrNull { !used[it] && current[it]?.sha256 == sha256 } ?: continue
            used[at] = true
            matched[file] = at
        }
        for ((index, file, _) in signed) {
            if (file in matched || index !in current.indices || used[index] || current[index] == null) continue
            used[index] = true
            matched[file] = index
        }
        return matched
    }

    /**
     * Checks an evidence ZIP read from [input] (an export, or one that arrived from someone else): the record's files are read, and
     * every page is hashed as it streams past, so a ZIP of fifty photographs is never held in memory. Null when the ZIP has no record.
     *
     * The file may come from anyone, so it is read defensively: a truncated or corrupt ZIP, or a record file larger than any real
     * record ([MAX_RECORD_FILE_BYTES]), is answered with null rather than an exception that would take the screen down with it.
     */
    suspend fun verifyExport(input: java.io.InputStream): EvidenceVerdict? = withContext(dispatchers.io) {
        try {
            val files = HashMap<String, ByteArray>()
            val digests = HashMap<String, PageDigest>()
            java.util.zip.ZipInputStream(input).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    when {
                        entry.name in EvidenceBundle.NAMES -> {
                            files[entry.name] = readCapped(zip, MAX_RECORD_FILE_BYTES) ?: return@withContext null
                        }

                        entry.name.startsWith("pages/") -> {
                            digests[entry.name] = PageDigest.of(zip)
                        }
                    }
                }
            }
            val bundle = EvidenceBundle.from(files) ?: return@withContext null
            EvidenceVerifier.verify(bundle, digests)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            OsLog.w("Evidence", "export not readable: ${failure.javaClass.simpleName}")
            null
        }
    }

    /** The rest of the current entry of [zip], or null when it is longer than [limit] bytes. */
    private fun readCapped(zip: java.io.InputStream, limit: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER_BYTES)
        while (true) {
            val read = zip.read(buffer)
            if (read < 0) break
            if (out.size() + read > limit) return null
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    /** The note kept for [documentId] while it was taken: where, and whether it is stamped; null when none was made. */
    suspend fun noteOf(documentId: DocumentId): EvidenceNote? = withContext(dispatchers.io) { readNote(documentId) }

    /** This phone's evidence key, as the fingerprint a verdict reports, so "signed by this phone" can be said. */
    fun ownKeyFingerprint(): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(signer.publicKeyDer()).let { bytes ->
            bytes.joinToString("") { "%02x".format(it) }
        }

    /**
     * [ownKeyFingerprint] read on this service's IO dispatcher: the first read can make the key, which is slow on the main thread, so a
     * screen that asks from its own coroutine does not block it (the dispatcher is the one the rest of this service runs on).
     */
    suspend fun ownKeyFingerprintOnIo(): String = withContext(dispatchers.io) { ownKeyFingerprint() }

    /** The pages' originals and the record's files as an export's entries: `pages/page-001.jpg` ... and `evidence/...`. */
    suspend fun exportEntries(documentId: DocumentId): List<Pair<String, File>>? = withContext(dispatchers.io) {
        val bundle = bundleOf(documentId) ?: return@withContext null
        val manifest = EvidenceManifests.read(bundle.manifest) ?: return@withContext null
        val pages = documents.pages(documentId)
        val dir = evidenceDir(documentId)
        val record = bundle.files().keys.mapNotNull { name ->
            File(dir, name.substringAfterLast('/')).takeIf { it.isFile }?.let { name to it }
        }
        // The pages that were signed, by the names the manifest gives them; a page added since is left out of the signed set. A page is
        // found the way the check finds it, by its content, so a page taken out or moved since the seal is not exported under another
        // page's name (which the check would then call altered); a signed page that is gone is left out and the check calls it missing.
        val current = pages.map { page -> File(page.originalPath).takeIf { it.isFile }?.let { PageDigest.of(it) } }
        val signedPages = manifest.pages.map { Triple(it.index, it.file, it.sha256) }
        val at = matchIndexes(signedPages, current)
        val signed = manifest.pages.mapNotNull { entry ->
            at[entry.file]?.let { entry.file to File(pages[it].originalPath) }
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

    /**
     * One page for the manifest. Its time is the capture time the row holds. A page made before the time was kept has its file's time
     * instead, and is marked [EvidencePageInput.timeFromFile] so the record says where the time came from (A8-010).
     */
    private fun input(index: Int, page: Page, capturedAtMillis: Long?): EvidencePageInput {
        val original = File(page.originalPath)
        val millis = capturedAtMillis ?: original.lastModified().takeIf { it > 0 } ?: now().toEpochMilli()
        return EvidencePageInput(
            index = index,
            original = original,
            recipeSha256 = EvidenceManifests.sha256Hex(page.recipe.contentHash().toByteArray(Charsets.UTF_8)),
            capturedAt = iso(Instant.ofEpochMilli(millis)),
            timeFromFile = capturedAtMillis == null,
        )
    }

    private fun evidenceDir(documentId: DocumentId): File = File(fileStore.documentDir(documentId), "evidence")

    private fun iso(instant: Instant): String = instant.truncatedTo(ChronoUnit.SECONDS).toString()

    private companion object {
        const val NOTE = "note.json"

        /** A record's manifest, signature and certificate are a few kilobytes; anything near this is not a record. */
        const val MAX_RECORD_FILE_BYTES = 4 * 1024 * 1024
        const val BUFFER_BYTES = 8 * 1024
    }
}
