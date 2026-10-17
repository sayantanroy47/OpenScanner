// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import kotlin.time.Instant

class TimelineTest {
    private fun at(date: LocalDate, hour: Int = 12): Instant =
        Instant.fromEpochMilliseconds(date.atTime(hour, 0).toInstant(ZoneOffset.UTC).toEpochMilli())

    private fun doc(id: String, created: Instant, trashed: Boolean = false) = Document(
        id = DocumentId(id),
        title = "Doc $id",
        createdAt = created,
        updatedAt = created,
        trashedAt = if (trashed) created else null,
    )

    @Test
    fun `documents are grouped by the month they were scanned, newest month first`() {
        val months = Timeline.byMonth(
            listOf(
                doc("a", at(LocalDate.of(2026, 9, 30))),
                doc("b", at(LocalDate.of(2026, 10, 3))),
                doc("c", at(LocalDate.of(2026, 10, 20))),
            ),
            ZoneOffset.UTC,
        )

        assertThat(months.map { it.month }).containsExactly(YearMonth.of(2026, 10), YearMonth.of(2026, 9)).inOrder()
        assertThat(months[0].count).isEqualTo(2)
        assertThat(months[1].count).isEqualTo(1)
    }

    @Test
    fun `inside a month the newest document is first`() {
        val months = Timeline.byMonth(
            listOf(
                doc("early", at(LocalDate.of(2026, 10, 2))),
                doc("late", at(LocalDate.of(2026, 10, 25))),
            ),
            ZoneOffset.UTC,
        )

        assertThat(months.single().documents.map { it.id.value }).containsExactly("late", "early").inOrder()
    }

    @Test
    fun `trashed documents are left out of the timeline`() {
        val months = Timeline.byMonth(
            listOf(
                doc("kept", at(LocalDate.of(2026, 10, 2))),
                doc("trashed", at(LocalDate.of(2026, 10, 3)), trashed = true),
            ),
            ZoneOffset.UTC,
        )

        assertThat(months.single().documents.map { it.id.value }).containsExactly("kept")
    }

    @Test
    fun `an empty library has no months`() {
        assertThat(Timeline.byMonth(emptyList(), ZoneOffset.UTC)).isEmpty()
    }

    @Test
    fun `the month is the one the zone gives, so a late evening in one zone is the next month in another`() {
        // 23:30 on 31 March in UTC-5 is 04:30 on 1 April in UTC.
        val instant = Instant.fromEpochMilliseconds(
            LocalDate.of(2026, 4, 1).atTime(4, 30).toInstant(ZoneOffset.UTC).toEpochMilli(),
        )
        val document = doc("x", instant)

        assertThat(Timeline.byMonth(listOf(document), ZoneOffset.UTC).single().month)
            .isEqualTo(YearMonth.of(2026, 4))
        assertThat(Timeline.byMonth(listOf(document), ZoneOffset.ofHours(-5)).single().month)
            .isEqualTo(YearMonth.of(2026, 3))
    }

    @Test
    fun `a month reports how many documents it holds`() {
        val months = Timeline.byMonth(
            listOf(doc("a", at(LocalDate.of(2026, 1, 1))), doc("b", at(LocalDate.of(2026, 1, 9)))),
            ZoneOffset.UTC,
        )

        assertThat(months.single().count).isEqualTo(2)
    }
}
