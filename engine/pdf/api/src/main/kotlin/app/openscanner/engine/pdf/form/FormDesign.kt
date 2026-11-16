// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.form

import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfRect
import java.io.File

/**
 * The kinds of field the form designer makes (M4 4.2, FR-FRM-006). A multiline text field is a text field with [FormFieldSpec.multiline]
 * set, and a date field is a text field with a date format script, as Acrobat makes them. Radio buttons are made only as a group.
 */
enum class FormDesignKind {
    TEXT,
    CHECKBOX,
    RADIO_GROUP,
    COMBO_BOX,
    LIST_BOX,
    PUSH_BUTTON,
    SIGNATURE,
}

/**
 * Everything the designer sets on one field (FR-FRM-006). [rect] is the field's box in points from the top-left corner of its page.
 * [name] is the fully qualified name the form's scripts refer to, and it must be unique in the form; the caller checks that.
 *
 * [defaultValue] is the value the field returns to on a reset (`/DV`). [maxLength] applies to text fields only, and a comb field needs
 * one. [onState] is the on-state name of a check box; it is ignored by every other kind. [options] are the choices of a combo or list box.
 */
data class FormFieldSpec(
    val name: String,
    val kind: FormDesignKind,
    val rect: PdfRect,
    val tooltip: String = "",
    val required: Boolean = false,
    val readOnly: Boolean = false,
    val multiline: Boolean = false,
    val password: Boolean = false,
    val comb: Boolean = false,
    val editableChoice: Boolean = false,
    val multiSelect: Boolean = false,
    val defaultValue: String = "",
    val maxLength: Int = 0,
    val options: List<FormFieldOption> = emptyList(),
    val onState: String = "",
    val scripts: FormFieldScripts = FormFieldScripts.NONE,
) {
    /**
     * The `/Ff` bits this spec sets, without the kind bits the native layer adds for radio, push button and combo fields. A flag that
     * does not apply to the kind (multiline on a check box, say) is left out, so the field never carries a bit it cannot use.
     */
    fun flags(): Int {
        var bits = 0
        if (readOnly) bits = bits or PdfFormField.FLAG_READ_ONLY
        if (required) bits = bits or PdfFormField.FLAG_REQUIRED
        when (kind) {
            FormDesignKind.TEXT -> {
                if (multiline) bits = bits or PdfFormField.FLAG_MULTILINE
                if (password) bits = bits or PdfFormField.FLAG_PASSWORD
                if (comb && maxLength > 0) bits = bits or PdfFormField.FLAG_COMB
            }

            FormDesignKind.COMBO_BOX -> {
                if (editableChoice) bits = bits or PdfFormField.FLAG_EDIT
            }

            FormDesignKind.LIST_BOX -> {
                if (multiSelect) bits = bits or PdfFormField.FLAG_MULTI_SELECT
            }

            else -> {
                Unit
            }
        }
        return bits
    }

    /** The native kind number of [kind], for the kinds a single widget is made of (a radio group is made by its own call). */
    val nativeKind: Int
        get() = when (kind) {
            FormDesignKind.TEXT -> NATIVE_TEXT
            FormDesignKind.CHECKBOX -> NATIVE_CHECKBOX
            FormDesignKind.RADIO_GROUP -> NATIVE_RADIO
            FormDesignKind.COMBO_BOX -> NATIVE_COMBO
            FormDesignKind.LIST_BOX -> NATIVE_LIST
            FormDesignKind.PUSH_BUTTON -> NATIVE_BUTTON
            FormDesignKind.SIGNATURE -> NATIVE_SIGNATURE
        }

    companion object {
        /** The kinds the native generator numbers (`mupdf_form_jni.c`). */
        const val NATIVE_TEXT: Int = 0
        const val NATIVE_CHECKBOX: Int = 1
        const val NATIVE_RADIO: Int = 2
        const val NATIVE_COMBO: Int = 3
        const val NATIVE_LIST: Int = 4
        const val NATIVE_SIGNATURE: Int = 5
        const val NATIVE_BUTTON: Int = 6

        /** The designer's kind of a field of [type]. A radio option is edited as its group, so a radio field maps to the group. */
        fun kindOf(type: FormFieldType): FormDesignKind = when (type) {
            FormFieldType.TEXT -> FormDesignKind.TEXT
            FormFieldType.CHECKBOX -> FormDesignKind.CHECKBOX
            FormFieldType.RADIO -> FormDesignKind.RADIO_GROUP
            FormFieldType.COMBO_BOX -> FormDesignKind.COMBO_BOX
            FormFieldType.LIST_BOX -> FormDesignKind.LIST_BOX
            FormFieldType.SIGNATURE -> FormDesignKind.SIGNATURE
            FormFieldType.BUTTON -> FormDesignKind.PUSH_BUTTON
        }

        /**
         * The spec that reproduces [field]: what the property sheet starts from. A check box's on-state is kept; the value of a field is
         * its default, which is what the sheet edits, because the value a person typed is not part of the design.
         */
        fun of(field: PdfFormField): FormFieldSpec = FormFieldSpec(
            name = field.name,
            kind = kindOf(field.type),
            rect = field.rect,
            tooltip = field.tooltip,
            required = field.required,
            readOnly = field.readOnly,
            multiline = field.multiline,
            password = field.password,
            comb = field.comb,
            editableChoice = field.editableChoice,
            multiSelect = field.multiSelect,
            defaultValue = field.defaultValue,
            maxLength = field.maxLength,
            options = field.options,
            onState = field.onState.orEmpty(),
            scripts = field.scripts,
        )
    }
}

/** One option of a radio group: its box on the page and the on-state name it sets when ticked. */
data class FormRadioOption(val rect: PdfRect, val onState: String)

/** Whether a drawn box on a page is a rectangle or a line (an underline, a rule, or a thin filled rectangle). */
enum class DrawnBoxKind { RECTANGLE, LINE }

/** A rectangle or line the page draws, in points from the top-left corner. The detector reads these from the page's content. */
data class PdfDrawnBox(val rect: PdfRect, val kind: DrawnBoxKind)

/**
 * A PDF opened for form design (M4 4.2, FR-FRM-006 to FR-FRM-008). It reads and fills like any form, and in addition creates, changes and
 * deletes fields, orders them, and reads the boxes and lines a page draws. Changes are made in memory; [PdfFormDocument.save] writes them.
 * Ids are the object numbers of the widgets, as for every form call; a radio group's id is its group's.
 */
interface PdfFormDesignDocument : PdfDocument, PdfFormDocument {
    /** Adds a field of [FormFieldSpec.kind] to page [page] and returns its id, or 0 when MuPDF refuses. Not for a radio group. */
    suspend fun createField(page: Int, spec: FormFieldSpec): Int

    /**
     * Adds a radio group named [name] to page [page], with one option per box in [options], and returns the group's id, or 0 when MuPDF
     * refuses. The options all sit on [page]. [flags] are the group's `/Ff` bits from [FormFieldSpec.flags].
     */
    suspend fun createRadioGroup(
        page: Int,
        name: String,
        tooltip: String,
        flags: Int,
        options: List<FormRadioOption>,
    ): Int

    /**
     * Sets the properties of field [id] on [page] from [spec], and moves its box to [FormFieldSpec.rect]. The kind cannot change; the
     * caller creates a field of another kind and deletes this one. False when the widget is gone or MuPDF refuses.
     */
    suspend fun updateField(page: Int, id: Int, spec: FormFieldSpec): Boolean

    /** Removes field [id] from [page], and from the form's fields and calculation order. False when the widget is gone. */
    suspend fun deleteField(page: Int, id: Int): Boolean

    /** Puts the fields of [page] in the tab order [ids] gives; fields not named come after, in their existing order. */
    suspend fun setTabOrder(page: Int, ids: List<Int>): Boolean

    /** Sets the calculation order to [ids]. An empty list leaves the calculations in the order the fields appear. */
    suspend fun setCalculationOrder(ids: List<Int>): Boolean

    /** The field names of the calculation order, in that order. Empty when the form has none. */
    override suspend fun calculationOrder(): List<String>

    /** The rectangles and lines [page] draws in its content, for field detection. The annotations and widgets are not included. */
    suspend fun drawnBoxes(page: Int): List<PdfDrawnBox>

    /** Whether a change has been made since the file was opened or last saved. */
    suspend fun hasUnsavedChanges(): Boolean
}

/** Opens a PDF for form design. The file is read in place: saving writes back into it, as the page tools do. */
interface PdfFormDesignEngine {
    /** Opens [path] for design. Throws [app.openscanner.engine.pdf.viewer.PdfOpenException] as [app.openscanner.engine.pdf.viewer.PdfEngine.open] does. */
    suspend fun openForDesign(path: File, password: String?): PdfFormDesignDocument
}
