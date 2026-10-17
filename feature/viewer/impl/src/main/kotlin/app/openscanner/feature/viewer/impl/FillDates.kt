// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.forms.AcrobatDateTime
import app.openscanner.engine.pdf.forms.FormDates
import java.util.Calendar
import java.util.TimeZone

/**
 * The days Fill & Sign writes and shows (M4 4.1, FR-FRM-001): a day in a date field's own pattern, the text of a day on a flat date mark,
 * and the day the date picker opens on. The picker keeps its selected day as UTC midnight, so the day it shows is the day picked.
 */
internal object FillDates {
    /** The pattern a flat date mark is written in, as "18 Oct 2026". */
    const val FLAT_PATTERN: String = "d mmm yyyy"

    /** The text of a day on a flat date mark. */
    fun flatText(year: Int, month: Int, day: Int): String = FormDates.render(year, month, day, FLAT_PATTERN).orEmpty()

    /** The day [millis] falls on in the local zone, as year, month (1 to 12) and day of the month. */
    fun dayOf(millis: Long): Triple<Int, Int, Int> {
        val calendar = Calendar.getInstance().apply { timeInMillis = millis }
        return Triple(calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH) + 1, calendar.get(Calendar.DAY_OF_MONTH))
    }

    /**
     * The day the date picker opens on: the day of the date mark waiting to be placed or of the focused date field, when its text reads
     * as a date in that pattern; otherwise today.
     */
    fun initialFor(ui: FillSignUi, nowMillis: Long): Triple<Int, Int, Int> {
        val pending = ui.pendingText?.takeIf { it.tool == FillTool.DATE }
        if (pending != null) parse(pending.text, FLAT_PATTERN)?.let { return it }
        val field = ui.focused
        val pattern = field?.let { FormDates.patternOf(it) }
        if (field != null && pattern != null) parse(field.value, pattern)?.let { return it }
        return dayOf(nowMillis)
    }

    /** The UTC midnight of a day: the value the date picker keeps for a selected day. */
    fun pickerMillis(year: Int, month: Int, day: Int): Long =
        Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(year, month - 1, day)
        }.timeInMillis

    /** The day a date picker's selection is, read from its UTC midnight. */
    fun pickerDay(utcMillis: Long): Triple<Int, Int, Int> {
        val calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = utcMillis }
        return Triple(calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH) + 1, calendar.get(Calendar.DAY_OF_MONTH))
    }

    private fun parse(text: String, pattern: String): Triple<Int, Int, Int>? {
        val fields = AcrobatDateTime.parse(text, pattern) ?: return null
        return Triple(fields.year ?: return null, fields.month ?: return null, fields.day ?: return null)
    }
}
