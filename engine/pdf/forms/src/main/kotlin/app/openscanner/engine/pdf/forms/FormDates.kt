// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import app.openscanner.engine.pdf.form.PdfFormField

/**
 * The date fields of a form (M4 4.1, FR-FRM-001): which pattern a field writes its date in, and the text of a day in that pattern.
 * The date picker uses both, so a picked day is written the way the form's own date script writes it.
 */
object FormDates {
    /**
     * The pattern of a date field, read from its keystroke script first and then its format script. Null when neither script is a date
     * script, so the field is not offered the date picker.
     */
    fun patternOf(field: PdfFormField): String? =
        field.scripts.keystroke?.let { AcrobatRunner.datePattern(it) }
            ?: field.scripts.format?.let { AcrobatRunner.datePattern(it) }

    /** The text of the day [year]-[month]-[day] in [pattern], or null when the pattern names a field a day does not have (a time). */
    fun render(year: Int, month: Int, day: Int, pattern: String): String? =
        AcrobatDateTime.render(DateFields(year = year, month = month, day = day), pattern)
}
