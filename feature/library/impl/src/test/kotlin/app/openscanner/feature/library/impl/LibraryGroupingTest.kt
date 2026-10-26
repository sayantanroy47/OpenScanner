// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.LibrarySort
import app.openscanner.core.model.SortKey
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.time.Instant

/** The desk's rules (Milestone R, R.5): month headings, the Today and This week headings, the same-name rule and the card's lines. */
class LibraryGroupingTest {
    private val zone: ZoneId = ZoneId.of("UTC")
    private val today: LocalDate = LocalDate.of(2026, 10, 20)

    private fun at(day: LocalDate, hour: Int = 9): Instant =
        Instant.fromEpochMilliseconds(LocalDateTime.of(day, java.time.LocalTime.of(hour, 0)).atZone(zone).toInstant().toEpochMilli())

    private fun doc(
        id: String,
        title: String = id,
        updated: Instant = Instant.parse("2026-10-14T09:00:00Z"),
        created: Instant = updated,
        firstLine: String? = null,
        sensitive: Boolean = false,
        sourceApp: String? = null,
    ) = Document(
        id = DocumentId(id),
        title = title,
        createdAt = created,
        updatedAt = updated,
        firstLine = firstLine,
        sensitive = sensitive,
        sourceApp = sourceApp,
    )

    private val byDate = LibrarySort(key = SortKey.MODIFIED, descending = true)

    @Test
    fun aDateOrderIsGroupedByMonthWithTodayAndThisWeekInsideTheCurrentMonth() {
        val documents = listOf(
            doc("a", updated = at(LocalDate.of(2026, 10, 20), hour = 10)),
            doc("b", updated = at(LocalDate.of(2026, 10, 17))),
            doc("c", updated = at(LocalDate.of(2026, 10, 2))),
            doc("d", updated = at(LocalDate.of(2026, 9, 28))),
        )
        val rows = deskRows(documents, byDate, today, zone)
        // Today and This week lead without the month's heading above them (critique 2026-10-26).
        assertThat(rows.map { it.key }).containsExactly(
            "heading-TODAY",
            "a",
            "heading-WEEK",
            "b",
            "month-2026-10",
            "c",
            "month-2026-09",
            "d",
        ).inOrder()
        assertThat(rows.first()).isEqualTo(DeskRow.Heading(DeskHeading.TODAY, 1))
    }

    @Test
    fun anAscendingDateOrderHasMonthsButNoTodayOrWeekHeadings() {
        val documents = listOf(
            doc("d", updated = at(LocalDate.of(2026, 9, 28))),
            doc("c", updated = at(LocalDate.of(2026, 10, 2))),
            doc("a", updated = at(LocalDate.of(2026, 10, 20))),
        )
        val rows = deskRows(documents, LibrarySort(SortKey.MODIFIED, descending = false), today, zone)
        assertThat(rows.filterIsInstance<DeskRow.Heading>()).isEmpty()
        assertThat(rows.filterIsInstance<DeskRow.Month>().map { it.month.toString() })
            .containsExactly("2026-09", "2026-10").inOrder()
    }

    @Test
    fun aNameOrderHasNoMonthsAtAll() {
        val documents = listOf(doc("a", updated = at(LocalDate.of(2026, 10, 20))), doc("b", updated = at(LocalDate.of(2025, 1, 3))))
        val rows = deskRows(documents, LibrarySort(SortKey.NAME, descending = false), today, zone)
        assertThat(rows).containsExactly(DeskRow.Card(documents[0]), DeskRow.Card(documents[1])).inOrder()
    }

    @Test
    fun anUnfinishedScanLeadsTheDeskAsACardOfItsOwn() {
        val draft = doc("draft", updated = at(LocalDate.of(2026, 10, 20), hour = 11))
        val rows = deskRows(listOf(doc("a", updated = at(LocalDate.of(2026, 10, 19)))), byDate, today, zone, draft = draft)
        assertThat(rows.first()).isEqualTo(DeskRow.Card(draft))
    }

    @Test
    fun aDocumentCreatedOnADifferentDayStillGroupsByItsChangeDateForTheDefaultOrder() {
        val sort = LibrarySort(key = SortKey.CREATED, descending = true)
        val made = doc("made", updated = at(LocalDate.of(2026, 10, 2)), created = at(LocalDate.of(2026, 9, 1)))
        val rows = deskRows(listOf(made), sort, today, zone)
        assertThat(rows).contains(DeskRow.Month(java.time.YearMonth.of(2026, 9), 1))
    }

    @Test
    fun aTitleTwoOrMoreListedDocumentsShareIsReportedWithItsCount() {
        val shared = sharedTitles(
            listOf(
                doc("1", title = "rental-form"),
                doc("2", title = " rental-form "),
                doc("3", title = "rental-form"),
                doc("4", title = "Invoice"),
                doc("5", title = "   "),
                doc("6", title = "   "),
            ),
        )
        assertThat(shared).containsExactly("rental-form", 3)
    }

    @Test
    fun aSensitiveDocumentHidesItsFirstLineAndAnOrdinaryOneShowsIt() {
        val ordinary = doc("a", firstLine = "Lidl, Oranienstraße 12")
        val sensitive = doc("b", firstLine = "Passport no. X1234567", sensitive = true, sourceApp = "Genius Scan")
        assertThat(visibleFirstLine(ordinary)).isEqualTo("Lidl, Oranienstraße 12")
        assertThat(visibleFirstLine(sensitive)).isNull()
    }

    @Test
    fun aSameNameDocumentIsToldApartByItsFirstLineThenItsSourceAppThenNothing() {
        assertThat(differenceOf(doc("a", firstLine = "Priya Nair", sourceApp = "Genius Scan"))).isEqualTo("Priya Nair")
        assertThat(differenceOf(doc("b", sourceApp = "Genius Scan"))).isEqualTo("Genius Scan")
        assertThat(differenceOf(doc("c", sourceApp = "  "))).isNull()
        // A sensitive document never shows its text here, so the app is what tells it apart.
        assertThat(differenceOf(doc("d", firstLine = "Secret", sensitive = true, sourceApp = "Files"))).isEqualTo("Files")
    }

    @Test
    fun aFileFromAnotherAppIsShownByItsOwnNameNotItsStoragePath() {
        assertThat(outsideDisplayName("primary:Download/bad.pdf")).isEqualTo("bad.pdf")
        assertThat(outsideDisplayName("Lease 2026.pdf")).isEqualTo("Lease 2026.pdf")
        assertThat(outsideDisplayName("primary:Downloads")).isEqualTo("Downloads")
    }

    @Test
    fun theAllChipCountsTheUnfinishedScanThatIsShownAsACard() {
        // Only an unfinished scan on the desk: the chip reads one, never "All 0" beside a card.
        assertThat(deskCountOf(libraryCount = 0, draft = doc("draft"))).isEqualTo(1)
        assertThat(deskCountOf(libraryCount = 3, draft = doc("draft"))).isEqualTo(4)
    }

    @Test
    fun theAllChipCountsOnlyTheLiveDocumentsWhenNoUnfinishedScanIsShown() {
        assertThat(deskCountOf(libraryCount = 0, draft = null)).isEqualTo(0)
        assertThat(deskCountOf(libraryCount = 5, draft = null)).isEqualTo(5)
    }
}
