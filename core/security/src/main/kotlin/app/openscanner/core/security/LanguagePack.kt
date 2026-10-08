// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

/**
 * One file of a pack, with everything needed to fetch it and to know it is the right one (FR-OCR-005, ARD 14).
 *
 * The hash and the size are **the file's own**, computed from the published artefact by
 * `tools/ocr/fetch_pack_catalogue.py`, and the URL pins the repository commit it was computed from. A file that does not
 * match both is refused, so a changed upstream, a truncated download and a tampered mirror all fail the same safe way.
 */
data class PackFile(
    /** The name the file is kept under on the device. */
    val name: String,
    /** Where to fetch it, most trusted first. Every host is only a courier: the [sha256] decides what is accepted. */
    val urls: List<String>,
    /** Lower-case hex SHA-256 of the file. */
    val sha256: String,
    val bytes: Long,
)

/**
 * A language pack: the recognition model for one script (FR-OCR-005, ARD 14).
 *
 * PaddleOCR's recognisers are trained per **script**, not per language - the Cyrillic model reads Russian and Ukrainian -
 * so a pack is a script and lists the languages it reads. It is described by data, not an enum, so the catalogue can
 * change without a release, and so what is installed and what is available are the same kind of value.
 */
data class LanguagePack(
    /** A stable id, also the directory name: `cyrillic`, `chinese`. */
    val id: String,
    val script: Script,
    /** The BCP-47 language subtags this pack's recogniser reads (`ru`, `uk`, `zh`, `ja`). */
    val languageTags: List<String>,
    /** What to download; empty for a pack that ships inside the app. */
    val files: List<PackFile>,
    /** The licence of the model, shown wherever the pack is listed. */
    val license: String = "Apache-2.0",
    /** True for a pack that is part of the app and needs no download (Latin). */
    val bundled: Boolean = false,
    /** The version, so a newer pack replaces an older one instead of sitting beside it. */
    val version: Int = 1,
) {
    /** The size of the download, which the UI shows before the person commits. */
    val downloadBytes: Long get() = files.sumOf { it.bytes }

    /** True when the pack is small enough to install without asking, which the UI acts on. */
    val isSmall: Boolean get() = downloadBytes <= SMALL_PACK_BYTES

    /** True when this pack reads [languageTag] (`ru`, `zh-Hans`, `pt-BR`): only the language subtag counts. */
    fun reads(languageTag: String): Boolean = languageOf(languageTag) in languageTags

    companion object {
        /** 8 MB: above this the UI asks before downloading, because a person on mobile data cares. */
        const val SMALL_PACK_BYTES = 8L * 1024 * 1024

        /** `pt-BR` and `pt_BR` and `PT` are all `pt`. */
        fun languageOf(tag: String): String = tag.substringBefore('-').substringBefore('_').lowercase()
    }
}

/** The writing system a pack recognises. */
enum class Script {
    LATIN,
    CYRILLIC,
    GREEK,
    ARABIC,
    DEVANAGARI,
    TAMIL,
    TELUGU,
    THAI,
    KOREAN,

    /** Chinese (simplified and traditional) and Japanese, which one model reads together. */
    CJK,
}

/** Whether a pack is on the device. */
enum class PackState {
    /** Not installed and not downloading. */
    AVAILABLE,

    /** Being downloaded; [LanguagePackStatus.progress] says how far. */
    DOWNLOADING,

    /** On the device and usable. */
    INSTALLED,

    /** The download failed; the UI offers a retry rather than a dead end. */
    FAILED,

    /**
     * Installed, but the recogniser in this build cannot run it.
     *
     * The honest state: the model is on the device and nothing can use it. It is distinct from [INSTALLED] because
     * telling a person their language is ready when it is not is worse than telling them it is not.
     */
    UNSUPPORTED,
}

/** A pack and where it stands. */
data class LanguagePackStatus(
    val pack: LanguagePack,
    val state: PackState,
    /** 0-1 while downloading. */
    val progress: Float = 0f,
    val errorKey: String? = null,
)

/**
 * The catalogue and the installed set (FR-OCR-005).
 *
 * The registry holds no I/O: it is given the ids installed and answers questions about them. The downloading is
 * [LanguagePackManager]'s job, which is where the egress ledger and the filesystem are. The split is what makes "which
 * languages can this device read" answerable without touching a disk - which the language picker needs on every frame
 * it recomposes.
 */
class LanguagePackRegistry(
    /** Every pack the project publishes. */
    private val catalogue: List<LanguagePack>,
    /** The ids installed on this device. */
    private val installed: Set<String>,
    /** The pack ids this build's recogniser can run. Empty means "whatever it ships with". */
    private val supported: Set<String> = emptySet(),
    /** Pack ids currently downloading, with their progress. */
    private val inProgress: Map<String, Float> = emptyMap(),
    /** Pack ids whose download failed. */
    private val failed: Set<String> = emptySet(),
) {
    /** The catalogue with every pack's state resolved. */
    fun statuses(): List<LanguagePackStatus> = catalogue.map { pack ->
        LanguagePackStatus(
            pack = pack,
            state = stateOf(pack.id),
            progress = inProgress[pack.id] ?: 0f,
            errorKey = if (failed.contains(pack.id)) "error_download_failed" else null,
        )
    }

    /** Every pack that is on the device and usable. */
    fun usable(): List<LanguagePack> = catalogue.filter { stateOf(it.id) == PackState.INSTALLED }

    /** The language subtags a recogniser can be asked for: those of the usable packs, in catalogue order. */
    fun recognitionTags(): List<String> = usable().flatMap { it.languageTags }

    /** The total size of what is installed beyond the app itself, which the storage line reports. */
    fun installedBytes(): Long = catalogue
        .filter { !it.bundled && installed.contains(it.id) }
        .sumOf { it.downloadBytes }

    /** The packs a person could install, largest first so the big ones are visible before committing. */
    fun available(): List<LanguagePack> = catalogue
        .filter { !it.bundled && !installed.contains(it.id) }
        .sortedByDescending { it.downloadBytes }

    fun stateOf(packId: String): PackState {
        val pack = catalogue.firstOrNull { it.id == packId } ?: return PackState.AVAILABLE
        return when {
            inProgress.containsKey(packId) -> PackState.DOWNLOADING

            failed.contains(packId) -> PackState.FAILED

            !pack.bundled && !installed.contains(packId) -> PackState.AVAILABLE

            // A pack can only be usable if the recogniser can run it. Empty `supported` means it decides for itself.
            supported.isEmpty() || supported.contains(packId) -> PackState.INSTALLED

            else -> PackState.UNSUPPORTED
        }
    }

    /** The pack that reads [languageTag], or null when none does (Hebrew has no PaddleOCR model). */
    fun packFor(languageTag: String): LanguagePack? = catalogue.firstOrNull { it.reads(languageTag) }

    /** True when at least one pack is usable, which is what the OCR feature is gated on. */
    val hasUsablePack: Boolean get() = usable().isNotEmpty()

    /**
     * The languages to read with, from the phone's own, most preferred first (FR-OCR-002).
     *
     * Each locale is looked up in the catalogue and kept when its pack is usable. English is appended last because the
     * Latin pack is bundled and always there: a phone set to a language this device cannot read yet should still read
     * the Latin text on its pages, not nothing.
     */
    fun defaultFor(locales: List<String>): List<String> {
        val usableTags = usable().flatMap { it.languageTags }.toSet()
        val wanted = locales.map { LanguagePack.languageOf(it) }.filter { it in usableTags }.distinct()
        return (wanted + "en").distinct()
    }

    /** A copy with different installed, in-progress or failed sets; the manager builds these. */
    fun with(
        installed: Set<String> = this.installed,
        inProgress: Map<String, Float> = this.inProgress,
        failed: Set<String> = this.failed,
    ): LanguagePackRegistry = LanguagePackRegistry(catalogue, installed, supported, inProgress, failed)
}

/** The result of a download, for the UI to report. */
sealed interface PackDownloadResult {
    data class Installed(val packId: String) : PackDownloadResult

    /** The person's consent does not cover downloads, so nothing was fetched. */
    data object BlockedByConsent : PackDownloadResult

    /** A file did not match its recorded hash or size, so the pack was refused rather than loaded. */
    data object ChecksumMismatch : PackDownloadResult

    data class Failed(val reasonKey: String) : PackDownloadResult
}
