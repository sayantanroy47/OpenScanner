// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import app.openscanner.core.model.Document
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

/** One month of the timeline: its documents, newest first. The count is the list's size. */
data class TimelineMonth(
    val month: YearMonth,
    val documents: List<Document>,
) {
    val count: Int get() = documents.size
}

/**
 * The timeline (FR-LIB-011): every live document placed by the month it was scanned, newest month first.
 *
 * It groups on the same date the date filters use ([SearchFilter.ScannedBetween]), so a month on the timeline and the
 * question "scanned in March" always agree about which documents belong to March.
 */
object Timeline {
    /**
     * The months that have documents, newest first. Trashed documents are left out; drafts are the caller's to leave out,
     * because the library's own list is what decides which documents are live.
     */
    fun byMonth(documents: List<Document>, zone: ZoneId): List<TimelineMonth> = documents
        .filterNot { it.isTrashed }
        .groupBy { document -> YearMonth.from(Instant.ofEpochMilli(document.createdAt.toEpochMilliseconds()).atZone(zone)) }
        .map { (month, inMonth) -> TimelineMonth(month, inMonth.sortedByDescending { it.createdAt }) }
        .sortedByDescending { it.month }
}
