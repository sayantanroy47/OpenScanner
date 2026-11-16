// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import app.openscanner.engine.pdf.form.FormFieldType
import app.openscanner.engine.pdf.form.PdfFormField

/** One change an import makes to a field, by the field's page and id (FR-FRM-008). */
sealed interface FormDataAction {
    val page: Int
    val id: Int

    data class SetText(override val page: Int, override val id: Int, val text: String) : FormDataAction

    data class SetChoice(override val page: Int, override val id: Int, val values: List<String>) : FormDataAction

    data class SetChecked(override val page: Int, override val id: Int, val checked: Boolean) : FormDataAction
}

/**
 * What an import does: the changes to make, the names in the file that the form does not have ([unmatched]), and the names of fields
 * the form has but the import cannot fill, such as a signature ([skipped]). Nothing is changed until the caller applies [actions].
 */
data class FormDataPlan(
    val actions: List<FormDataAction>,
    val unmatched: List<String>,
    val skipped: List<String>,
)

/**
 * Plans the import of form data into a form, and collects the data a form holds for export (M4 4.2, FR-FRM-008).
 *
 * Fields are matched by their fully qualified name. A field with several widgets (the same name on two pages) takes the value on every
 * one. A radio group takes the one option whose on-state the value names, and clears the others. A value a choice does not offer is
 * skipped, as the field would refuse it; an editable combo box accepts any text.
 */
object FormDataApplier {
    /** The changes that putting [entries] into a form with [fields] would make. */
    fun plan(fields: List<PdfFormField>, entries: List<FormDataEntry>): FormDataPlan {
        val byName = fields.groupBy { it.name }
        val actions = ArrayList<FormDataAction>()
        val unmatched = ArrayList<String>()
        val skipped = ArrayList<String>()
        for (entry in entries) {
            val group = byName[entry.name]
            if (group == null) {
                unmatched += entry.name
                continue
            }
            val value = entry.values.firstOrNull().orEmpty()
            when (group.first().type) {
                // A value the standard fonts cannot draw is left out and counted, as a value the form does not offer is. The writer would
                // refuse it without a word, and the count would not say why the field stayed empty (A12-011).
                FormFieldType.TEXT -> {
                    if (FormScripts.canDraw(value)) {
                        group.forEach { actions += FormDataAction.SetText(it.page, it.id, value) }
                    } else {
                        skipped += entry.name
                    }
                }

                FormFieldType.COMBO_BOX -> {
                    val allowed = FormScripts.canDraw(value) &&
                        (group.first().editableChoice || group.first().options.any { matches(it.exportValue, it.label, value) })
                    if (allowed) {
                        group.forEach { actions += FormDataAction.SetChoice(it.page, it.id, listOf(value)) }
                    } else {
                        skipped += entry.name
                    }
                }

                FormFieldType.LIST_BOX -> {
                    val offered = group.first().options
                    val chosen = entry.values.filter { candidate -> offered.any { matches(it.exportValue, it.label, candidate) } }
                    val kept = if (group.first().multiSelect) chosen else chosen.take(1)
                    if (kept.isEmpty()) {
                        skipped += entry.name
                    } else {
                        group.forEach { actions += FormDataAction.SetChoice(it.page, it.id, kept) }
                    }
                }

                FormFieldType.CHECKBOX -> {
                    group.forEach { field ->
                        actions +=
                            FormDataAction.SetChecked(field.page, field.id, checked = value.isNotEmpty() && value == onStateOf(field))
                    }
                }

                FormFieldType.RADIO -> {
                    // A value no option names is skipped, as a choice the field does not offer is. Only the Off an export writes
                    // for an empty group clears it, so an unmatched value never wipes a selection the form already holds.
                    val named = value == OFF || group.any { it.onState == value }
                    if (value.isEmpty() || !named) {
                        skipped += entry.name
                    } else {
                        group.forEach { option ->
                            actions += FormDataAction.SetChecked(option.page, option.id, checked = option.onState == value)
                        }
                    }
                }

                FormFieldType.SIGNATURE, FormFieldType.BUTTON -> {
                    skipped += entry.name
                }
            }
        }
        return FormDataPlan(actions, unmatched.distinct(), skipped.distinct())
    }

    /**
     * The data the form holds, one entry per named field, for export: text and choices as their values, a check box or radio group as its
     * on-state (or `Off`). Signature and push-button fields hold no data and are left out.
     */
    fun export(fields: List<PdfFormField>): List<FormDataEntry> {
        val out = ArrayList<FormDataEntry>()
        for ((name, group) in fields.groupBy { it.name }) {
            if (name.isEmpty()) continue
            val first = group.first()
            when (first.type) {
                FormFieldType.TEXT -> out += FormDataEntry(name, listOf(first.value))

                FormFieldType.COMBO_BOX -> out += FormDataEntry(name, if (first.value.isEmpty()) emptyList() else listOf(first.value))

                FormFieldType.LIST_BOX -> out += FormDataEntry(name, first.selected)

                FormFieldType.CHECKBOX -> out += FormDataEntry(
                    name,
                    listOf(if (first.checked) onStateOf(first) else OFF),
                    isName = true,
                )

                FormFieldType.RADIO -> out += FormDataEntry(
                    name,
                    listOf(group.firstOrNull { it.checked }?.onState ?: OFF),
                    isName = true,
                )

                FormFieldType.SIGNATURE, FormFieldType.BUTTON -> Unit
            }
        }
        return out
    }

    /** The name a check box is ticked with: its own on-state, or `Yes` when the form gave none. */
    private fun onStateOf(field: PdfFormField): String = field.onState?.ifEmpty { null } ?: FormDesignRules.DEFAULT_ON_STATE

    /** Whether a choice's [exportValue] or [label] is [candidate]. */
    private fun matches(exportValue: String, label: String, candidate: String): Boolean = exportValue == candidate || label == candidate

    /** The on-state a form writes for an unticked box. */
    const val OFF: String = "Off"
}
