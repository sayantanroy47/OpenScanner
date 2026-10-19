// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import app.openscanner.engine.pdf.form.PdfFormField

/**
 * The scripts of one open form, run the way the form asks (M4 4.1, FR-FRM-004): a keystroke rule decides whether a character may be
 * typed and whether a value may be committed, a format rule writes the stored value on the page, and the calculations run in the order
 * the form gives (`/CO`), each one seeing the values the calculations before it produced.
 *
 * A script outside the subset is never run. The field keeps what the person typed, and [unsupported] lists the fields whose scripts are
 * left out, so the screen can say so.
 *
 * @param fields every field of the form (all pages).
 * @param calculationOrder the field names of the form's `/CO` array, in its order. A calculated field the array does not name runs after
 * the named ones, in the order the fields appear.
 */
class FormScripts(
    fields: List<PdfFormField>,
    calculationOrder: List<String>,
) {
    private val order: Map<String, Int> = calculationOrder.withIndex().associate { (index, name) -> name to index }

    /** The fields with a calculate script, in the order they are calculated. */
    val calculated: List<PdfFormField> = fields
        .filter { it.scripts.calculate != null }
        .sortedBy { order[it.name] ?: Int.MAX_VALUE }

    /** The fields that carry a script the app does not run. */
    val unsupported: List<PdfFormField> = fields.filter { field ->
        listOfNotNull(field.scripts.keystroke, field.scripts.format, field.scripts.validate, field.scripts.calculate)
            .any { script -> !AcrobatRunner.isSupported(script) }
    }

    /** Whether the person may type [candidate] into [field]. A field with no keystroke rule, or one the app does not run, accepts it. */
    fun acceptsKeystroke(field: PdfFormField, candidate: String): Boolean {
        val script = field.scripts.keystroke ?: return true
        return AcrobatRunner.keystroke(script, candidate).valueOr(default = true)
    }

    /** Whether [value] may be committed to [field]: a date is whole, a number is a number. Empty is always allowed. */
    fun acceptsCommit(field: PdfFormField, value: String): Boolean {
        val script = field.scripts.keystroke ?: return true
        return AcrobatRunner.commit(script, value).valueOr(default = true)
    }

    /** The text [field] shows and stores for [value], after its format rule. A value with no format rule is shown as it is. */
    fun displayText(field: PdfFormField, value: String): String {
        val script = field.scripts.format ?: return value
        return AcrobatRunner.format(script, value).valueOr(default = value)
    }

    /**
     * Runs the calculations over [values] (the stored text of each field by its name) in calculation order, and returns the fields whose
     * stored value changed, with their new text. Each calculation reads the values the earlier ones produced, and a field is calculated
     * once per call, so a calculation that names itself cannot loop.
     */
    fun recalculate(values: Map<String, String>): Map<String, String> {
        val working = HashMap(values)
        val changed = LinkedHashMap<String, String>()
        for (field in calculated) {
            val script = field.scripts.calculate ?: continue
            val result = AcrobatRunner.calculate(script) { name -> working[name] }
            if (result !is ScriptOutcome.Ran) continue
            val shown = displayText(field, result.value)
            if (working[field.name] != shown) {
                working[field.name] = shown
                changed[field.name] = shown
            }
        }
        return changed
    }
}
