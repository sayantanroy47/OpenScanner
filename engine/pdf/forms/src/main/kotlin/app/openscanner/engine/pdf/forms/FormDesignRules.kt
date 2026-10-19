// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import app.openscanner.engine.pdf.form.FormDesignKind
import app.openscanner.engine.pdf.form.FormFieldSpec
import app.openscanner.engine.pdf.form.FormRadioOption
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize
import java.util.Locale

/** Why a field cannot be saved as the person set it. Each one is shown as a plain sentence beside the field. */
enum class FormDesignProblem {
    NAME_EMPTY,
    NAME_TOO_LONG,
    NAME_HAS_DOT,
    NAME_TAKEN,
    TOO_SMALL,
    OUTSIDE_PAGE,
    MAX_LENGTH_NEGATIVE,
    COMB_NEEDS_LENGTH,
    COMB_AND_MULTILINE,
    MULTILINE_AND_PASSWORD,
    OPTION_LABEL_EMPTY,
    OPTION_DUPLICATE,
    RADIO_NEEDS_TWO,
    ON_STATE_INVALID,
}

/** Something the form will save, but that the app will not run: a script outside the Acrobat subset (FR-FRM-004). */
enum class FormDesignWarning {
    SCRIPT_NOT_RUN,
}

/** The checks a field must pass before it is written (FR-FRM-006). [problems] block the save; [warnings] are shown and do not. */
data class FormDesignCheck(
    val problems: List<FormDesignProblem>,
    val warnings: List<FormDesignWarning>,
) {
    val ok: Boolean get() = problems.isEmpty()
}

/**
 * The rules a designed field follows, checked before the document is changed (M4 4.2, FR-FRM-006). The rules mirror what a form can hold:
 * a name the form's scripts can refer to (no dots, unique), a box that lies on its page and is big enough to type into, a comb field that
 * has a length, and a check box or radio button whose on-state is a plain name.
 */
object FormDesignRules {
    const val MAX_NAME_LENGTH: Int = 120
    const val MIN_SIZE_PT: Float = 6f

    /** The characters an on-state name may not contain: a PDF name ends at white space and at delimiters. */
    private val ON_STATE_BAD = Regex("[\\s/()<>\\[\\]{}%#]")

    /**
     * The checks for [spec] on a page of [page] size. [takenNames] are the names the other fields of the form use; the field's own name
     * is not among them when it is being edited.
     */
    fun check(spec: FormFieldSpec, page: PdfSize, takenNames: Set<String>): FormDesignCheck {
        val problems = ArrayList<FormDesignProblem>()
        val name = spec.name.trim()
        when {
            name.isEmpty() -> problems += FormDesignProblem.NAME_EMPTY
            name.length > MAX_NAME_LENGTH -> problems += FormDesignProblem.NAME_TOO_LONG
            name.contains('.') -> problems += FormDesignProblem.NAME_HAS_DOT
            name in takenNames -> problems += FormDesignProblem.NAME_TAKEN
        }
        problems += geometryProblems(spec.rect, page)
        if (spec.kind == FormDesignKind.TEXT) {
            if (spec.maxLength < 0) problems += FormDesignProblem.MAX_LENGTH_NEGATIVE
            if (spec.comb && spec.maxLength <= 0) problems += FormDesignProblem.COMB_NEEDS_LENGTH
            if (spec.comb && spec.multiline) problems += FormDesignProblem.COMB_AND_MULTILINE
            if (spec.multiline && spec.password) problems += FormDesignProblem.MULTILINE_AND_PASSWORD
        }
        if (spec.kind == FormDesignKind.CHECKBOX && ON_STATE_BAD.containsMatchIn(spec.onState)) {
            problems += FormDesignProblem.ON_STATE_INVALID
        }
        if (spec.kind == FormDesignKind.COMBO_BOX || spec.kind == FormDesignKind.LIST_BOX) {
            problems += optionProblems(spec.options.map { it.label })
        }
        return FormDesignCheck(problems.distinct(), warnings(spec))
    }

    /** The checks for a radio group named [name] with [options], on a page of [page] size. Each option's box must lie on the page. */
    fun checkRadioGroup(name: String, options: List<FormRadioOption>, page: PdfSize, takenNames: Set<String>): FormDesignCheck {
        val problems = ArrayList<FormDesignProblem>()
        val trimmed = name.trim()
        when {
            trimmed.isEmpty() -> problems += FormDesignProblem.NAME_EMPTY
            trimmed.length > MAX_NAME_LENGTH -> problems += FormDesignProblem.NAME_TOO_LONG
            trimmed.contains('.') -> problems += FormDesignProblem.NAME_HAS_DOT
            trimmed in takenNames -> problems += FormDesignProblem.NAME_TAKEN
        }
        if (options.size < 2) problems += FormDesignProblem.RADIO_NEEDS_TWO
        for (option in options) {
            problems += geometryProblems(option.rect, page)
            if (ON_STATE_BAD.containsMatchIn(option.onState)) problems += FormDesignProblem.ON_STATE_INVALID
        }
        val onStates = options.map { it.onState.trim().ifEmpty { DEFAULT_ON_STATE } }
        if (onStates.toSet().size != onStates.size) problems += FormDesignProblem.OPTION_DUPLICATE
        return FormDesignCheck(problems.distinct(), emptyList())
    }

    /** The scripts the app will not run, as warnings: the form keeps them, and the field works without them. */
    fun warnings(spec: FormFieldSpec): List<FormDesignWarning> {
        val scripts = listOfNotNull(spec.scripts.keystroke, spec.scripts.format, spec.scripts.validate, spec.scripts.calculate)
        return if (scripts.any { !AcrobatRunner.isSupported(it) }) {
            listOf(FormDesignWarning.SCRIPT_NOT_RUN)
        } else {
            emptyList()
        }
    }

    private fun geometryProblems(rect: PdfRect, page: PdfSize): List<FormDesignProblem> {
        val problems = ArrayList<FormDesignProblem>()
        if (rect.width < MIN_SIZE_PT || rect.height < MIN_SIZE_PT) problems += FormDesignProblem.TOO_SMALL
        val inside = rect.left >= -EDGE_TOLERANCE && rect.top >= -EDGE_TOLERANCE &&
            rect.right <= page.width + EDGE_TOLERANCE && rect.bottom <= page.height + EDGE_TOLERANCE
        if (!inside) problems += FormDesignProblem.OUTSIDE_PAGE
        return problems
    }

    private fun optionProblems(labels: List<String>): List<FormDesignProblem> {
        val problems = ArrayList<FormDesignProblem>()
        if (labels.any { it.isBlank() }) problems += FormDesignProblem.OPTION_LABEL_EMPTY
        val folded = labels.map { it.trim().lowercase(Locale.ROOT) }
        if (folded.toSet().size != folded.size) problems += FormDesignProblem.OPTION_DUPLICATE
        return problems
    }

    /** The on-state a check box or radio option gets when the person leaves it blank. */
    const val DEFAULT_ON_STATE: String = "Yes"

    private const val EDGE_TOLERANCE: Float = 0.5f
}
