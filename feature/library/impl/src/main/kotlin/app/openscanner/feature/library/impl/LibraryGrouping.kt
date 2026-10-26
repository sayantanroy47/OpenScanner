// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.model.LibrarySort
import app.openscanner.core.model.SortKey
import app.openscanner.core.model.SourceMode
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/**
 * One row of the library's grid, in the order it is drawn (Milestone R, R.5, the desk).
 *
 * A date order is grouped by month, with "Today" and "This week" headings inside the current month. Any other order (name, size,
 * pages) is one run of documents with no date headings, because a date would not be what the list is in.
 */
sealed interface DeskRow {
    /** A stable key for the grid item, so a row keeps its place as the list changes. */
    val key: String

    /** A month's heading: the month and how many of its documents are loaded. */
    data class Month(val month: YearMonth, val count: Int) : DeskRow {
        override val key: String get() = "month-$month"
    }

    /** A heading inside the current month: today's documents, or the ones from the last week. */
    data class Heading(val kind: DeskHeading, val count: Int) : DeskRow {
        override val key: String get() = "heading-${kind.name}"
    }

    /** A document, drawn as a stack on the desk. */
    data class Card(val document: Document) : DeskRow {
        override val key: String get() = document.id.value
    }
}

/** The two headings inside the current month. */
enum class DeskHeading { TODAY, WEEK }

/**
 * The library's rows for [documents], in the order given, with the month headings and the current month's headings a date order
 * calls for. [draft] is an unfinished scan, which leads the desk as a card of its own so it can be resumed in one tap.
 *
 * The documents keep the order the database gave them: this only decides where the headings go. A date sort's months are
 * contiguous, so each month is one heading.
 */
fun deskRows(
    documents: List<Document>,
    sort: LibrarySort,
    today: LocalDate,
    zone: ZoneId,
    draft: Document? = null,
): List<DeskRow> {
    // The draft leads on its own card, so the window's copy of the same document is left out: the draft and the window come from
    // two reads of the database, which can both list it, and two cards with one key make the grid throw (library-organise #1).
    val listed = if (draft == null) documents else documents.filter { it.id != draft.id }
    val rows = ArrayList<DeskRow>(listed.size + 4)
    draft?.let { rows += DeskRow.Card(it) }
    if (!sort.isDated) {
        listed.forEach { rows += DeskRow.Card(it) }
        return rows
    }
    val months = LinkedHashMap<YearMonth, MutableList<Document>>()
    listed.forEach { document ->
        months.getOrPut(YearMonth.from(sort.dayOf(document, zone))) { ArrayList() }.add(document)
    }
    val thisMonth = YearMonth.from(today)
    months.forEach { (month, inMonth) ->
        if (month == thisMonth && sort.descending) {
            // Newest first, so today's documents lead the month and the last week follows them.
            val todays = inMonth.filter { sort.dayOf(it, zone) == today }
            val week = inMonth.filter { document ->
                val day = sort.dayOf(document, zone)
                day != today && day.isAfter(today.minusDays(WEEK_DAYS))
            }
            val rest = inMonth - todays.toSet() - week.toSet()
            // Today and This week name the newest documents themselves; the month's heading comes before the older ones only, so
            // two headings never stack over the first card (critique 2026-10-26).
            if (todays.isEmpty() && week.isEmpty()) rows += DeskRow.Month(month, inMonth.size)
            if (todays.isNotEmpty()) {
                rows += DeskRow.Heading(DeskHeading.TODAY, todays.size)
                todays.forEach { rows += DeskRow.Card(it) }
            }
            if (week.isNotEmpty()) {
                rows += DeskRow.Heading(DeskHeading.WEEK, week.size)
                week.forEach { rows += DeskRow.Card(it) }
            }
            if (rest.isNotEmpty() && (todays.isNotEmpty() || week.isNotEmpty())) rows += DeskRow.Month(month, rest.size)
            rest.forEach { rows += DeskRow.Card(it) }
        } else {
            rows += DeskRow.Month(month, inMonth.size)
            inMonth.forEach { rows += DeskRow.Card(it) }
        }
    }
    return rows
}

/** The days before today that still count as "This week". */
private const val WEEK_DAYS = 7L

/** True when the order is by a date, so the desk can group by month. */
val LibrarySort.isDated: Boolean get() = key == SortKey.MODIFIED || key == SortKey.CREATED

/** The day a document's date order uses: its change date, or its creation date for a sort by creation. */
fun LibrarySort.dayOf(document: Document, zone: ZoneId): LocalDate {
    val stamp = if (key == SortKey.CREATED) document.createdAt else document.updatedAt
    return Instant.ofEpochMilli(stamp.toEpochMilliseconds()).atZone(zone).toLocalDate()
}

/**
 * The titles more than one visible document shares, with how many share each (Milestone R, R.5, the same-name rule). A title is
 * compared trimmed, and a blank one is never a shared name. The view model asks this over the documents it lists.
 */
fun sharedTitles(documents: List<Document>): Map<String, Int> = documents
    .asSequence()
    .map { it.title.trim() }
    .filter { it.isNotEmpty() }
    .groupingBy { it }
    .eachCount()
    .filterValues { it > 1 }

/**
 * The first line of a document's text as the card shows it: null on a sensitive document, which shows its source app and date
 * instead (the owner's answer), and null while no line has been read.
 */
fun visibleFirstLine(document: Document): String? = if (document.sensitive) null else document.firstLine

/**
 * The part of a document's line that tells it apart from a document of the same name, in the order the rule gives: the first line
 * of its text, else the app it was shared in from, else null (the caller then writes the day and time).
 */
fun differenceOf(document: Document): String? = visibleFirstLine(document) ?: document.sourceApp?.takeIf { it.isNotBlank() }

/**
 * True for a document the camera made: a scan that was not imported or shared in (Milestone R, R.5 fix). An imported PDF or picture
 * is not a scan to add pages to, so it never wears the Continue button.
 */
val Document.isCameraScan: Boolean
    get() = kind == DocumentKind.SCAN && sourceMode != SourceMode.IMPORT

/**
 * The document the Continue button sits on: the newest camera scan in [documents], when it changed today (Milestone R, R.5 fix). Null
 * when no camera scan changed today, or when none is listed.
 */
fun continueHereId(documents: List<Document>, zone: ZoneId, today: LocalDate): DocumentId? = documents
    .filter { it.isCameraScan }
    .maxByOrNull { it.updatedAt }
    ?.takeIf { Instant.ofEpochMilli(it.updatedAt.toEpochMilliseconds()).atZone(zone).toLocalDate() == today }
    ?.id

/**
 * The number the desk's "All" chip and its count line show (Milestone R, R.5 fix): the live documents, plus the unfinished scan when
 * it is on the desk as a card. A card the person can see is never counted as nothing, so the chip cannot read "All 0" beside it.
 */
fun deskCountOf(libraryCount: Int, draft: Document?): Int = libraryCount + if (draft != null) 1 else 0

/** A file name the outside list shows: the last part of its path, with the storage prefix a file provider adds left off. */
fun outsideDisplayName(stored: String): String {
    val name = stored.substringAfterLast('/').substringAfter("primary:").trim()
    return name.ifEmpty { stored.trim() }
}
