// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.core.model.Warranty
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Where a warranty stands on a day (FR-AI-013). */
enum class WarrantyStatus {
    /** The cover runs for longer than [WarrantyStatuses.SOON_DAYS] more days. */
    ACTIVE,

    /** The cover ends within [WarrantyStatuses.SOON_DAYS] days, the last day included. */
    EXPIRING_SOON,

    /** The cover ended before the day. */
    EXPIRED,
}

object WarrantyStatuses {
    /** How many days ahead a warranty counts as expiring soon. */
    const val SOON_DAYS: Long = 30

    fun of(warranty: Warranty, today: LocalDate): WarrantyStatus {
        val expires = warranty.expiresOn
        return when {
            today.isAfter(expires) -> WarrantyStatus.EXPIRED
            !expires.isAfter(today.plusDays(SOON_DAYS)) -> WarrantyStatus.EXPIRING_SOON
            else -> WarrantyStatus.ACTIVE
        }
    }

    /**
     * The start of [date] as the calendar app takes an all-day event: midnight UTC on that day, in epoch milliseconds. A calendar reads an
     * all-day event's date from UTC, so a local midnight would show on the day before in some time zones.
     */
    fun allDayMillis(date: LocalDate): Long = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
}

/**
 * The claim pack of a product (M2 6.2-05, FR-AI-013): a ZIP that bundles what a repair or a claim asks for.
 *
 * It holds the claim sheet (the product, its serial, the purchase and the expiry, as a PDF written by the report writer), and whichever of
 * the receipt and the product photograph the warranty links, each as a PDF the library's own exporter made. The ZIP is written with the
 * JDK's ZIP writer on the device; nothing is sent anywhere.
 */
object ClaimPack {
    /** One file in the pack: its name inside the ZIP, and its bytes. */
    class Entry(val name: String, val bytes: ByteArray)

    /** The ZIP of [entries], in the order given. Names are used as written; a duplicate name is refused so no file is lost. */
    fun zip(entries: List<Entry>): ByteArray {
        require(entries.map { it.name }.toSet().size == entries.size) { "a claim pack holds each name once" }
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { entry ->
                zip.putNextEntry(ZipEntry(entry.name))
                zip.write(entry.bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /** The names of the files a pack is made of, in the order it lists them. */
    object Names {
        const val SHEET: String = "claim-sheet.pdf"
        const val RECEIPT: String = "receipt.pdf"
        const val PHOTO: String = "product-photo.pdf"
    }
}
