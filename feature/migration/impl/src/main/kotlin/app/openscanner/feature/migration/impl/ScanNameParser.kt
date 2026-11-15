// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.text.MatchGroupCollection

/** The app a scan was exported from, as its file name says (D8, FR-LIB-018). [UNKNOWN] is a name no exporter wrote. */
enum class ScanApp(val label: String) {
    CAMSCANNER("CamScanner"),
    ADOBE_SCAN("Adobe Scan"),
    GENIUS_SCAN("Genius Scan"),
    LENS("Lens"),
    UNKNOWN(""),
}

/**
 * What a file name says about a scan (FR-LIB-018).
 *
 * @param app the exporter, or [ScanApp.UNKNOWN] when the name carries no known prefix.
 * @param remainder what is left of the name once the app prefix and the date are taken out, cleaned of separators and of a
 *   trailing duplicate counter such as " (1)". Empty when nothing meaningful remains.
 * @param datedAtMillis the moment the name records, in epoch milliseconds in the zone given to [ScanNameParser.parse], or
 *   null when the name carries no date or the date is not a real one.
 */
data class ScanName(
    val app: ScanApp,
    val remainder: String,
    val datedAtMillis: Long?,
)

/**
 * Reads the exporter, the title and the date out of a file name (FR-LIB-018, D8).
 *
 * The patterns are the ones each app writes by default:
 *
 * - CamScanner: `CamScanner 10-12-2025 14.32`, `CamScanner 2025-10-12 14.32.05`, `CamScanner_20251012_143205`. The dashed
 *   form is month first, as CamScanner's own export writes it, so `10-12-2025` is 12 October 2025. A first number above 12
 *   can only be a day, and then the order is read day first.
 * - Adobe Scan: `Adobe Scan 12 Oct 2025`, with an optional ` (1)` counter, or the full month name.
 * - Genius Scan: `Genius Scan 2025-10-12 14.32`, `Scan 2025-10-12 14.32.05`, `GeniusScan_20251012_143205`.
 * - Lens (Office Lens, Microsoft Lens): `Office Lens 20251012-143200`, `Lens 2025-10-12 14.32`.
 *
 * A date that is not a real one (month 13, 30 February) is not read: the name keeps its app, and the caller uses the file's
 * own time instead. A name no pattern matches is [ScanApp.UNKNOWN], and its remainder is the name itself.
 */
object ScanNameParser {
    private val extension = Regex("""\.(pdf|jpe?g|png|webp|tiff?)$""", RegexOption.IGNORE_CASE)
    private val duplicate = Regex("""\s*\(\d+\)\s*$""")
    private val spaces = Regex("""\s+""")
    private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private val monthNames = listOf(
        "january", "february", "march", "april", "may", "june",
        "july", "august", "september", "october", "november", "december",
    )

    /** How a stamp is written. Each shape names its groups the same way, so one reader serves them all. */
    private enum class Shape(val pattern: String) {
        /** `10-12-2025 14.32`: month, day, year, with an optional time. */
        MONTH_FIRST(
            """(?<a>\d{2})-(?<b>\d{2})-(?<y>\d{4})(?:[ _](?<h>\d{1,2})\.(?<mi>\d{2})(?:\.(?<s>\d{2}))?)?""",
        ),

        /** `2025-10-12 14.32.05`: year, month, day, with an optional time. */
        YEAR_FIRST(
            """(?<y>\d{4})-(?<mo>\d{1,2})-(?<d>\d{1,2})(?:[ _](?<h>\d{1,2})\.(?<mi>\d{2})(?:\.(?<s>\d{2}))?)?""",
        ),

        /** `20251012_143205` or `20251012-143200`: the compact form, always with a time. */
        COMPACT("""(?<y>\d{4})(?<mo>\d{2})(?<d>\d{2})[_-](?<h>\d{2})(?<mi>\d{2})(?<s>\d{2})"""),

        /** `12 Oct 2025` or `12 October 2025`. */
        NAMED("""(?<d>\d{1,2}) (?<mon>[A-Za-z]{3,9}) (?<y>\d{4})"""),
    }

    /**
     * A prefix, the shape it is written with, and what it means. Tried in order; the first match wins.
     *
     * With [atStart], the prefix must open the name. The short prefixes (a bare "Scan", "Lens") are common words, so a
     * person's own
     * "Passport Scan 2024-05-01" is not credited to the app that uses them as its default name.
     */
    private class Rule(val app: ScanApp, prefix: String, val shape: Shape, atStart: Boolean = false) {
        val regex: Regex = Regex(
            "^(?<pre>${if (atStart) "" else ".*?"})\\b(?:$prefix)[ _-]+(?:${shape.pattern})(?<post>.*)$",
            RegexOption.IGNORE_CASE,
        )
    }

    private val rules: List<Rule> = listOf(
        Rule(ScanApp.CAMSCANNER, "CamScanner", Shape.MONTH_FIRST),
        Rule(ScanApp.CAMSCANNER, "CamScanner", Shape.YEAR_FIRST),
        Rule(ScanApp.CAMSCANNER, "CamScanner", Shape.COMPACT),
        Rule(ScanApp.ADOBE_SCAN, "Adobe[ _]Scan", Shape.NAMED),
        Rule(ScanApp.GENIUS_SCAN, "Genius[ _]?Scan", Shape.YEAR_FIRST),
        Rule(ScanApp.GENIUS_SCAN, "Genius[ _]?Scan", Shape.COMPACT),
        Rule(ScanApp.LENS, "(?:Office[ _]|Microsoft[ _])?Lens", Shape.YEAR_FIRST, atStart = true),
        Rule(ScanApp.LENS, "(?:Office[ _]|Microsoft[ _])?Lens", Shape.COMPACT, atStart = true),
        // A bare "Scan" is Genius Scan's default name, but only with a numeric stamp, and only at the start of the name:
        // "Scan 12 Oct 2025" is not one of its names, and "Passport Scan 2024-05-01" is the person's own.
        Rule(ScanApp.GENIUS_SCAN, "Scan", Shape.YEAR_FIRST, atStart = true),
        Rule(ScanApp.GENIUS_SCAN, "Scan", Shape.COMPACT, atStart = true),
    )

    /** Reads [fileName], with or without its extension. [zone] is the zone a stamp is in: the phone's. */
    fun parse(fileName: String, zone: ZoneId): ScanName {
        val stem = fileName.trim().replace(extension, "")
        for (rule in rules) {
            val match = rule.regex.find(stem) ?: continue
            val date = dateOf(rule.shape, match.groups)
            val remainder = cleanRemainder(
                rule.app,
                match.groups["pre"]?.value.orEmpty() + " " + match.groups["post"]?.value.orEmpty(),
            )
            return ScanName(
                app = rule.app,
                remainder = remainder,
                datedAtMillis = date?.atZone(zone)?.toInstant()?.toEpochMilli(),
            )
        }
        return ScanName(ScanApp.UNKNOWN, stem.replace(spaces, " ").trim(), null)
    }

    /** The moment a stamp records, or null when its parts are not a real date and time. */
    private fun dateOf(shape: Shape, groups: MatchGroupCollection): LocalDateTime? = try {
        val date = dateParts(shape, groups) ?: return null
        LocalDateTime.of(date, timeOf(groups))
    } catch (invalid: DateTimeException) {
        null
    }

    /** The calendar date of a stamp. Only the dashed CamScanner form has a choice of order; the other shapes are unambiguous. */
    private fun dateParts(shape: Shape, groups: MatchGroupCollection): LocalDate? = when (shape) {
        Shape.MONTH_FIRST -> monthFirst(
            number(groups, "a") ?: return null,
            number(groups, "b") ?: return null,
            number(groups, "y") ?: return null,
        )

        Shape.YEAR_FIRST, Shape.COMPACT -> LocalDate.of(
            number(groups, "y") ?: return null,
            number(groups, "mo") ?: return null,
            number(groups, "d") ?: return null,
        )

        Shape.NAMED -> LocalDate.of(
            number(groups, "y") ?: return null,
            monthNumber(groups["mon"]?.value.orEmpty()) ?: return null,
            number(groups, "d") ?: return null,
        )
    }

    /**
     * Month first, as CamScanner writes it. A first number above 12 cannot be a month, so it is a day. A date that is neither
     * throws in [LocalDate.of], which [dateOf] turns into null.
     */
    private fun monthFirst(first: Int, second: Int, year: Int): LocalDate =
        if (first in 1..12) LocalDate.of(year, first, second) else LocalDate.of(year, second, first)

    /** The time of a stamp, or midnight when the name carries none. */
    private fun timeOf(groups: MatchGroupCollection): LocalTime {
        val hour = number(groups, "h") ?: return LocalTime.MIDNIGHT
        val minute = number(groups, "mi") ?: return LocalTime.MIDNIGHT
        return LocalTime.of(hour, minute, number(groups, "s") ?: 0)
    }

    /** The number in group [name], or null when it did not match or the shape has no such group (a lookup by name throws then). */
    private fun number(groups: MatchGroupCollection, name: String): Int? =
        try {
            groups[name]?.value?.toIntOrNull()
        } catch (absent: IllegalArgumentException) {
            null
        }

    /** The month a name spells, abbreviated (`Sep`, `Sept`) or in full, or null when it is not a month. */
    private fun monthNumber(name: String): Int? {
        val lower = name.lowercase()
        val index = months.indexOf(lower.take(3))
        if (index < 0) return null
        return if (monthNames[index].startsWith(lower)) index + 1 else null
    }

    /**
     * What is left of a name once its prefix and date are out: underscores become spaces for an app name (they are separators
     * there), a trailing " (1)" counter goes, and separators at the ends go. A name that is nothing but separators is empty.
     */
    private fun cleanRemainder(app: ScanApp, raw: String): String {
        val separated = if (app == ScanApp.UNKNOWN) raw else raw.replace('_', ' ')
        val cleaned = separated
            .replace(duplicate, "")
            .replace(spaces, " ")
            .trim(' ', '-', '.', '_')
            .trim()
        // A bare number after the stamp is a page counter: CamScanner writes "14.32_1.jpg" for its second picture, and "1" is no title.
        return if (cleaned.all { it.isDigit() }) "" else cleaned
    }
}
