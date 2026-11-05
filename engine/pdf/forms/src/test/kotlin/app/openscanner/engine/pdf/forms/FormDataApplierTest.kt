// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import app.openscanner.engine.pdf.form.FormFieldOption
import app.openscanner.engine.pdf.form.FormFieldType
import app.openscanner.engine.pdf.form.PdfFormField
import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FormDataApplierTest {
    private val box = PdfRect(10f, 10f, 100f, 30f)

    private fun field(
        id: Int,
        name: String,
        type: FormFieldType,
        value: String = "",
        page: Int = 0,
        checked: Boolean = false,
        onState: String? = null,
        options: List<FormFieldOption> = emptyList(),
        selected: List<String> = emptyList(),
        flags: Int = 0,
    ) = PdfFormField(
        id = id,
        page = page,
        name = name,
        type = type,
        rect = box,
        value = value,
        options = options,
        selected = selected,
        flags = flags,
        checked = checked,
        onState = onState,
    )

    @Test
    fun `a text value the standard fonts cannot draw is left out and counted, not sent to the writer`() {
        val plan = FormDataApplier.plan(
            listOf(field(1, "Name", FormFieldType.TEXT)),
            listOf(FormDataEntry("Name", listOf("山田太郎"))),
        )
        assertThat(plan.actions).isEmpty()
        assertThat(plan.skipped).containsExactly("Name")
    }

    @Test
    fun `a text value goes to the text field of that name`() {
        val fields = listOf(field(1, "given", FormFieldType.TEXT))
        val plan = FormDataApplier.plan(fields, listOf(FormDataEntry("given", listOf("Ada"))))
        assertThat(plan.actions).containsExactly(FormDataAction.SetText(page = 0, id = 1, text = "Ada"))
        assertThat(plan.unmatched).isEmpty()
    }

    @Test
    fun `a name the form does not have is reported as unmatched, and nothing is planned for it`() {
        val plan = FormDataApplier.plan(emptyList(), listOf(FormDataEntry("ghost", listOf("x"))))
        assertThat(plan.actions).isEmpty()
        assertThat(plan.unmatched).containsExactly("ghost")
    }

    @Test
    fun `a field with several widgets takes the value on every one of them`() {
        val fields = listOf(field(1, "code", FormFieldType.TEXT, page = 0), field(2, "code", FormFieldType.TEXT, page = 1))
        val plan = FormDataApplier.plan(fields, listOf(FormDataEntry("code", listOf("X1"))))
        assertThat(plan.actions).containsExactly(
            FormDataAction.SetText(page = 0, id = 1, text = "X1"),
            FormDataAction.SetText(page = 1, id = 2, text = "X1"),
        ).inOrder()
    }

    @Test
    fun `a check box is ticked when the value is its on-state and cleared for Off`() {
        val fields = listOf(field(3, "agree", FormFieldType.CHECKBOX, onState = "Yes"))
        val ticked = FormDataApplier.plan(fields, listOf(FormDataEntry("agree", listOf("Yes"), isName = true)))
        assertThat(ticked.actions).containsExactly(FormDataAction.SetChecked(page = 0, id = 3, checked = true))
        val cleared = FormDataApplier.plan(fields, listOf(FormDataEntry("agree", listOf("Off"), isName = true)))
        assertThat(cleared.actions).containsExactly(FormDataAction.SetChecked(page = 0, id = 3, checked = false))
    }

    @Test
    fun `a check box with no on-state given is ticked by the default name`() {
        val fields = listOf(field(3, "agree", FormFieldType.CHECKBOX, onState = null))
        val plan = FormDataApplier.plan(fields, listOf(FormDataEntry("agree", listOf("Yes"), isName = true)))
        assertThat(plan.actions).containsExactly(FormDataAction.SetChecked(page = 0, id = 3, checked = true))
    }

    @Test
    fun `a radio group takes the one option the value names and clears the rest`() {
        val fields = listOf(
            field(10, "size", FormFieldType.RADIO, onState = "S"),
            field(11, "size", FormFieldType.RADIO, onState = "M"),
        )
        val plan = FormDataApplier.plan(fields, listOf(FormDataEntry("size", listOf("M"), isName = true)))
        assertThat(plan.actions).containsExactly(
            FormDataAction.SetChecked(page = 0, id = 10, checked = false),
            FormDataAction.SetChecked(page = 0, id = 11, checked = true),
        ).inOrder()
    }

    @Test
    fun `an empty radio value is skipped rather than clearing the group`() {
        val fields = listOf(field(10, "size", FormFieldType.RADIO, onState = "S"))
        val plan = FormDataApplier.plan(fields, listOf(FormDataEntry("size", emptyList())))
        assertThat(plan.actions).isEmpty()
        assertThat(plan.skipped).containsExactly("size")
    }

    @Test
    fun `a radio value no option names is skipped, and only an exported Off clears the group`() {
        val fields = listOf(
            field(10, "size", FormFieldType.RADIO, onState = "S"),
            field(11, "size", FormFieldType.RADIO, onState = "M", checked = true),
        )
        val unnamed = FormDataApplier.plan(fields, listOf(FormDataEntry("size", listOf("XL"), isName = true)))
        assertThat(unnamed.actions).isEmpty()
        assertThat(unnamed.skipped).containsExactly("size")

        val exportedOff = FormDataApplier.plan(fields, listOf(FormDataEntry("size", listOf("Off"), isName = true)))
        assertThat(exportedOff.actions).containsExactly(
            FormDataAction.SetChecked(page = 0, id = 10, checked = false),
            FormDataAction.SetChecked(page = 0, id = 11, checked = false),
        ).inOrder()
    }

    @Test
    fun `a combo box takes a value it offers, and refuses one it does not unless it is editable`() {
        val options = listOf(FormFieldOption("Red", "r"), FormFieldOption("Blue", "b"))
        val fixed = listOf(field(4, "colour", FormFieldType.COMBO_BOX, options = options))
        assertThat(FormDataApplier.plan(fixed, listOf(FormDataEntry("colour", listOf("b")))).actions)
            .containsExactly(FormDataAction.SetChoice(page = 0, id = 4, values = listOf("b")))
        assertThat(FormDataApplier.plan(fixed, listOf(FormDataEntry("colour", listOf("Green")))).skipped).containsExactly("colour")

        val editable = listOf(field(4, "colour", FormFieldType.COMBO_BOX, options = options, flags = PdfFormField.FLAG_EDIT))
        assertThat(FormDataApplier.plan(editable, listOf(FormDataEntry("colour", listOf("Green")))).actions)
            .containsExactly(FormDataAction.SetChoice(page = 0, id = 4, values = listOf("Green")))
    }

    @Test
    fun `a list box takes only the offered values, and only one unless it is multi-select`() {
        val options = listOf(FormFieldOption("Red", "r"), FormFieldOption("Blue", "b"))
        val single = listOf(field(5, "pick", FormFieldType.LIST_BOX, options = options))
        assertThat(FormDataApplier.plan(single, listOf(FormDataEntry("pick", listOf("r", "b")))).actions)
            .containsExactly(FormDataAction.SetChoice(page = 0, id = 5, values = listOf("r")))
        val multi = listOf(field(5, "pick", FormFieldType.LIST_BOX, options = options, flags = PdfFormField.FLAG_MULTI_SELECT))
        assertThat(FormDataApplier.plan(multi, listOf(FormDataEntry("pick", listOf("r", "b", "x")))).actions)
            .containsExactly(FormDataAction.SetChoice(page = 0, id = 5, values = listOf("r", "b")))
        assertThat(FormDataApplier.plan(multi, listOf(FormDataEntry("pick", listOf("x")))).skipped).containsExactly("pick")
    }

    @Test
    fun `a signature or a push button is skipped, because it holds no typed value`() {
        val fields = listOf(field(6, "sign", FormFieldType.SIGNATURE), field(7, "go", FormFieldType.BUTTON))
        val plan = FormDataApplier.plan(fields, listOf(FormDataEntry("sign", listOf("x")), FormDataEntry("go", listOf("x"))))
        assertThat(plan.actions).isEmpty()
        assertThat(plan.skipped).containsExactly("sign", "go").inOrder()
    }

    @Test
    fun `an export holds one entry per named field, with check boxes and radio groups as their on-state or Off`() {
        val fields = listOf(
            field(1, "given", FormFieldType.TEXT, value = "Ada"),
            field(2, "agree", FormFieldType.CHECKBOX, checked = true, onState = "Yes"),
            field(3, "size", FormFieldType.RADIO, onState = "S"),
            field(4, "size", FormFieldType.RADIO, onState = "M", checked = true),
            field(5, "colour", FormFieldType.COMBO_BOX, value = "b"),
            field(6, "pick", FormFieldType.LIST_BOX, selected = listOf("r", "b")),
            field(7, "sign", FormFieldType.SIGNATURE),
        )
        val entries = FormDataApplier.export(fields)
        assertThat(entries.map { it.name }).containsExactly("given", "agree", "size", "colour", "pick").inOrder()
        assertThat(entries[1]).isEqualTo(FormDataEntry("agree", listOf("Yes"), isName = true))
        assertThat(entries[2]).isEqualTo(FormDataEntry("size", listOf("M"), isName = true))
        assertThat(entries[3]).isEqualTo(FormDataEntry("colour", listOf("b")))
        assertThat(entries[4]).isEqualTo(FormDataEntry("pick", listOf("r", "b")))
    }

    @Test
    fun `an unticked check box exports as Off and an empty choice exports no value`() {
        val fields = listOf(
            field(2, "agree", FormFieldType.CHECKBOX, onState = "Yes"),
            field(5, "colour", FormFieldType.COMBO_BOX),
        )
        val entries = FormDataApplier.export(fields)
        assertThat(entries[0]).isEqualTo(FormDataEntry("agree", listOf("Off"), isName = true))
        assertThat(entries[1]).isEqualTo(FormDataEntry("colour", emptyList()))
    }

    @Test
    fun `an export and an import of the same form give back the same values`() {
        val source = listOf(field(1, "given", FormFieldType.TEXT, value = "Ada"))
        val target = listOf(field(9, "given", FormFieldType.TEXT))
        val exported = FdfFormat.read(FdfFormat.write(FormDataApplier.export(source)))
        val plan = FormDataApplier.plan(target, exported)
        assertThat(plan.actions).containsExactly(FormDataAction.SetText(page = 0, id = 9, text = "Ada"))
    }

    @Test
    fun `duplicate unmatched names are reported once`() {
        val plan = FormDataApplier.plan(emptyList(), listOf(FormDataEntry("ghost", listOf("a")), FormDataEntry("ghost", listOf("b"))))
        assertThat(plan.unmatched).containsExactly("ghost")
    }
}
