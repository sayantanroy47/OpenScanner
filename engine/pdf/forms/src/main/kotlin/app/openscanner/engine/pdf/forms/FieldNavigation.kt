// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import app.openscanner.engine.pdf.form.FormFieldType
import app.openscanner.engine.pdf.form.PdfFormField

/**
 * The order the person moves through a form's fields with next and previous (M4 4.1, FR-FRM-001), and the keyboard's Next and
 * Previous actions follow it.
 *
 * Fields are visited page by page, then from the top of the page to its bottom, then from left to right, which is the way a form is
 * read. A field the person cannot type into is skipped: a push button, a read-only field and a signature field (a signature is placed
 * with the signature tool, not typed).
 */
object FieldNavigation {
    /** Whether the person can move to [field] with next and previous. */
    fun isNavigable(field: PdfFormField): Boolean =
        field.type != FormFieldType.BUTTON && field.type != FormFieldType.SIGNATURE && !field.readOnly

    /** The navigable fields of [fields], in reading order. */
    fun order(fields: List<PdfFormField>): List<PdfFormField> = fields
        .filter(::isNavigable)
        .sortedWith(
            compareBy<PdfFormField> { it.page }
                .thenBy { it.rect.top }
                .thenBy { it.rect.left },
        )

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
