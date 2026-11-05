// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import app.openscanner.engine.pdf.form.FormFieldType
import app.openscanner.engine.pdf.form.PdfFormField
import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FieldNavigationTest {
    private fun field(
        id: Int,
        page: Int = 0,
        top: Float = 0f,
        left: Float = 0f,
        type: FormFieldType = FormFieldType.TEXT,
        readOnly: Boolean = false,
    ) = PdfFormField(
        id = id,
        page = page,
        name = "f$id",
        type = type,
        rect = PdfRect(left, top, left + 50f, top + 12f),
        value = "",
        flags = if (readOnly) PdfFormField.FLAG_READ_ONLY else 0,
    )

    @Test
    fun `fields are ordered by page, then top, then left`() {
        val fields = listOf(
            field(id = 1, page = 1, top = 10f, left = 0f),
            field(id = 2, page = 0, top = 50f, left = 0f),
            field(id = 3, page = 0, top = 10f, left = 100f),
            field(id = 4, page = 0, top = 10f, left = 20f),
        )
        assertThat(FieldNavigation.order(fields).map { it.id }).containsExactly(4, 3, 2, 1).inOrder()
    }

    @Test
    fun `side-by-side fields with slightly different tops are read left to right, as one row`() {
        val fields = listOf(
            field(id = 1, top = 101f, left = 300f),
            field(id = 2, top = 100f, left = 10f),
            field(id = 3, top = 200f, left = 10f),
        )
        assertThat(FieldNavigation.order(fields).map { it.id }).containsExactly(2, 1, 3).inOrder()
    }

    @Test
    fun `a row is not extended by a chain of small steps, so a field well below the first is a new row`() {
        val fields = listOf(
            field(id = 1, top = 0f, left = 200f),
            field(id = 2, top = 3f, left = 100f),
            field(id = 3, top = 6f, left = 0f),
        )
        assertThat(FieldNavigation.order(fields).map { it.id }).containsExactly(2, 1, 3).inOrder()
    }

    @Test
    fun `the reading order of all fields keeps buttons and signatures in their place for the designer`() {
        val fields = listOf(
            field(id = 1, top = 10f, left = 100f, type = FormFieldType.BUTTON),
            field(id = 2, top = 11f, left = 0f),
        )
        assertThat(FieldNavigation.inReadingOrder(fields).map { it.id }).containsExactly(2, 1).inOrder()
    }

    @Test
    fun `buttons and read-only fields are never navigated to`() {
        val fields = listOf(
            field(id = 1),
            field(id = 2, type = FormFieldType.BUTTON),
            field(id = 4, readOnly = true),
            field(id = 5, type = FormFieldType.CHECKBOX),
        )
        assertThat(FieldNavigation.order(fields).map { it.id }).containsExactly(1, 5).inOrder()
    }

    @Test
    fun `a signature field is a Sign step in the order, so Next reaches it`() {
        val fields = listOf(
            field(id = 1, top = 0f),
            field(id = 2, top = 40f, type = FormFieldType.SIGNATURE),
            field(id = 3, top = 80f),
        )
        assertThat(FieldNavigation.order(fields).map { it.id }).containsExactly(1, 2, 3).inOrder()
        assertThat(FieldNavigation.next(fields, current = 1)?.id).isEqualTo(2)
        assertThat(FieldNavigation.previous(fields, current = 3)?.id).isEqualTo(2)
    }

    @Test
    fun `next from nothing is the first field, and next from the last is null`() {
        val fields = listOf(field(id = 1, top = 0f), field(id = 2, top = 20f))
        assertThat(FieldNavigation.next(fields, current = null)?.id).isEqualTo(1)
        assertThat(FieldNavigation.next(fields, current = 1)?.id).isEqualTo(2)
        assertThat(FieldNavigation.next(fields, current = 2)).isNull()
    }

    @Test
    fun `previous from the first field is null, and previous from nothing is the last`() {
        val fields = listOf(field(id = 1, top = 0f), field(id = 2, top = 20f))
        assertThat(FieldNavigation.previous(fields, current = 1)).isNull()
        assertThat(FieldNavigation.previous(fields, current = 2)?.id).isEqualTo(1)
        assertThat(FieldNavigation.previous(fields, current = null)?.id).isEqualTo(2)
    }

    @Test
    fun `a field that is not navigable has no place in the order, so next steps to the first navigable one`() {
        val fields = listOf(field(id = 1, top = 0f), field(id = 2, top = 20f, type = FormFieldType.BUTTON), field(id = 3, top = 40f))
        assertThat(FieldNavigation.next(fields, current = 2)?.id).isEqualTo(1)
        assertThat(FieldNavigation.next(fields, current = 1)?.id).isEqualTo(3)
    }

    @Test
    fun `an empty form has no next or previous field`() {
        assertThat(FieldNavigation.next(emptyList(), current = null)).isNull()
        assertThat(FieldNavigation.previous(emptyList(), current = null)).isNull()
        assertThat(FieldNavigation.hasNext(emptyList(), current = null)).isFalse()
    }

    @Test
    fun `hasNext tells the keyboard whether to show Next or Done`() {
        val fields = listOf(field(id = 1, top = 0f), field(id = 2, top = 20f))
        assertThat(FieldNavigation.hasNext(fields, current = 1)).isTrue()
        assertThat(FieldNavigation.hasNext(fields, current = 2)).isFalse()
    }
}
