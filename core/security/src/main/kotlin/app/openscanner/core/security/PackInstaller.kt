// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

import app.openscanner.core.common.AppDispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Downloads a language pack, checks every file against the catalogue, and installs it (M1 1.9-05).
 *
 * The order is what makes it safe:
 *
 * 1. the request goes through [EgressClient], so without consent nothing is fetched and the ledger records that it was
 *    refused;
 * 2. each file is fetched into a `.part` file in the pack's staging directory - and a `.part` left by an earlier attempt
 *    is **continued**, not restarted;
 * 3. a complete file is checked for its size and its SHA-256, and a file that fails is deleted and reported - a partial or
 *    swapped model loaded by a recogniser gives wrong text, not an error, so refusing it costs one retry and accepting
 *    it costs a wrong answer on every page;
 * 4. the dictionary is turned from the model's `inference.yml` into a plain list, and an empty one is refused;
 * 5. the manifest is written and the staging directory is renamed into place in one step.
 *
 * Nothing here knows about WorkManager or a screen: it is a function from a pack to a result, which is what lets the
 * resume and the refusals be tested against a local server.
 */
class PackInstaller(
    private val egress: EgressClient,
    private val store: PackStore,
    private val dispatchers: AppDispatchers,
    private val fetcher: HttpsFetcher = HttpsFetcher(),
) {
    /**
     * @param onProgress 0 to 1 across all the pack's files, by bytes
     */
    suspend fun install(pack: LanguagePack, onProgress: (Float) -> Unit = {}): PackDownloadResult =
        withContext(dispatchers.io) {
            if (pack.bundled || pack.files.isEmpty()) return@withContext PackDownloadResult.Installed(pack.id)
            // A pack with no download address cannot be fetched; it is reported as a failed download, not thrown past the caller.
            val first = pack.files.firstOrNull()?.urls?.firstOrNull()
                ?: return@withContext PackDownloadResult.Failed("error_download_failed")
            val outcome = egress.request(EgressPurpose.LANGUAGE_PACK_DOWNLOAD, first) { meter ->
                fetchAll(pack, meter, onProgress)
            }
            when (outcome) {
                is EgressResult.Blocked -> PackDownloadResult.BlockedByConsent

                is EgressResult.Failed -> PackDownloadResult.Failed(
                    if (generateSequence(outcome.cause) { it.cause }.any { it is SecurityException }) {
                        "error_pack_insecure"
                    } else {
                        "error_download_failed"
                    },
                )

                is EgressResult.Sent -> outcome.value
            }
        }

    /** Fetches and verifies every file, then installs. Returns a result rather than throwing for a bad file. */
    private suspend fun fetchAll(
        pack: LanguagePack,
        meter: EgressMeter,
        onProgress: (Float) -> Unit,
    ): PackDownloadResult {
        val staging = store.staging(pack.id)
        // Checked before a byte is fetched: on a full phone the download would otherwise run to the end and fail on the last write.
        if (!store.hasRoomFor(bytesStillNeeded(pack, staging))) return PackDownloadResult.Failed("error_pack_no_space")
        staging.mkdirs()
        val total = pack.downloadBytes.coerceAtLeast(1L).toFloat()
        var done = 0L
        val verified = LinkedHashMap<String, PackStore.PackManifest.Entry>()

        for (file in pack.files) {
            val target = File(staging, file.name)
            if (!(target.isFile && target.length() == file.bytes && PackStore.sha256(target) == file.sha256)) {
                val part = File(staging, file.name + PART)
                downloadWithOneRestart(file, part, meter) { have ->
                    onProgress(((done + have) / total).coerceIn(0f, 1f))
                }
                if (part.length() != file.bytes || PackStore.sha256(part) != file.sha256) {
                    part.delete()
                    return PackDownloadResult.ChecksumMismatch
                }
                target.delete()
                if (!part.renameTo(target)) throw IOException("Could not keep ${file.name}")
            }
            done += file.bytes
            verified[file.name] = PackStore.PackManifest.Entry(file.bytes, file.sha256)
        }
        onProgress(1f)
        return finish(pack, staging, verified)
    }

    /** What is still to fetch: a file already whole needs nothing, and a `.part` that is partly there needs only the rest. */
    private fun bytesStillNeeded(pack: LanguagePack, staging: File): Long = pack.files.sumOf { file ->
        val whole = File(staging, file.name).let { it.isFile && it.length() == file.bytes }
        val have = File(staging, file.name + PART).let { if (it.isFile) it.length() else 0L }
        if (whole) 0L else (file.bytes - have).coerceAtLeast(0L)
    }

    /** One more go from scratch when a resume was refused, because a stale `.part` must not make a pack uninstallable. */
    private suspend fun downloadWithOneRestart(
        file: PackFile,
        part: File,
        meter: EgressMeter,
        onProgress: (Long) -> Unit,
    ) {
        try {
            fetcher.download(file.urls, part, file.bytes, meter, onProgress)
        } catch (e: IOException) {
            if (!part.exists()) {
                fetcher.download(file.urls, part, file.bytes, meter, onProgress)
            } else {
                throw e
            }
        }
    }

    /** The shared tail of a download and a sideload: dictionary, manifest, move into place. */
    internal fun finish(
        pack: LanguagePack,
        staging: File,
        verified: Map<String, PackStore.PackManifest.Entry>,
    ): PackDownloadResult {
        val source = File(staging, PackCatalogue.DICTIONARY_SOURCE_FILE)
        val dictionary = PackDictionary.fromYaml(source.readText(Charsets.UTF_8))
        if (dictionary.isEmpty()) {
            staging.deleteRecursively()
            return PackDownloadResult.Failed("error_pack_dictionary")
        }
        val dictFile = File(staging, PackCatalogue.DICTIONARY_FILE)
        dictFile.writeText(dictionary.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
        source.delete()

        val entries = LinkedHashMap<String, PackStore.PackManifest.Entry>()
        for ((name, entry) in verified) if (name != PackCatalogue.DICTIONARY_SOURCE_FILE) entries[name] = entry
        entries[PackCatalogue.DICTIONARY_FILE] =
            PackStore.PackManifest.Entry(dictFile.length(), PackStore.sha256(dictFile))
        return if (store.commit(pack, entries)) {
            PackDownloadResult.Installed(pack.id)
        } else {
            PackDownloadResult.Failed("error_pack_write_failed")
        }
    }

    private companion object {
        const val PART = ".part"
    }
}
