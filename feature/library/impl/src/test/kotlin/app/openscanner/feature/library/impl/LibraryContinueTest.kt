// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.model.SourceMode
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.time.Instant

/** Which document wears the Continue button (Milestone R, R.5 fix): the newest camera scan of today, never an imported PDF. */
class LibraryContinueTest {
    private val zone: ZoneId = ZoneId.of("UTC")
    private val today: LocalDate = LocalDate.of(2026, 10, 20)

    private fun at(day: LocalDate, hour: Int): Instant =
        Instant.fromEpochMilliseconds(LocalDateTime.of(day, java.time.LocalTime.of(hour, 0)).atZone(zone).toInstant().toEpochMilli())

    private fun doc(
        id: String,
        updated: Instant,
        kind: DocumentKind = DocumentKind.SCAN,
        sourceMode: SourceMode = SourceMode.DOCUMENT,
    ) = Document(
        id = DocumentId(id),
        title = id,
        kind = kind,
        sourceMode = sourceMode,
        createdAt = updated,
        updatedAt = updated,
    )

    @Test
    fun the_newest_camera_scan_of_today_wears_it() {
        val documents = listOf(
            doc("older", updated = at(today, 8)),
            doc("newest", updated = at(today, 11)),
        )

        assertThat(continueHereId(documents, zone, today)).isEqualTo(DocumentId("newest"))
    }

    @Test
    fun an_imported_pdf_never_wears_it_even_when_it_is_the_newest_change() {
        val documents = listOf(
            doc("scan", updated = at(today, 8)),
            doc("pdf", updated = at(today, 11), kind = DocumentKind.PDF, sourceMode = SourceMode.IMPORT),
        )

        assertThat(continueHereId(documents, zone, today)).isEqualTo(DocumentId("scan"))
    }

    @Test
    fun an_imported_picture_is_not_a_camera_scan_either() {
        val documents = listOf(doc("picture", updated = at(today, 11), sourceMode = SourceMode.IMPORT))

        assertThat(continueHereId(documents, zone, today)).isNull()
    }

    @Test
    fun nothing_wears_it_when_no_camera_scan_changed_today() {
        val documents = listOf(
            doc("yesterday", updated = at(today.minusDays(1), 11)),
            doc("pdf", updated = at(today, 11), kind = DocumentKind.PDF, sourceMode = SourceMode.IMPORT),
        )

        assertThat(continueHereId(documents, zone, today)).isNull()
    }

    @Test
    fun an_empty_list_has_no_continue() {
        assertThat(continueHereId(emptyList(), zone, today)).isNull()
    }

    @Test
    fun only_a_scan_made_today_is_just_scanned() {
        // An eight-day-old scan opened again today wears Continue, but its line says when it changed, not "Just scanned" (D3-028).
        assertThat(madeToday(at(today, 9), today, zone)).isTrue()
        assertThat(madeToday(at(today.minusDays(8), 23), today, zone)).isFalse()
    }
}
