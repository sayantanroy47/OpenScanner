// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.core.model.Warranty
import app.openscanner.core.model.WarrantyId
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.ByteArrayInputStream
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.zip.ZipInputStream
import kotlin.time.Instant

/** M2 6.2-05, FR-AI-013: a warranty's expiry and status, the calendar day it is entered on, and the claim pack that bundles it. */
class WarrantyClaimsTest {
    private val today = LocalDate.of(2026, 10, 17)

    private fun warranty(purchased: LocalDate, months: Int) = Warranty(
        id = WarrantyId("w"),
        product = "Kettle",
        model = "",
        serial = "",
        purchasedOn = purchased,
        months = months,
        receiptDocumentId = null,
        photoDocumentId = null,
        createdAt = Instant.fromEpochMilliseconds(0),
        updatedAt = Instant.fromEpochMilliseconds(0),
    )

    @Test
    fun the_cover_ends_on_the_day_before_the_same_date_the_term_later() {
        assertThat(warranty(LocalDate.of(2025, 1, 15), 24).expiresOn).isEqualTo(LocalDate.of(2027, 1, 14))
        assertThat(warranty(LocalDate.of(2025, 1, 31), 1).expiresOn).isEqualTo(LocalDate.of(2025, 2, 27))
    }

    @Test
    fun a_cover_that_ends_more_than_thirty_days_ahead_is_active() {
        val w = warranty(LocalDate.of(2025, 11, 17), 24) // ends 2027-11-16

        assertThat(WarrantyStatuses.of(w, today)).isEqualTo(WarrantyStatus.ACTIVE)
    }

    @Test
    fun a_cover_that_ends_within_thirty_days_is_expiring_soon_on_the_last_day_too() {
        val lastDay = today.plusDays(WarrantyStatuses.SOON_DAYS)
        val w = warranty(lastDay.minusYears(1).plusDays(1), 12) // ends on lastDay

        assertThat(w.expiresOn).isEqualTo(lastDay)
        assertThat(WarrantyStatuses.of(w, today)).isEqualTo(WarrantyStatus.EXPIRING_SOON)
    }

    @Test
    fun a_cover_that_ended_yesterday_is_expired_and_one_that_ends_today_is_not() {
        val endedYesterday = warranty(today.minusYears(2), 24) // ends yesterday: the 24th month falls on today
        val endsToday = warranty(today.minusYears(2).plusDays(1), 24) // ends today

        assertThat(WarrantyStatuses.of(endedYesterday, today)).isEqualTo(WarrantyStatus.EXPIRED)
        assertThat(endsToday.expiresOn).isEqualTo(today)
        assertThat(WarrantyStatuses.of(endsToday, today)).isEqualTo(WarrantyStatus.EXPIRING_SOON)
    }

    @Test
    fun a_calendar_day_starts_at_midnight_utc_so_it_shows_on_the_same_day_everywhere() {
        val millis = WarrantyStatuses.allDayMillis(LocalDate.of(2027, 1, 14))

        assertThat(java.time.Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()).isEqualTo(LocalDate.of(2027, 1, 14))
        assertThat(millis % 86_400_000L).isEqualTo(0L)
    }

    @Test
    fun a_claim_pack_is_a_zip_that_holds_each_file_under_its_name_in_order() {
        val bytes = ClaimPack.zip(
            listOf(
                ClaimPack.Entry(ClaimPack.Names.SHEET, "sheet".toByteArray()),
                ClaimPack.Entry(ClaimPack.Names.RECEIPT, "receipt".toByteArray()),
                ClaimPack.Entry(ClaimPack.Names.PHOTO, "photo".toByteArray()),
            ),
        )

        val entries = ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            generateSequence { zip.nextEntry }.map { entry -> entry.name to zip.readBytes().toString(Charsets.UTF_8) }.toList()
        }
        assertThat(entries).containsExactly(
            "claim-sheet.pdf" to "sheet",
            "receipt.pdf" to "receipt",
            "product-photo.pdf" to "photo",
        ).inOrder()
    }

    @Test
    fun a_claim_pack_with_two_files_of_one_name_is_refused_so_no_file_is_lost() {
        val refused = runCatching {
            ClaimPack.zip(listOf(ClaimPack.Entry("a.pdf", ByteArray(1)), ClaimPack.Entry("a.pdf", ByteArray(2))))
        }

        assertThat(refused.isFailure).isTrue()
    }

    @Test
    fun a_claim_pack_of_no_files_is_an_empty_zip() {
        val bytes = ClaimPack.zip(emptyList())

        val names = ZipInputStream(ByteArrayInputStream(bytes)).use { zip -> generateSequence { zip.nextEntry }.toList() }
        assertThat(names).isEmpty()
    }
}
