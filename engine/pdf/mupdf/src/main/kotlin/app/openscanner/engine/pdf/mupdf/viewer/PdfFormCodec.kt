// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf.viewer

import app.openscanner.engine.pdf.form.DrawnBoxKind
import app.openscanner.engine.pdf.form.FormFieldOption
import app.openscanner.engine.pdf.form.FormFieldScripts
import app.openscanner.engine.pdf.form.FormFieldType
import app.openscanner.engine.pdf.form.PdfDrawnBox
import app.openscanner.engine.pdf.form.PdfFormField
import app.openscanner.engine.pdf.viewer.PdfRect

/**
 * Turns the widget arrays the native layer returns into [PdfFormField]s (M4 4.1). The layout is the one `mupdf_form_jni.c` writes:
 * [STRIDE] values a widget, in the order of the constants below. A widget with a null id could not be read by MuPDF and is skipped,
 * so it is never lost from the file, only from the list.
 */
internal object PdfFormCodec {
    const val ID: Int = 0
    const val TYPE: Int = 1
    const val RECT: Int = 2
    const val NAME: Int = 3
    const val VALUE: Int = 4
    const val OPTIONS: Int = 5
    const val EXPORTS: Int = 6
    const val SELECTED: Int = 7
    const val FLAGS: Int = 8
    const val MAX_LEN: Int = 9
    const val TOOLTIP: Int = 10
    const val SCRIPTS: Int = 11
    const val CHECKED: Int = 12
    const val ON_STATE: Int = 13
    const val SIGNED: Int = 14
    const val HAS_APPEARANCE: Int = 15
    const val DEFAULT: Int = 16
    const val STRIDE: Int = 17

    /** The fields of page [page] from [values], in the order the page lists them. */
    fun decode(values: Array<Any?>, page: Int): List<PdfFormField> {
        val count = values.size / STRIDE
        val out = ArrayList<PdfFormField>(count)
        for (widget in 0 until count) {
            val base = widget * STRIDE
            val id = values[base + ID] as? Int ?: continue
            if (id == 0) continue
            out += PdfFormField(
                id = id,
                page = page,
                name = text(values[base + NAME]),
                type = typeOf(values[base + TYPE] as? Int ?: 0),
                rect = rectOf(values[base + RECT] as? FloatArray),
                value = text(values[base + VALUE]),
                options = options(values[base + OPTIONS], values[base + EXPORTS]),
                selected = texts(values[base + SELECTED]),
                flags = values[base + FLAGS] as? Int ?: 0,
                maxLength = values[base + MAX_LEN] as? Int ?: 0,
                tooltip = text(values[base + TOOLTIP]),
                scripts = scripts(values[base + SCRIPTS]),
                checked = values[base + CHECKED] as? Boolean ?: false,
                onState = text(values[base + ON_STATE]).ifEmpty { null },
                signed = values[base + SIGNED] as? Boolean ?: false,
                hasAppearance = values[base + HAS_APPEARANCE] as? Boolean ?: false,
                defaultValue = text(values[base + DEFAULT]),
            )
        }
        return out
    }

    /** The kind of field a pdf_widget_type number names. The native side's unknown kind is shown as a button, which the app cannot fill. */
    fun typeOf(code: Int): FormFieldType = when (code) {
        WIDGET_BUTTON -> FormFieldType.BUTTON
        WIDGET_CHECKBOX -> FormFieldType.CHECKBOX
        WIDGET_RADIO -> FormFieldType.RADIO
        WIDGET_COMBO -> FormFieldType.COMBO_BOX
        WIDGET_LIST -> FormFieldType.LIST_BOX
        WIDGET_SIGNATURE -> FormFieldType.SIGNATURE
        WIDGET_TEXT -> FormFieldType.TEXT
        else -> FormFieldType.BUTTON
    }

    /**
     * The boxes a page draws, from the five-float records the native side writes: the kind (0 rectangle, 1 line), then left, top, right
     * and bottom. A trailing partial record is ignored.
     */
    fun drawnBoxes(values: FloatArray): List<PdfDrawnBox> {
        val count = values.size / BOX_STRIDE
        return List(count) { index ->
            val base = index * BOX_STRIDE
            PdfDrawnBox(
                rect = PdfRect(left = values[base + 1], top = values[base + 2], right = values[base + 3], bottom = values[base + 4]),
                kind = if (values[base].toInt() == BOX_LINE) DrawnBoxKind.LINE else DrawnBoxKind.RECTANGLE,
            )
        }
    }

    /** The UTF-8 text of a byte array from the native side; empty for a missing one. */
    fun text(value: Any?): String = (value as? ByteArray)?.toString(Charsets.UTF_8) ?: ""

    /** The names of the calculation order, read from the array the native side returns (one UTF-8 name per element). */
    fun calculationOrder(values: Array<Any?>): List<String> = values.map { text(it) }

    private fun texts(value: Any?): List<String> = (value as? Array<*>)?.map { text(it) } ?: emptyList()

    private fun rectOf(box: FloatArray?): PdfRect {
        if (box == null || box.size < 4) return PdfRect(0f, 0f, 0f, 0f)
        return PdfRect(left = box[0], top = box[1], right = box[2], bottom = box[3])
    }

    private fun options(labels: Any?, exports: Any?): List<FormFieldOption> {
        val shown = (labels as? Array<*>) ?: return emptyList()
        val values = (exports as? Array<*>)
        return shown.mapIndexed { index, label ->
            val label0 = text(label)
            val export = values?.getOrNull(index)?.let { text(it) }?.ifEmpty { null } ?: label0
            FormFieldOption(label = label0, exportValue = export)
        }
    }

    private fun scripts(value: Any?): FormFieldScripts {
        val items = value as? Array<*> ?: return FormFieldScripts.NONE
        fun at(index: Int): String? = (items.getOrNull(index) as? ByteArray)?.toString(Charsets.UTF_8)?.ifEmpty { null }
        return FormFieldScripts(keystroke = at(0), format = at(1), validate = at(2), calculate = at(3))
    }

    /** The floats of one drawn box in the native layout: kind, left, top, right, bottom. */
    const val BOX_STRIDE: Int = 5

    /** The kind number a line has in the native layout; a rectangle is 0. */
    const val BOX_LINE: Int = 1

    // The pdf_widget_type numbers (form.h), as the native side writes them.
    private const val WIDGET_BUTTON: Int = 1
    private const val WIDGET_CHECKBOX: Int = 2
    private const val WIDGET_COMBO: Int = 3
    private const val WIDGET_LIST: Int = 4
    private const val WIDGET_RADIO: Int = 5
    private const val WIDGET_SIGNATURE: Int = 6
    private const val WIDGET_TEXT: Int = 7
}
