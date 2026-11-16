// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import app.openscanner.engine.pdf.form.FormDesignKind
import app.openscanner.engine.pdf.form.FormFieldOption
import app.openscanner.engine.pdf.form.FormFieldScripts
import app.openscanner.engine.pdf.form.FormFieldSpec
import app.openscanner.engine.pdf.form.FormRadioOption
import app.openscanner.engine.pdf.form.PdfFormField
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FormDesignRulesTest {
    private val page = PdfSize(612f, 792f)
    private val inside = PdfRect(100f, 100f, 300f, 120f)

    private fun spec(
        name: String = "email",
        kind: FormDesignKind = FormDesignKind.TEXT,
        rect: PdfRect = inside,
        maxLength: Int = 0,
        comb: Boolean = false,
        multiline: Boolean = false,
        password: Boolean = false,
        onState: String = "",
        options: List<FormFieldOption> = emptyList(),
        scripts: FormFieldScripts = FormFieldScripts.NONE,
    ) = FormFieldSpec(
        name = name,
        kind = kind,
        rect = rect,
        maxLength = maxLength,
        comb = comb,
        multiline = multiline,
        password = password,
        onState = onState,
        options = options,
        scripts = scripts,
    )

    @Test
    fun `a field on the page with a plain name passes`() {
        val check = FormDesignRules.check(spec(), page, emptySet())
        assertThat(check.ok).isTrue()
        assertThat(check.problems).isEmpty()
    }

    @Test
    fun `an empty or blank name is refused`() {
        assertThat(FormDesignRules.check(spec(name = "  "), page, emptySet()).problems).containsExactly(FormDesignProblem.NAME_EMPTY)
    }

    @Test
    fun `a name with a dot is refused, because a dot makes a hierarchy`() {
        assertThat(FormDesignRules.check(spec(name = "a.b"), page, emptySet()).problems).containsExactly(FormDesignProblem.NAME_HAS_DOT)
    }

    @Test
    fun `a name longer than the maximum is refused`() {
        val name = "x".repeat(FormDesignRules.MAX_NAME_LENGTH + 1)
        assertThat(FormDesignRules.check(spec(name = name), page, emptySet()).problems).containsExactly(FormDesignProblem.NAME_TOO_LONG)
    }

    @Test
    fun `a name another field uses is refused`() {
        assertThat(FormDesignRules.check(spec(name = "email"), page, setOf("email")).problems)
            .containsExactly(FormDesignProblem.NAME_TAKEN)
    }

    @Test
    fun `a box smaller than the minimum is refused`() {
        val tiny = PdfRect(100f, 100f, 103f, 120f)
        assertThat(FormDesignRules.check(spec(rect = tiny), page, emptySet()).problems).containsExactly(FormDesignProblem.TOO_SMALL)
    }

    @Test
    fun `a box past the page edge is refused, with a half point of tolerance`() {
        val outside = PdfRect(600f, 100f, 620f, 120f)
        assertThat(FormDesignRules.check(spec(rect = outside), page, emptySet()).problems).containsExactly(FormDesignProblem.OUTSIDE_PAGE)
        val edge = PdfRect(100f, 100f, 612.3f, 120f)
        assertThat(FormDesignRules.check(spec(rect = edge), page, emptySet()).problems).doesNotContain(FormDesignProblem.OUTSIDE_PAGE)
    }

    @Test
    fun `a negative maximum length is refused`() {
        assertThat(FormDesignRules.check(spec(maxLength = -1), page, emptySet()).problems)
            .containsExactly(FormDesignProblem.MAX_LENGTH_NEGATIVE)
    }

    @Test
    fun `a comb field needs a length`() {
        assertThat(FormDesignRules.check(spec(comb = true, maxLength = 0), page, emptySet()).problems)
            .containsExactly(FormDesignProblem.COMB_NEEDS_LENGTH)
        assertThat(FormDesignRules.check(spec(comb = true, maxLength = 8), page, emptySet()).ok).isTrue()
    }

    @Test
    fun `a comb field cannot be multiline, and a multiline password is refused`() {
        assertThat(FormDesignRules.check(spec(comb = true, maxLength = 8, multiline = true), page, emptySet()).problems)
            .containsExactly(FormDesignProblem.COMB_AND_MULTILINE)
        assertThat(FormDesignRules.check(spec(multiline = true, password = true), page, emptySet()).problems)
            .containsExactly(FormDesignProblem.MULTILINE_AND_PASSWORD)
    }

    @Test
    fun `a check box on-state with a space or a delimiter is refused, a plain one passes`() {
        val kind = FormDesignKind.CHECKBOX
        assertThat(FormDesignRules.check(spec(kind = kind, onState = "Yes please"), page, emptySet()).problems)
            .containsExactly(FormDesignProblem.ON_STATE_INVALID)
        assertThat(FormDesignRules.check(spec(kind = kind, onState = "a/b"), page, emptySet()).problems)
            .containsExactly(FormDesignProblem.ON_STATE_INVALID)
        assertThat(FormDesignRules.check(spec(kind = kind, onState = "Yes"), page, emptySet()).ok).isTrue()
        assertThat(FormDesignRules.check(spec(kind = kind, onState = ""), page, emptySet()).ok).isTrue()
    }

    @Test
    fun `a combo box with a blank or repeated option is refused`() {
        val kind = FormDesignKind.COMBO_BOX
        assertThat(FormDesignRules.check(spec(kind = kind, options = listOf(FormFieldOption(" ", " "))), page, emptySet()).problems)
            .containsExactly(FormDesignProblem.OPTION_LABEL_EMPTY)
        val repeated = listOf(FormFieldOption("Red", "Red"), FormFieldOption("red", "red"))
        assertThat(FormDesignRules.check(spec(kind = kind, options = repeated), page, emptySet()).problems)
            .containsExactly(FormDesignProblem.OPTION_DUPLICATE)
    }

    @Test
    fun `a script the app does not run is a warning, and the field still passes`() {
        val scripts = FormFieldScripts(format = "AFNumber_Format(2, 0, 0, 0, \"\", true);")
        val check = FormDesignRules.check(spec(scripts = scripts), page, emptySet())
        assertThat(check.ok).isTrue()
        val unsupported = FormFieldScripts(calculate = "someUnknownFunction(this);")
        assertThat(FormDesignRules.check(spec(scripts = unsupported), page, emptySet()).warnings)
            .containsExactly(FormDesignWarning.SCRIPT_NOT_RUN)
    }

    @Test
    fun `a radio group needs two options, each on the page, with different on-states`() {
        val box = PdfRect(100f, 100f, 112f, 112f)
        val one = listOf(FormRadioOption(box, "A"))
        assertThat(FormDesignRules.checkRadioGroup("choice", one, page, emptySet()).problems)
            .containsExactly(FormDesignProblem.RADIO_NEEDS_TWO)
        val same = listOf(FormRadioOption(box, "A"), FormRadioOption(box.copy(left = 200f, right = 212f), "A"))
        assertThat(FormDesignRules.checkRadioGroup("choice", same, page, emptySet()).problems)
            .containsExactly(FormDesignProblem.OPTION_DUPLICATE)
        val ok = listOf(FormRadioOption(box, "A"), FormRadioOption(box.copy(left = 200f, right = 212f), "B"))
        assertThat(FormDesignRules.checkRadioGroup("choice", ok, page, emptySet()).ok).isTrue()
    }

    @Test
    fun `a radio group whose option lies off the page is refused`() {
        val options = listOf(
            FormRadioOption(PdfRect(100f, 100f, 112f, 112f), "A"),
            FormRadioOption(PdfRect(900f, 100f, 912f, 112f), "B"),
        )
        assertThat(FormDesignRules.checkRadioGroup("choice", options, page, emptySet()).problems)
            .containsExactly(FormDesignProblem.OUTSIDE_PAGE)
    }

    @Test
    fun `a radio group name with a dot or one taken is refused`() {
        val options = listOf(FormRadioOption(PdfRect(100f, 100f, 112f, 112f), "A"), FormRadioOption(PdfRect(200f, 100f, 212f, 112f), "B"))
        assertThat(FormDesignRules.checkRadioGroup("a.b", options, page, emptySet()).problems)
            .containsExactly(FormDesignProblem.NAME_HAS_DOT)
        assertThat(FormDesignRules.checkRadioGroup("choice", options, page, setOf("choice")).problems)
            .containsExactly(FormDesignProblem.NAME_TAKEN)
    }

    @Test
    fun `a field's problems are reported once each, however many times they occur`() {
        val check = FormDesignRules.check(spec(name = "", rect = PdfRect(0f, 0f, 1f, 1f)), page, emptySet())
        assertThat(check.problems).containsExactly(FormDesignProblem.NAME_EMPTY, FormDesignProblem.TOO_SMALL).inOrder()
    }

    @Test
    fun `a field's spec reproduces the field it was read from`() {
        val field = PdfFormField(
            id = 9,
            page = 0,
            name = "fruit",
            type = app.openscanner.engine.pdf.form.FormFieldType.LIST_BOX,
            rect = inside,
            value = "",
            options = listOf(FormFieldOption("Apple", "apple")),
            selected = listOf("apple"),
            flags = PdfFormField.FLAG_MULTI_SELECT,
            tooltip = "Pick fruit",
        )
        val spec = FormFieldSpec.of(field)
        assertThat(spec.kind).isEqualTo(FormDesignKind.LIST_BOX)
        assertThat(spec.multiSelect).isTrue()
        assertThat(spec.tooltip).isEqualTo("Pick fruit")
        assertThat(spec.options).containsExactly(FormFieldOption("Apple", "apple"))
        assertThat(spec.flags()).isEqualTo(PdfFormField.FLAG_MULTI_SELECT)
    }

    @Test
    fun `a field's spec keeps the field's default value, so an undo does not erase it`() {
        val field = PdfFormField(
            id = 4,
            page = 0,
            name = "colour",
            type = app.openscanner.engine.pdf.form.FormFieldType.TEXT,
            rect = inside,
            value = "typed by a person",
            defaultValue = "Blue",
        )
        assertThat(FormFieldSpec.of(field).defaultValue).isEqualTo("Blue")
    }
}
