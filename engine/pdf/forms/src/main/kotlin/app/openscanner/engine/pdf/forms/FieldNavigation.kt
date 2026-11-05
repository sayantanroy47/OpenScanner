// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import app.openscanner.engine.pdf.form.FormFieldType
import app.openscanner.engine.pdf.form.PdfFormField

/**
 * The order the person moves through a form's fields with next and previous (M4 4.1, FR-FRM-001), and the keyboard's Next and
 * Previous actions follow it.
 *
 * Fields are visited page by page, then from the top of the page to its bottom, then from left to right, which is the way a form is
 * read. A field the person cannot type into is skipped: a push button and a read-only field. A signature field is visited like the rest,
 * as a Sign step: the screen offers the saved signatures there and places the one chosen into the field's box (G-001).
 */
object FieldNavigation {
    /** Whether the person can move to [field] with next and previous. */
    fun isNavigable(field: PdfFormField): Boolean =
        field.type != FormFieldType.BUTTON && !field.readOnly

    /** The navigable fields of [fields], in reading order. */
    fun order(fields: List<PdfFormField>): List<PdfFormField> = inReadingOrder(fields.filter(::isNavigable))

    /**
     * [fields] in reading order: page by page, row by row from the top, and left to right within a row. Two fields are in one row when
     * their tops lie within [SAME_ROW_TOLERANCE_PT] of each other, since a form's side-by-side fields seldom share an exact top edge.
     * The field sets the row's top, so a chain of fields cannot drift into a row by small steps.
     */
    fun inReadingOrder(fields: List<PdfFormField>): List<PdfFormField> {
        val out = ArrayList<PdfFormField>(fields.size)
        for (pageFields in fields.groupBy { it.page }.toSortedMap().values) {
            var row = ArrayList<PdfFormField>()
            var rowTop = 0f
            for (field in pageFields.sortedBy { it.rect.top }) {
                if (row.isNotEmpty() && field.rect.top - rowTop > SAME_ROW_TOLERANCE_PT) {
                    out += row.sortedBy { it.rect.left }
                    row = ArrayList()
                }
                if (row.isEmpty()) rowTop = field.rect.top
                row += field
            }
            out += row.sortedBy { it.rect.left }
        }
        return out
    }

    /** How far apart the tops of two fields may be and still share a row, in points. */
    const val SAME_ROW_TOLERANCE_PT: Float = 4f

    /** The field after the one with id [current], or the first field when [current] is null or not in the order; null past the last. */
    fun next(fields: List<PdfFormField>, current: Int?): PdfFormField? {
        val ordered = order(fields)
        if (ordered.isEmpty()) return null
        val index = ordered.indexOfFirst { it.id == current }
        return if (index < 0) ordered.first() else ordered.getOrNull(index + 1)
    }

    /** The field before the one with id [current]; null before the first, and the last field when [current] is not in the order. */
    fun previous(fields: List<PdfFormField>, current: Int?): PdfFormField? {
        val ordered = order(fields)
        if (ordered.isEmpty()) return null
        val index = ordered.indexOfFirst { it.id == current }
        return if (index < 0) ordered.last() else ordered.getOrNull(index - 1)
    }

    /** Whether there is a navigable field after [current], so the keyboard can show Next rather than Done. */
    fun hasNext(fields: List<PdfFormField>, current: Int?): Boolean = next(fields, current) != null
}
