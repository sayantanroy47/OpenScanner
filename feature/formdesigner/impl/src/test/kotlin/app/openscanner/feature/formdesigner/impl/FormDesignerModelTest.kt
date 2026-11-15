// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.formdesigner.impl

import app.openscanner.engine.pdf.form.FormDesignKind
import app.openscanner.engine.pdf.form.FormFieldOption
import app.openscanner.engine.pdf.form.FormFieldType
import app.openscanner.engine.pdf.form.PdfFormField
import app.openscanner.engine.pdf.forms.FieldProposal
import app.openscanner.engine.pdf.forms.ProposalSource
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FormDesignerModelTest {
    private val page = PdfSize(612f, 792f)

    @Test
    fun `only the drawing tools place a field`() {
        assertThat(DesignTool.SELECT.places).isFalse()
        DesignTool.entries.filter { it != DesignTool.SELECT }.forEach { assertThat(it.places).isTrue() }
    }

    @Test
    fun `a default rectangle is the tool's size, and stays on the page`() {
        assertThat(FormDesignerModel.defaultRect(DesignTool.CHECKBOX, page, 100f, 100f)).isEqualTo(PdfRect(100f, 100f, 114f, 114f))
        assertThat(FormDesignerModel.defaultRect(DesignTool.SIGNATURE, page, 600f, 780f)).isEqualTo(
            PdfRect(612f - 180f, 792f - 60f, 612f, 792f),
        )
    }

    @Test
    fun `a drag between two points is the box between them, whichever way it was drawn`() {
        assertThat(FormDesignerModel.dragRect(10f, 20f, 110f, 60f)).isEqualTo(PdfRect(10f, 20f, 110f, 60f))
        assertThat(FormDesignerModel.dragRect(110f, 60f, 10f, 20f)).isEqualTo(PdfRect(10f, 20f, 110f, 60f))
    }

    @Test
    fun `a drag shorter than the minimum in either direction is not a box`() {
        assertThat(FormDesignerModel.dragRect(10f, 20f, 13f, 80f)).isNull()
        assertThat(FormDesignerModel.dragRect(10f, 20f, 110f, 23f)).isNull()
    }

    @Test
    fun `a point hits the smallest field that holds it`() {
        val big = field(1, PdfRect(0f, 0f, 200f, 200f))
        val small = field(2, PdfRect(50f, 50f, 80f, 80f))
        assertThat(FormDesignerModel.hitTest(listOf(big, small), 60f, 60f)?.id).isEqualTo(2)
        assertThat(FormDesignerModel.hitTest(listOf(big, small), 150f, 150f)?.id).isEqualTo(1)
        assertThat(FormDesignerModel.hitTest(listOf(big, small), 400f, 400f)).isNull()
    }

    @Test
    fun `a moved box is kept on the page`() {
        val rect = PdfRect(100f, 100f, 200f, 120f)
        assertThat(FormDesignerModel.moved(rect, 10f, -10f, page)).isEqualTo(PdfRect(110f, 90f, 210f, 110f))
        assertThat(FormDesignerModel.moved(rect, -500f, 900f, page)).isEqualTo(PdfRect(0f, 792f - 20f, 100f, 792f))
    }

    @Test
    fun `a length as typed is no limit when empty, the number when a number, and refused otherwise`() {
        assertThat(FormDesignerModel.parseLength("")).isEqualTo(0)
        assertThat(FormDesignerModel.parseLength(" 12 ")).isEqualTo(12)
        assertThat(FormDesignerModel.parseLength("twelve")).isEqualTo(-1)
    }

    @Test
    fun `choices take their options one per line, and other kinds take none`() {
        val options = FormDesignerModel.parseOptions("A\n\nB ", FormDesignKind.LIST_BOX)
        assertThat(options).containsExactly(FormFieldOption("A", "A"), FormFieldOption("B", "B")).inOrder()
        assertThat(FormDesignerModel.parseOptions("A\nB", FormDesignKind.TEXT)).isEmpty()
    }

    @Test
    fun `an option whose label is unchanged keeps the export value the form stores for it`() {
        val known = listOf(FormFieldOption("Red", "R"), FormFieldOption("Blue", "B"))

        // Renaming Blue to Navy gives it its own value; Red keeps the value the form stores.
        val options = FormDesignerModel.parseOptions("Red\nNavy", FormDesignKind.COMBO_BOX, known)

        assertThat(options).containsExactly(FormFieldOption("Red", "R"), FormFieldOption("Navy", "Navy")).inOrder()
    }

    @Test
    fun `a proposal's name is made unique against the names already in the form`() {
        val spec = FormDesignerModel.specOf(proposal(name = "name", kind = FormDesignKind.TEXT), taken = setOf("name"))
        assertThat(spec.name).isEqualTo("name_2")
        assertThat(spec.kind).isEqualTo(FormDesignKind.TEXT)
    }

    @Test
    fun `a tall proposal is a multiline field, and a check box proposal is ticked with the default name`() {
        val tall = FormDesignerModel.specOf(proposal(rect = PdfRect(0f, 0f, 200f, 60f), kind = FormDesignKind.TEXT), emptySet())
        assertThat(tall.multiline).isTrue()
        val box = FormDesignerModel.specOf(proposal(kind = FormDesignKind.CHECKBOX), emptySet())
        assertThat(box.onState).isEqualTo("Yes")
        assertThat(box.multiline).isFalse()
    }

    @Test
    fun `a confident proposal is likely and the rest are possible`() {
        assertThat(FormDesignerModel.likelihood(0.95f)).isEqualTo(Likelihood.LIKELY)
        assertThat(FormDesignerModel.likelihood(0.9f)).isEqualTo(Likelihood.LIKELY)
        assertThat(FormDesignerModel.likelihood(0.85f)).isEqualTo(Likelihood.POSSIBLE)
    }

    @Test
    fun `calculated fields run in the form's order, and the rest keep their place after it`() {
        val a = field(1, PdfRect(0f, 0f, 1f, 1f), name = "a")
        val b = field(2, PdfRect(0f, 0f, 1f, 1f), name = "b")
        val c = field(3, PdfRect(0f, 0f, 1f, 1f), name = "c")
        val ordered = FormDesignerModel.inCalculationOrder(listOf(a, b, c), listOf("c", "a"))
        assertThat(ordered.map { it.name }).containsExactly("c", "a", "b").inOrder()
    }

    @Test
    fun `an entry moves up or down by one, and not past either end`() {
        assertThat(FormDesignerModel.reordered(listOf(1, 2, 3), 1, -1)).containsExactly(2, 1, 3).inOrder()
        assertThat(FormDesignerModel.reordered(listOf(1, 2, 3), 1, 1)).containsExactly(1, 3, 2).inOrder()
        assertThat(FormDesignerModel.reordered(listOf(1, 2, 3), 0, -1)).containsExactly(1, 2, 3).inOrder()
        assertThat(FormDesignerModel.reordered(listOf(1, 2, 3), 2, 1)).containsExactly(1, 2, 3).inOrder()
    }

    @Test
    fun `one widget per name is kept, the first of each`() {
        val fields = listOf(field(1, PdfRect(0f, 0f, 1f, 1f), name = "group"), field(2, PdfRect(0f, 0f, 1f, 1f), name = "group"))
        assertThat(FormDesignerModel.firstOfEachName(fields).map { it.id }).containsExactly(1)
    }

    @Test
    fun `a draft's spec keeps only the flags its kind uses`() {
        val draft = FieldDraft.new(DesignTool.CHECKBOX, 0, PdfRect(0f, 0f, 14f, 14f), name = "agree").copy(
            multiline = true,
            password = true,
            required = true,
        )
        val spec = draft.spec()
        assertThat(spec.multiline).isFalse()
        assertThat(spec.password).isFalse()
        assertThat(spec.required).isTrue()
        assertThat(spec.flags()).isEqualTo(PdfFormField.FLAG_REQUIRED)
    }

    @Test
    fun `a date tool places a text field with the date format and keystroke scripts`() {
        val draft = FieldDraft.new(DesignTool.DATE, 0, PdfRect(0f, 0f, 100f, 20f), name = "dob")
        assertThat(draft.kind).isEqualTo(FormDesignKind.TEXT)
        assertThat(draft.format).isEqualTo(FormDesignerModel.DATE_FORMAT_SCRIPT)
        assertThat(draft.keystroke).isEqualTo(FormDesignerModel.DATE_KEYSTROKE_SCRIPT)
        // The keystroke rule is the one Acrobat's date field carries, so typing is checked as a date.
        assertThat(draft.keystroke).startsWith("AFDate_KeystrokeEx(")
        assertThat(draft.format).startsWith("AFDate_FormatEx(")
    }

    /** R11a-008: a day-first locale gets day-first date scripts; the default keeps the month-first scripts. */
    @Test
    fun `a day first date field is written day first and the default stays month first`() {
        val dayFirst = FieldDraft.new(DesignTool.DATE, 0, PdfRect(0f, 0f, 100f, 20f), name = "dob", dayFirst = true)
        assertThat(dayFirst.format).isEqualTo(FormDesignerModel.DAY_FIRST_FORMAT_SCRIPT)
        assertThat(dayFirst.keystroke).isEqualTo(FormDesignerModel.DAY_FIRST_KEYSTROKE_SCRIPT)
        assertThat(dayFirst.format).contains("\"dd/mm/yyyy\"")

        val default = FieldDraft.new(DesignTool.DATE, 0, PdfRect(0f, 0f, 100f, 20f), name = "dob")
        assertThat(default.format).isEqualTo(FormDesignerModel.DATE_FORMAT_SCRIPT)
    }

    @Test
    fun `the locale decides whether a numeric date is written day first`() {
        assertThat(FormDesignerModel.dayFirst(java.util.Locale.UK)).isTrue()
        assertThat(FormDesignerModel.dayFirst(java.util.Locale.GERMANY)).isTrue()
        assertThat(FormDesignerModel.dayFirst(java.util.Locale.US)).isFalse()
    }

    @Test
    fun `a draft of an existing field carries its tooltip, options and scripts`() {
        val field = PdfFormField(
            id = 4,
            page = 1,
            name = "colour",
            type = FormFieldType.COMBO_BOX,
            rect = PdfRect(1f, 2f, 3f, 4f),
            value = "Red",
            options = listOf(FormFieldOption("Red", "Red"), FormFieldOption("Blue", "Blue")),
            tooltip = "Pick one",
            scripts = app.openscanner.engine.pdf.form.FormFieldScripts(format = "AFSpecial_Format(0);"),
            defaultValue = "Blue",
        )
        val draft = FieldDraft.of(field)
        assertThat(draft.id).isEqualTo(4)
        assertThat(draft.page).isEqualTo(1)
        assertThat(draft.originalName).isEqualTo("colour")
        assertThat(draft.tooltip).isEqualTo("Pick one")
        assertThat(draft.options).isEqualTo("Red\nBlue")
        assertThat(draft.format).isEqualTo("AFSpecial_Format(0);")
        assertThat(draft.defaultValue).isEqualTo("Blue")
    }

    private fun field(id: Int, rect: PdfRect, name: String = "f$id"): PdfFormField =
        PdfFormField(id = id, page = 0, name = name, type = FormFieldType.TEXT, rect = rect, value = "")

    private fun proposal(
        rect: PdfRect = PdfRect(0f, 0f, 120f, 12f),
        kind: FormDesignKind,
        name: String = "field",
    ) = FieldProposal(
        page = 0,
        rect = rect,
        kind = kind,
        name = name,
        label = "",
        source = ProposalSource.UNDERSCORES,
        confidence = 0.9f,
    )
}
