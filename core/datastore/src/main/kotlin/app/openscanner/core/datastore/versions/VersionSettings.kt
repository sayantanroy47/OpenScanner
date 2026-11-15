// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.datastore.versions

import app.openscanner.core.datastore.ValidatedSettings
import kotlinx.serialization.Serializable

/**
 * How many earlier versions of each document are kept (FR-LIB-012, phase 5.5), as the person chose them in Settings.
 *
 * The values are plain numbers so this schema has no dependency on `core:data`, which turns them into a `RetentionPolicy`
 * (see `VersionSettingsPolicy`). An unknown or out-of-range [keep] from a newer build is clamped there rather than failing.
 */
@Serializable
data class VersionSettings(
    /** The number of newest versions kept per document: one of [KEEP_CHOICES], or [KEEP_ALL]. */
    val keep: Int = DEFAULT_KEEP,
    /** When true, a version older than [AGE_LIMIT_DAYS] days is removed too, even when it is one of the newest [keep]. */
    val removeOlderThanAgeLimit: Boolean = false,
) : ValidatedSettings<VersionSettings> {
    /** A [keep] that no Settings row offers (a restored or edited file) reads as the default count (R12a-005). */
    override fun validated(): VersionSettings =
        if (isOffered(keep)) this else copy(keep = DEFAULT_KEEP)

    companion object {
        /** The number of versions kept before this setting existed, so an upgrade changes nothing. */
        const val DEFAULT_KEEP: Int = 10

        /** The counts the Settings row offers: the last 5, 10, 25 or 50 versions. */
        val KEEP_CHOICES: List<Int> = listOf(5, 10, 25, 50)

        /**
         * "All": every version is kept by count. Stored as the most the policy will keep, which is the same ceiling
         * `RetentionPolicy.MAX_KEEP_LAST` sets in `core:data`; a test there checks the two agree.
         */
        const val KEEP_ALL: Int = 500

        /** The age, in days, the "older than" toggle removes versions beyond. */
        const val AGE_LIMIT_DAYS: Int = 30

        val Default = VersionSettings()

        /** True when [count] is one of the values the Settings row can store. */
        fun isOffered(count: Int): Boolean = count in KEEP_CHOICES || count == KEEP_ALL
    }
}
