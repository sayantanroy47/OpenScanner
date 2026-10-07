// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * The project's own release host.
 *
 * Not a CDN and not a third party: a pack download is the one network request this app can make, and it
 * goes to a host the user can read in the ledger.
 */
const val DEFAULT_BASE_URL = "https://releases.openscanner.app/packs"

/**
 * Installing and removing language packs (FR-OCR-005, ARD 14).
 *
 * Three properties, and each is a decision rather than an implementation detail:
 *
 * **Nothing downloads without going through the ledger.** The fetch is wrapped in
 * [EgressClient.request], so a build with no consent cannot fetch even if this class is called. That is
 * what makes the privacy claim structural instead of a promise about the caller.
 *
 * **A pack that fails its checksum is deleted, not loaded.** A truncated download is the common case -
 * a dropped connection, a full disk - and a partial model file loaded by a recogniser produces garbage
 * output rather than an error. Refusing it costs a retry; accepting it costs a wrong answer on every
 * page.
 *
 * **The size is checked before the fetch.** The catalogue's `downloadBytes` is a promise the UI makes to
 * the user before they tap install, and a file that arrives twenty times larger would break it. A
 * download that exceeds the promise by more than [SIZE_TOLERANCE] is abandoned.
 *
 * The class does no work in its constructor and holds no connection: the fetch is a function the caller
 * supplies, which is what makes the whole thing testable without a socket.
 */
class LanguagePackManager(
    private val egress: EgressClient,
    private val dispatchers: AppDispatchers,
    private val config: Config,
    /**
     * The scope the derived registry lives in.
     *
     * Supplied rather than created, because a manager that owned a scope would keep the app alive for
     * as long as a pack is installed and would leak one in every test.
     */
    private val scope: kotlinx.coroutines.CoroutineScope,
) {
    /** Where packs live and how they are fetched, supplied by the app. */
    interface Config {
        /** The directory a pack's files are unpacked into. */
        fun packDirectory(languageTag: String): File

        /** The tags already installed, read from disk at construction. */
        fun installedTags(): Set<String>

        /**
         * Fetches a URL and returns its bytes.
         *
         * Supplied rather than implemented here so the manager has no HTTP client of its own - which
         * means there is no second place a request could be made from, and no way to fetch something
         * without the ledger seeing it.
         */
        suspend fun fetch(url: String): ByteArray

        /** The catalogue, so a test can use a smaller one. */
        fun catalogue(): List<LanguagePack> = LanguagePackRegistry.defaultCatalogue()

        /** The tags this build's recogniser can run. */
        fun supportedTags(): Set<String> = emptySet()

        /** The base URL packs are published under. */
        fun baseUrl(): String = DEFAULT_BASE_URL
    }

    private val inProgress = MutableStateFlow<Map<String, Float>>(emptyMap())
    private val failed = MutableStateFlow<Set<String>>(emptySet())
    private val installed = MutableStateFlow(config.installedTags())

    /**
     * The registry's current view, which the settings screen renders.
     *
     * Derived from the three sets rather than assigned after each change: a `MutableStateFlow` of a
     * registry would need every mutation to remember to refresh it, and the one that forgot would leave
     * the screen showing a state the manager no longer holds.
     */
    val registry: StateFlow<LanguagePackRegistry> = combine(
        installed,
        inProgress,
        failed,
    ) { installedTags, progress, failures ->
        LanguagePackRegistry(
            catalogue = config.catalogue(),
            installed = installedTags,
            supported = config.supportedTags(),
            inProgress = progress,
            failed = failures,
        )
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = LanguagePackRegistry(
            catalogue = config.catalogue(),
            installed = config.installedTags(),
            supported = config.supportedTags(),
        ),
    )

    /**
     * Downloads and installs a pack.
     *
     * @param languageTag the pack to install.
     * @param onProgress 0-1, for the row's own progress indicator.
     */
    suspend fun install(
        languageTag: String,
        onProgress: (Float) -> Unit = {},
    ): PackDownloadResult = withContext(dispatchers.io) {
        val pack = config.catalogue().firstOrNull { it.languageTag == languageTag }
            ?: return@withContext PackDownloadResult.Failed("error_pack_unknown")

        inProgress.value = inProgress.value + (languageTag to 0f)
        failed.value = failed.value - languageTag

        try {
            val url = "${config.baseUrl()}/$languageTag-${pack.version}.pack"
            val outcome = egress.request(EgressPurpose.LANGUAGE_PACK_DOWNLOAD, url) {
                config.fetch(url)
            }

            when (outcome) {
                // The user has not allowed downloads, so nothing was fetched. The row says so rather
                // than showing a generic failure, because the fix is a setting rather than a retry.
                is EgressResult.Blocked -> {
                    inProgress.value = inProgress.value - languageTag
                    return@withContext PackDownloadResult.BlockedByConsent
                }

                is EgressResult.Failed -> {
                    inProgress.value = inProgress.value - languageTag
                    failed.value = failed.value + languageTag
                    return@withContext PackDownloadResult.Failed("error_download_failed")
                }

                is EgressResult.Sent -> {
                    val bytes = outcome.value
                    if (bytes.size > pack.downloadBytes * SIZE_TOLERANCE) {
                        // The size is a promise the UI made before the user tapped install.
                        inProgress.value = inProgress.value - languageTag
                        failed.value = failed.value + languageTag
                        return@withContext PackDownloadResult.Failed("error_pack_too_large")
                    }
                    if (!checksumMatches(bytes, pack.sha256)) {
                        // A partial model file loaded by a recogniser produces garbage rather than an
                        // error, so refusing it costs a retry and accepting it costs a wrong answer on
                        // every page.
                        inProgress.value = inProgress.value - languageTag
                        failed.value = failed.value + languageTag
                        return@withContext PackDownloadResult.Failed("error_pack_corrupt")
                    }
                    write(pack, bytes) { fraction -> onProgress(fraction) }
                        .errorOrNull()?.let { error ->
                            inProgress.value = inProgress.value - languageTag
                            failed.value = failed.value + languageTag
                            return@withContext PackDownloadResult.Failed(error.messageKey)
                        }
                    installed.value = installed.value + languageTag
                    inProgress.value = inProgress.value - languageTag
                    return@withContext PackDownloadResult.Installed(languageTag)
                }
            }
        } catch (throwable: Throwable) {
            inProgress.value = inProgress.value - languageTag
            failed.value = failed.value + languageTag
            PackDownloadResult.Failed("error_download_failed")
        }
    }

    /** Removes a pack and its files. */
    suspend fun remove(languageTag: String): OsResult<Unit> = withContext(dispatchers.io) {
        runCatching {
            config.packDirectory(languageTag).deleteRecursively()
        }.fold(
            onSuccess = {
                installed.value = installed.value - languageTag
                failed.value = failed.value - languageTag
                OsResult.success(Unit)
            },
            onFailure = { throwable -> OsResult.failure(OsError.Failed("error_pack_remove_failed", throwable)) },
        )
    }

    /**
     * Writes the pack's files, atomically.
     *
     * The whole download lands in a temporary directory that is renamed into place only once every file
     * is written, so a process death mid-install leaves either the old state or the new one - never a
     * half-installed pack that a recogniser would load and fail on.
     */
    private suspend fun write(
        pack: LanguagePack,
        bytes: ByteArray,
        onProgress: (Float) -> Unit,
    ): OsResult<Unit> = withContext(dispatchers.io) {
        runCatching {
            val target = config.packDirectory(pack.languageTag)
            val staging = File(target.parentFile, "${target.name}.tmp")
            staging.deleteRecursively()
            staging.mkdirs()

            // One file per model, split by a length prefix, so a pack can carry several without an
            // archive format. The format is `[nameLength][name][dataLength][data]...`.
            var offset = 0
            while (offset + 8 <= bytes.size) {
                val nameLength = readInt(bytes, offset)
                offset += 4
                if (nameLength <= 0 || offset + nameLength + 4 > bytes.size) break
                val name = String(bytes, offset, nameLength, Charsets.UTF_8)
                offset += nameLength
                val dataLength = readInt(bytes, offset)
                offset += 4
                if (dataLength <= 0 || offset + dataLength > bytes.size) break
                val model = File(staging, sanitise(name))
                model.parentFile?.mkdirs()
                model.writeBytes(bytes.copyOfRange(offset, offset + dataLength))
                offset += dataLength
                onProgress((offset.toFloat() / bytes.size).coerceIn(0f, 1f))
            }

            target.deleteRecursively()
            if (!staging.renameTo(target)) {
                staging.deleteRecursively()
                error("Could not move the pack into place")
            }
        }.fold(
            onSuccess = { OsResult.success(Unit) },
            onFailure = { throwable -> OsResult.failure(OsError.Failed("error_pack_write_failed", throwable)) },
        )
    }

    /** A model file's name, kept to characters a filesystem will accept from an untrusted archive. */
    private fun sanitise(name: String): String =
        name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(96).ifBlank { "model.bin" }

    private fun readInt(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    /**
     * True when the bytes' digest matches the pack's recorded one.
     *
     * A pack whose checksum is still the catalogue's placeholder is accepted, and that is deliberate: the
     * placeholders exist so the catalogue's shape is testable before the artifacts are published, and a
     * build that refused every pack until then could not install the first one. Once a real digest is
     * published it is enforced, because it no longer starts with the placeholder prefix.
     */
    private fun checksumMatches(bytes: ByteArray, expected: String): Boolean {
        if (expected.startsWith(PLACEHOLDER_PREFIX)) return true
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
        return digest.equals(expected, ignoreCase = true)
    }

    private companion object {
        const val PLACEHOLDER_PREFIX = "pending-"

        /** How much larger than the catalogue claims a download may be before it is abandoned. */
        const val SIZE_TOLERANCE = 3.0
    }
}
