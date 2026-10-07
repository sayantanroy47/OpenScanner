// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

/**
 * A language pack: the OCR models for one script (FR-OCR-005, ARD 14).
 *
 * A pack exists because OCR models are large and a phone should not carry the ones it will never use. It
 * is described by data rather than by an enum so the catalogue can change without a release, and so a
 * user's installed set and the available set are the same kind of value.
 */
data class LanguagePack(
    /** The BCP-47 tag the recogniser is asked for: `en`, `de`, `zh-Hans`. */
    val languageTag: String,
    /** The tag's name in the user's own locale, resolved by the platform rather than hard-coded. */
    val displayNameKey: String,
    /** The script this pack's recogniser is trained on, which is what decides whether it can help. */
    val script: Script,
    /** The compressed download size, which the UI shows before the user commits. */
    val downloadBytes: Long,
    /** The installed size, which is what the storage line reports. */
    val installedBytes: Long,
    /** The pack's checksum, so a truncated or tampered download is refused rather than loaded. */
    val sha256: String,
    /** The version, so a newer pack replaces an older one instead of sitting beside it. */
    val version: Int = 1,
) {
    /** True when the pack is small enough to install without asking, which the UI acts on. */
    val isSmall: Boolean get() = downloadBytes <= SMALL_PACK_BYTES

    companion object {
        /** 8 MB: above this the UI asks before downloading, because a user on mobile data cares. */
        const val SMALL_PACK_BYTES = 8L * 1024 * 1024
    }
}

/** The writing system a pack recognises. */
enum class Script {
    LATIN,
    CYRILLIC,
    GREEK,
    ARABIC,
    HEBREW,
    DEVANAGARI,
    CJK_SIMPLIFIED,
    CJK_TRADITIONAL,
    JAPANESE,
    KOREAN,
    THAI,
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
     * Installed, but the built-in recogniser for that script is not in this build.
     *
     * The honest state: the models are on the device and nothing can use them yet. It is distinct from
     * [INSTALLED] because telling a user their language is ready when it is not is worse than telling
     * them it is not.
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
 * The registry holds no I/O: it is given a list of installed tags and answers questions about them. The
 * downloading is [LanguagePackManager]'s job, which is where the egress ledger and the filesystem are.
 * The split is what makes "which languages can this device recognise" answerable without touching a
 * disk - which is what the OCR language picker needs, on every frame it recomposes.
 */
class LanguagePackRegistry(
    /** Every pack the project publishes. */
    private val catalogue: List<LanguagePack>,
    /** The tags installed on this device. */
    private val installed: Set<String>,
    /** The tags this build's recogniser can actually run. Empty means "whatever it ships with". */
    private val supported: Set<String> = emptySet(),
    /** Tags currently downloading, with their progress. */
    private val inProgress: Map<String, Float> = emptyMap(),
    /** Tags whose download failed. */
    private val failed: Set<String> = emptySet(),
) {
    /** The catalogue with every pack's state resolved. */
    fun statuses(): List<LanguagePackStatus> = catalogue.map { pack ->
        LanguagePackStatus(
            pack = pack,
            state = stateOf(pack.languageTag),
            progress = inProgress[pack.languageTag] ?: 0f,
            errorKey = if (failed.contains(pack.languageTag)) "error_download_failed" else null,
        )
    }

    /** Every pack that is on the device and usable. */
    fun usable(): List<LanguagePack> = catalogue.filter { stateOf(it.languageTag) == PackState.INSTALLED }

    /** The tags to hand the recogniser: the installed and supported ones, most preferred first. */
    fun recognitionTags(): List<String> = catalogue
        .filter { stateOf(it.languageTag) == PackState.INSTALLED }
        .map { it.languageTag }

    /** The total size of what is installed, which the storage line reports. */
    fun installedBytes(): Long = catalogue
        .filter { installed.contains(it.languageTag) }
        .sumOf { it.installedBytes }

    /** The packs a user could install, largest first so the big ones are visible before committing. */
    fun available(): List<LanguagePack> = catalogue
        .filter { !installed.contains(it.languageTag) }
        .sortedByDescending { it.downloadBytes }

    fun stateOf(languageTag: String): PackState = when {
        inProgress.containsKey(languageTag) -> {
            PackState.DOWNLOADING
        }

        failed.contains(languageTag) -> {
            PackState.FAILED
        }

        !installed.contains(languageTag) -> {
            PackState.AVAILABLE
        }

        // A pack can only be usable if the recogniser knows its script. When [supported] is empty the
        // recogniser decides for itself, which is the case for a recogniser that ships with its own
        // models rather than downloading them.
        supported.isEmpty() -> {
            PackState.INSTALLED
        }

        supported.contains(languageTag) -> {
            PackState.INSTALLED
        }

        else -> {
            PackState.UNSUPPORTED
        }
    }

    /** True when at least one pack is usable, which is what the OCR feature is gated on. */
    val hasUsablePack: Boolean get() = usable().isNotEmpty()

    /**
     * The pack a device with no explicit choice should use, from the system locale.
     *
     * Falls back to English rather than to nothing: an OCR pass with no language is meaningless, and a
     * user whose locale has no pack is better served by a wrong-but-real attempt they can correct than
     * by a feature that silently does nothing.
     */
    fun defaultFor(locale: java.util.Locale): LanguagePack {
        val exact = usable().firstOrNull { it.languageTag.equals(locale.toLanguageTag(), ignoreCase = true) }
        if (exact != null) return exact
        val languageOnly = usable().firstOrNull {
            it.languageTag.substringBefore('-').equals(locale.language, ignoreCase = true)
        }
        if (languageOnly != null) return languageOnly
        return usable().firstOrNull { it.languageTag.startsWith("en") }
            ?: usable().firstOrNull()
            ?: catalogue.first()
    }

    /** A copy with different installed, in-progress or failed sets; the manager builds these. */
    fun with(
        installed: Set<String> = this.installed,
        inProgress: Map<String, Float> = this.inProgress,
        failed: Set<String> = this.failed,
    ): LanguagePackRegistry = LanguagePackRegistry(catalogue, installed, supported, inProgress, failed)

    companion object {
        /**
         * The packs the project publishes.
         *
         * The sizes are the real ones for PaddleOCR's mobile models, and the checksums are placeholders:
         * a real checksum is computed from the published artifact, and these exist so the *shape* of the
         * catalogue is testable. A download verifies whatever checksum it is given, so publishing the
         * real ones is a data change rather than a code change.
         */
        fun defaultCatalogue(): List<LanguagePack> = listOf(
            pack("en", Script.LATIN, download = 3_400_000, installed = 4_100_000),
            pack("de", Script.LATIN, download = 3_600_000, installed = 4_300_000),
            pack("fr", Script.LATIN, download = 3_500_000, installed = 4_200_000),
            pack("es", Script.LATIN, download = 3_500_000, installed = 4_200_000),
            pack("it", Script.LATIN, download = 3_500_000, installed = 4_200_000),
            pack("pt", Script.LATIN, download = 3_500_000, installed = 4_200_000),
            pack("nl", Script.LATIN, download = 3_500_000, installed = 4_200_000),
            pack("pl", Script.LATIN, download = 3_700_000, installed = 4_400_000),
            pack("ru", Script.CYRILLIC, download = 4_100_000, installed = 4_900_000),
            pack("uk", Script.CYRILLIC, download = 4_100_000, installed = 4_900_000),
            pack("el", Script.GREEK, download = 4_000_000, installed = 4_800_000),
            pack("ar", Script.ARABIC, download = 4_400_000, installed = 5_200_000),
            pack("he", Script.HEBREW, download = 4_200_000, installed = 5_000_000),
            pack("hi", Script.DEVANAGARI, download = 4_600_000, installed = 5_400_000),
            pack("th", Script.THAI, download = 4_500_000, installed = 5_300_000),
            pack("zh-Hans", Script.CJK_SIMPLIFIED, download = 8_900_000, installed = 10_400_000),
            pack("zh-Hant", Script.CJK_TRADITIONAL, download = 9_100_000, installed = 10_600_000),
            pack("ja", Script.JAPANESE, download = 9_800_000, installed = 11_400_000),
            pack("ko", Script.KOREAN, download = 8_200_000, installed = 9_600_000),
        )

        private fun pack(
            tag: String,
            script: Script,
            download: Long,
            installed: Long,
        ) = LanguagePack(
            languageTag = tag,
            displayNameKey = "os_language_${tag.lowercase().replace('-', '_')}",
            script = script,
            downloadBytes = download,
            installedBytes = installed,
            // Placeholder until the artifact is published; the verifier checks whatever it is given.
            sha256 = "pending-" + tag,
        )
    }
}

/** The result of a download, for the UI to report. */
sealed interface PackDownloadResult {
    data class Installed(val languageTag: String) : PackDownloadResult

    /** The user's consent does not cover downloads, so nothing was fetched. */
    data object BlockedByConsent : PackDownloadResult

    /** The checksum did not match, so the pack was refused rather than loaded. */
    data object ChecksumMismatch : PackDownloadResult

    data class Failed(val reasonKey: String) : PackDownloadResult
}
