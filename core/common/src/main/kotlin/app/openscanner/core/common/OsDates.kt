// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.common

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.util.Locale

/**
 * The app's one way of writing a day and a time (critique 2026-10-26): a document's title, its "saved" line, the library's cards
 * and a report's range all follow the phone's language, so one screen never mixes "2026-10-26 16:57" with "4:58 PM".
 *
 * Each pattern is the language's own ("Oct 26, 4:57 PM" in American English, "26 Oct, 16:57" in British English), resolved per
 * call, because the person can change the system language while the app runs. Plain `java.time`, so it runs in JVM tests. A
 * machine format (a file name, a log) keeps its own fixed pattern and does not use this.
 */
object OsDates {
    /** The clock time: "4:57 PM" or "16:57". */
    fun clock(time: ZonedDateTime, locale: Locale = Locale.getDefault()): String =
        DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).format(time)

    /** The day and the month: "Oct 26" or "26 Oct". */
    fun dayMonth(time: ZonedDateTime, locale: Locale = Locale.getDefault()): String =
        DateTimeFormatter.ofPattern(dayMonthPattern(locale), locale).format(time)

    /** The day, the month and the clock time: "Oct 26, 4:57 PM" or "26 Oct, 16:57". */
    fun dayMonthClock(time: ZonedDateTime, locale: Locale = Locale.getDefault()): String =
        "${dayMonth(time, locale)}, ${clock(time, locale)}"

    /** A whole date: "Oct 26, 2026" or "26 Oct 2026". */
    fun date(day: LocalDate, locale: Locale = Locale.getDefault()): String =
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(day)

    /** [epochMillis] in the phone's time zone, for the functions above. */
    fun at(epochMillis: Long, zone: ZoneId = ZoneId.systemDefault()): ZonedDateTime = Instant.ofEpochMilli(epochMillis).atZone(zone)

    /**
     * The language's medium date with its year taken out: "MMM d, y" becomes "MMM d", "d MMM y" becomes "d MMM", "y年M月d日" becomes
     * "M月d日". The separators that only joined the year go with it.
     */
    internal fun dayMonthPattern(locale: Locale): String {
        val medium = DateTimeFormatterBuilder.getLocalizedDateTimePattern(FormatStyle.MEDIUM, null, IsoChronology.INSTANCE, locale)
        return medium
            .replace(YEAR_AFTER, "")
            .replace(YEAR_BEFORE, "")
            .trim()
            .ifEmpty { "d MMM" }
    }

    private val YEAR_AFTER = Regex("""[\s,.\-/]*[yu]+[年년.]?\s*$""")
    private val YEAR_BEFORE = Regex("""^[yu]+[年년.\-/,\s]*""")
}
