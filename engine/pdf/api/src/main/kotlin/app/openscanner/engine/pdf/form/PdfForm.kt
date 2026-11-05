// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.form

import app.openscanner.engine.pdf.viewer.PdfRect
import java.io.File

/**
 * The kinds of field an AcroForm widget can be (M4 4.1, FR-FRM-001). The names follow the PDF's own field types: a check box and a
 * radio button are both buttons, a combo box and a list box are both choices.
 */
enum class FormFieldType {
    TEXT,
    CHECKBOX,
    RADIO,
    COMBO_BOX,
    LIST_BOX,
    SIGNATURE,

    /** A push button, which the app shows but cannot fill. */
    BUTTON,
    ;

    val isChoice: Boolean get() = this == COMBO_BOX || this == LIST_BOX
    val isButton: Boolean get() = this == CHECKBOX || this == RADIO
}

/** One entry of a choice field: the text shown, and the value the form stores for it (they differ when the form says so). */
data class FormFieldOption(val label: String, val exportValue: String)

/**
 * The Acrobat JavaScript a field carries in its additional-actions dictionary (`/AA`): the keystroke (`/K`), format (`/F`),
 * validate (`/V`) and calculate (`/C`) actions. Each is the script's source text, or null when the field has none. The app runs only
 * the Acrobat `AF*` subset of these (FR-FRM-004); anything else is kept and not run.
 */
data class FormFieldScripts(
    val keystroke: String? = null,
    val format: String? = null,
    val validate: String? = null,
    val calculate: String? = null,
) {
    val isEmpty: Boolean get() = keystroke == null && format == null && validate == null && calculate == null

    companion object {
        val NONE = FormFieldScripts()
    }
}

/**
 * One widget of an AcroForm on a page. [id] is the number of the widget's PDF object, which survives a save, so a change is
 * addressed by it rather than by the field's position in the list. [name] is the field's fully qualified name (its `/T` names
 * joined with dots), which is what the form's scripts refer to fields by.
 *
 * [value] is the stored value (`/V`): the text of a text field, the selected value of a choice, or the on-state name of a button
 * that is checked. [rect] is in points from the top-left corner of the page, as the viewer's geometry is.
 */
data class PdfFormField(
    val id: Int,
    val page: Int,
    val name: String,
    val type: FormFieldType,
    val rect: PdfRect,
    val value: String,
    val options: List<FormFieldOption> = emptyList(),
    val selected: List<String> = emptyList(),
    val flags: Int = 0,
    val maxLength: Int = 0,
    val tooltip: String = "",
    val scripts: FormFieldScripts = FormFieldScripts.NONE,
    /** For a check box or radio button: whether it is ticked. */
    val checked: Boolean = false,
    /** For a check box or radio button: the name of its on-state. */
    val onState: String? = null,
    /** True for a signature field that the form has signed. The app's own signatures in a field are stamps, not signatures. */
    val signed: Boolean = false,
    /** True when the widget has a normal appearance stream, so it draws as the form intends. */
    val hasAppearance: Boolean = false,
    /** The field's default value (`/DV`), which a reset returns it to. Empty when it has none. */
    val defaultValue: String = "",
) {
    val readOnly: Boolean get() = flags and FLAG_READ_ONLY != 0
    val required: Boolean get() = flags and FLAG_REQUIRED != 0
    val multiline: Boolean get() = type == FormFieldType.TEXT && flags and FLAG_MULTILINE != 0
    val password: Boolean get() = type == FormFieldType.TEXT && flags and FLAG_PASSWORD != 0
    val comb: Boolean get() = type == FormFieldType.TEXT && flags and FLAG_COMB != 0 && maxLength > 0
    val multiSelect: Boolean get() = type == FormFieldType.LIST_BOX && flags and FLAG_MULTI_SELECT != 0
    val editableChoice: Boolean get() = type == FormFieldType.COMBO_BOX && flags and FLAG_EDIT != 0

    companion object {
        /** The bits of `/Ff` the app reads, as the PDF specification numbers them (table 221 and onward). */
        const val FLAG_READ_ONLY: Int = 1
        const val FLAG_REQUIRED: Int = 1 shl 1
        const val FLAG_MULTILINE: Int = 1 shl 12
        const val FLAG_PASSWORD: Int = 1 shl 13
        const val FLAG_EDIT: Int = 1 shl 18
        const val FLAG_COMB: Int = 1 shl 24
        const val FLAG_MULTI_SELECT: Int = 1 shl 21
    }
}

/** What a field's value is set to: text for a text field, the chosen values for a choice (several for a multi-select list). */
sealed interface FormValue {
    data class Text(val text: String) : FormValue

    data class Choice(val values: List<String>) : FormValue

    data class Checked(val checked: Boolean) : FormValue
}

/** A form that can be filled, saved and flattened. Pages are numbered from zero, as in [app.openscanner.engine.pdf.viewer.PdfDocument]. */
interface PdfFormDocument {
    /** The widgets on a page, in the order the page lists them. A page without fields returns an empty list. */
    suspend fun fields(page: Int): List<PdfFormField>

    /** The fully qualified names of the form's calculation order (its `/CO` array), in that order. Empty when the form has none. */
    suspend fun calculationOrder(): List<String>

    /**
     * True when the form is a dynamic XFA form (A12a-017): one laid out by Adobe's XFA engine, which this app does not run, so its
     * fields cannot be filled here. A static XFA form that also carries an ordinary AcroForm is not one. False by default.
     */
    suspend fun dynamicXfa(): Boolean = false

    /**
     * Sets a text field's value and redraws its appearance. The value is stored as given: the caller has already checked it against
     * the field's format and keystroke rules. False when the widget is gone or MuPDF refuses the write.
     */
    suspend fun setText(page: Int, id: Int, text: String): Boolean

    /** Sets the selected values of a choice field and redraws it. False when the widget is gone or MuPDF refuses. */
    suspend fun setChoice(page: Int, id: Int, values: List<String>): Boolean

    /** Ticks or clears a check box or a radio button; ticking a radio button clears the others in its group. */
    suspend fun setChecked(page: Int, id: Int, checked: Boolean): Boolean

    /** Clears every field to its default value (FR-FRM-003, reset form). False when MuPDF refuses. */
    suspend fun reset(): Boolean

    /**
     * Writes the changes into the file incrementally, so the bytes the file had before are still its first bytes and the fields stay
     * fillable (FR-FRM-003, save). False when there was nothing to write. The document must have been opened from a file.
     */
    suspend fun save(): Boolean

    /**
     * Writes the form into a new file at [destination] with its fields and annotations flattened into the page content (FR-FRM-003).
     * The open document is changed in memory by this call and must be reopened before it is used again.
     */
    suspend fun flattenInto(destination: File): Boolean
}

/** A widget or annotation a native write refused, or a file that cannot be flattened. The message is MuPDF's, for the log. */
class PdfFormException(message: String) : Exception(message)
