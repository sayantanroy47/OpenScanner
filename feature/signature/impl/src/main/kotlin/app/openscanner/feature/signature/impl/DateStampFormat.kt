// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.impl

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The formats a date stamp can be written in (M3 3.4, FR-SIG-003: a date stamp in the person's chosen format).
 *
 * The month is spelled in English and the output is printable ASCII, so the stamp can be written as text into a PDF in one of its
 * standard fonts whatever the phone's language is. [name] is what the settings store.
 */
enum class DateStampFormat(val pattern: String) {
    /** 17 Oct 2026 */
    DAY_MONTH_YEAR("d MMM yyyy"),

    /** 2026-10-17 */
    ISO("yyyy-MM-dd"),

    /** Oct 17, 2026 */
    MONTH_DAY_YEAR("MMM d, yyyy"),

    /** 17/10/2026 */
    DAY_MONTH_NUMERIC("dd/MM/yyyy"),

    /** 10/17/2026 */
    MONTH_DAY_NUMERIC("MM/dd/yyyy"),
    ;

    /** The date at [epochMillis] in this format, in the phone's time zone. */
    fun format(epochMillis: Long, zone: TimeZone = TimeZone.getDefault()): String =
        SimpleDateFormat(pattern, Locale.ENGLISH).apply { timeZone = zone }.format(Date(epochMillis))

    companion object {
        /** The format used until the person chooses one, and for a stored name this build does not know. */
        val DEFAULT: DateStampFormat = DAY_MONTH_YEAR

        fun fromName(name: String): DateStampFormat = entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}
