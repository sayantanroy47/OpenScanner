// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.versions

import java.util.concurrent.TimeUnit

/** One saved version of a document, as the History screen and the retention policy see it. */
data class VersionRecord(
    val id: String,
    val documentId: String,
    /** The tool that made the snapshot (for example `pdf_edit`, `compress`, `restore`). */
    val tool: String,
    val createdAt: Long,
    val sizeBytes: Long,
)

/**
 * How many versions of each document are kept (FR-LIB-012, phase 5.5). A version beyond [keepLast] is removed, the newest
 * [keepLast] always stay, and when [maxAgeDays] is set a version older than that is removed too, even within [keepLast]. The
 * newest version is never removed, whatever the settings say.
 *
 * [keepLast] must be at least 1 and [maxAgeDays], when set, at least 1. [DEFAULT] keeps the last ten and no age limit.
 */
data class RetentionPolicy(
    val keepLast: Int = DEFAULT_KEEP_LAST,
    val maxAgeDays: Int? = null,
) {
    init {
        require(keepLast in 1..MAX_KEEP_LAST) { "keepLast $keepLast is outside 1..$MAX_KEEP_LAST" }
        require(maxAgeDays == null || maxAgeDays in 1..MAX_AGE_DAYS) { "maxAgeDays $maxAgeDays is outside 1..$MAX_AGE_DAYS" }
    }

    /**
     * The versions of ONE document that the policy removes, given as the document's versions in any order, at time [now] (ms).
     * The result is in the order they should be deleted, oldest first.
     */
    fun victims(versions: List<VersionRecord>, now: Long): List<VersionRecord> {
        if (versions.isEmpty()) return emptyList()
        val newestFirst = versions.sortedByDescending { it.createdAt }
        val newest = newestFirst.first()
        val cutoff = maxAgeDays?.let { now - TimeUnit.DAYS.toMillis(it.toLong()) }
        return newestFirst
            .drop(keepLast)
            .filter { it.id != newest.id }
            .plus(newestFirst.take(keepLast).filter { cutoff != null && it.createdAt < cutoff && it.id != newest.id })
            .distinctBy { it.id }
            .sortedBy { it.createdAt }
    }

    companion object {
        const val DEFAULT_KEEP_LAST: Int = 10
        const val MAX_KEEP_LAST: Int = 500
        const val MAX_AGE_DAYS: Int = 3650

        val DEFAULT = RetentionPolicy()

        /** The bytes the given versions take. The storage cost the Settings screen shows next to the policy. */
        fun storageCost(versions: Collection<VersionRecord>): Long = versions.sumOf { it.sizeBytes }
    }
}
