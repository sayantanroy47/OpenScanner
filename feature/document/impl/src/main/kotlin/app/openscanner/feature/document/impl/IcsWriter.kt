// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * An all-day event as an iCalendar file (RFC 5545), for the share sheet (FR-SND-017, FR-AI-011).
 *
 * A date read from a document is a day, not a moment, so the event is `DTSTART;VALUE=DATE` on that day and ends the day after
 * (an all-day end is exclusive). The `UID` is the document's id and the date, so the same date shared again is the same event to
 * a calendar app, and a reminder (`VALARM`) can be added one day before. Nothing is scheduled here: the calendar app saves the
 * event only if the person saves it (NFR-AI-003).
 */
internal object IcsWriter {
    /**
     * The calendar file of one all-day event on [date]. [alarmTrigger] is an RFC 5545 duration relative to the start, such as
     * "-P1D" for a reminder the day before, or null for no reminder. [stamp] is the time the file was made (`DTSTAMP`).
     */
    fun allDayEvent(
        uid: String,
        date: LocalDate,
        summary: String,
        description: String,
        stamp: Instant,
        alarmTrigger: String?,
    ): String {
        val lines = mutableListOf(
            "BEGIN:VCALENDAR",
            "VERSION:2.0",
            "PRODID:-//OpenScanner//OpenScanner//EN",
            "CALSCALE:GREGORIAN",
            "BEGIN:VEVENT",
            "UID:" + ContentLines.escape(uid),
            "DTSTAMP:" + STAMP.format(stamp),
            "DTSTART;VALUE=DATE:" + DATE.format(date),
            "DTEND;VALUE=DATE:" + DATE.format(date.plusDays(1)),
            // A day in the calendar is not an appointment that blocks the time: it shows as free.
            "TRANSP:TRANSPARENT",
            "SUMMARY:" + ContentLines.escape(summary),
            "DESCRIPTION:" + ContentLines.escape(description),
        )
        if (alarmTrigger != null) {
            lines += listOf(
                "BEGIN:VALARM",
                "ACTION:DISPLAY",
                "DESCRIPTION:" + ContentLines.escape(summary),
                "TRIGGER:$alarmTrigger",
                "END:VALARM",
            )
        }
        lines += listOf("END:VEVENT", "END:VCALENDAR")
        return ContentLines.crlf(lines)
    }

    /**
     * The `UID` of the event on [date] from [documentId]: stable for the same document and date, and unique across documents. The
     * id keeps only the characters an identifier may hold, so the UID stays one readable token.
     */
    fun uid(documentId: String, date: LocalDate): String {
        val safe = documentId.map { if (it.isLetterOrDigit() || it == '-' || it == '_' || it == '.') it else '-' }
            .joinToString("")
        return "$safe-${DATE.format(date)}@openscanner.app"
    }

    private val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuuMMdd", Locale.ROOT)

    /** A UTC date and time, which is what `DTSTAMP` requires: `yyyyMMddTHHmmssZ`. */
    private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss'Z'", Locale.ROOT)
        .withZone(ZoneOffset.UTC)
}
