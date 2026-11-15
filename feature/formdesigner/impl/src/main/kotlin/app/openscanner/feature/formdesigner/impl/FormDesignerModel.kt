// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.formdesigner.impl

import app.openscanner.engine.pdf.form.FormDesignKind
import app.openscanner.engine.pdf.form.FormFieldOption
import app.openscanner.engine.pdf.form.FormFieldScripts
import app.openscanner.engine.pdf.form.FormFieldSpec
import app.openscanner.engine.pdf.form.PdfFormField
import app.openscanner.engine.pdf.forms.FieldNamer
import app.openscanner.engine.pdf.forms.FieldProposal
import app.openscanner.engine.pdf.forms.FormDesignRules
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * What the palette places (M4 4.2, FR-FRM-006). Each tool is one kind of field; a multiline field is a text field with the multiline
 * flag, and a date field is a text field with the date format and keystroke scripts, as Acrobat makes them. [SELECT] changes nothing.
 */
enum class DesignTool(val kind: FormDesignKind?, val multiline: Boolean = false, val date: Boolean = false) {
    SELECT(null),
    TEXT(FormDesignKind.TEXT),
    MULTILINE(FormDesignKind.TEXT, multiline = true),
    DATE(FormDesignKind.TEXT, date = true),
    CHECKBOX(FormDesignKind.CHECKBOX),
    RADIO(FormDesignKind.RADIO_GROUP),
    COMBO(FormDesignKind.COMBO_BOX),
    LIST(FormDesignKind.LIST_BOX),
    BUTTON(FormDesignKind.PUSH_BUTTON),
    SIGNATURE(FormDesignKind.SIGNATURE),
    ;

    /** Whether a drag or tap with this tool places a field. */
    val places: Boolean get() = kind != null
}

/** The lists the designer opens over its page: none, the tab order, the calculation order, or the proposed fields. */
enum class DesignSheet { NONE, TAB_ORDER, CALCULATION, PROPOSALS }

/**
 * The property panel's text, for one field: a field already in the file (its [id] is set), or a new one (`id` 0) that is not yet made.
 * [originalName] is the name the field had when it was opened, so a name is checked against the other fields only.
 */
data class FieldDraft(
    val id: Int,
    val originalName: String,
    val page: Int,
    val kind: FormDesignKind,
    val rect: PdfRect,
    val name: String,
    val tooltip: String = "",
    val required: Boolean = false,
    val readOnly: Boolean = false,
    val multiline: Boolean = false,
    val password: Boolean = false,
    val comb: Boolean = false,
    val editableChoice: Boolean = false,
    val multiSelect: Boolean = false,
    val defaultValue: String = "",
    val maxLength: String = "",
    val options: String = "",
    val onState: String = "",
    val keystroke: String = "",
    val format: String = "",
    val validate: String = "",
    val calculate: String = "",
    /** The options the field already has, with the export values they store, so an edit keeps the value of an unchanged label. */
    val knownOptions: List<FormFieldOption> = emptyList(),
) {
    /** The spec the panel's text describes. Only the flags that apply to [kind] are set, so the file never carries a stray one. */
    fun spec(): FormFieldSpec = FormFieldSpec(
        name = name.trim(),
        kind = kind,
        rect = rect,
        tooltip = tooltip.trim(),
        required = required,
        readOnly = readOnly,
        multiline = multiline && kind == FormDesignKind.TEXT,
        password = password && kind == FormDesignKind.TEXT,
        comb = comb && kind == FormDesignKind.TEXT,
        editableChoice = editableChoice && kind == FormDesignKind.COMBO_BOX,
        multiSelect = multiSelect && kind == FormDesignKind.LIST_BOX,
        defaultValue = defaultValue,
        maxLength = FormDesignerModel.parseLength(maxLength),
        options = FormDesignerModel.parseOptions(options, kind, knownOptions),
        onState = onState.trim(),
        scripts = FormFieldScripts(
            keystroke = keystroke.trim().ifEmpty { null },
            format = format.trim().ifEmpty { null },
            validate = validate.trim().ifEmpty { null },
            calculate = calculate.trim().ifEmpty { null },
        ),
    )

    companion object {
        /** The draft of a field already in the file, as its panel starts. */
        fun of(field: PdfFormField): FieldDraft {
            val spec = FormFieldSpec.of(field)
            return FieldDraft(
                id = field.id,
                originalName = field.name,
                page = field.page,
                kind = spec.kind,
                rect = field.rect,
                name = field.name,
                tooltip = field.tooltip,
                required = field.required,
                readOnly = field.readOnly,
                multiline = field.multiline,
                password = field.password,
                comb = field.comb,
                editableChoice = field.editableChoice,
                multiSelect = field.multiSelect,
                defaultValue = field.defaultValue,
                maxLength = if (field.maxLength > 0) field.maxLength.toString() else "",
                options = field.options.joinToString("\n") { it.label },
                onState = field.onState.orEmpty(),
                keystroke = field.scripts.keystroke.orEmpty(),
                format = field.scripts.format.orEmpty(),
                validate = field.scripts.validate.orEmpty(),
                calculate = field.scripts.calculate.orEmpty(),
                knownOptions = field.options,
            )
        }

        /**
         * The draft of a field the designer is about to make, with the tool's kind and flags. [dayFirst] writes a date field's scripts in day,
         * month, year order (R11a-008); the caller passes [FormDesignerModel.dayFirst] for the person's locale, and the default keeps the
         * month-first scripts every field has always had.
         */
        fun new(tool: DesignTool, page: Int, rect: PdfRect, name: String, dayFirst: Boolean = false): FieldDraft {
            val kind = requireNotNull(tool.kind) { "The select tool makes no field" }
            return FieldDraft(
                id = 0,
                originalName = "",
                page = page,
                kind = kind,
                rect = rect,
                name = name,
                multiline = tool.multiline,
                keystroke = if (tool.date) FormDesignerModel.dateKeystrokeScript(dayFirst) else "",
                format = if (tool.date) FormDesignerModel.dateFormatScript(dayFirst) else "",
                onState = if (kind == FormDesignKind.CHECKBOX) FormDesignRules.DEFAULT_ON_STATE else "",
            )
        }
    }
}

/** One row of the proposals list: a field the detector found, and whether the person keeps it. */
data class ProposalRow(val proposal: FieldProposal, val selected: Boolean)

/** How sure the detector is, as a word the screen shows. */
enum class Likelihood { LIKELY, POSSIBLE }

object FormDesignerModel {
    /**
     * The keystroke and format scripts a date field carries, as Acrobat's own date field carries them: the keystroke rule checks each
     * typed value as a date, and the format rule writes the committed date in the pattern (FR-FRM-004).
     */
    const val DATE_KEYSTROKE_SCRIPT: String = "AFDate_KeystrokeEx(\"mm/dd/yyyy\");"
    const val DATE_FORMAT_SCRIPT: String = "AFDate_FormatEx(\"mm/dd/yyyy\");"
    const val DAY_FIRST_KEYSTROKE_SCRIPT: String = "AFDate_KeystrokeEx(\"dd/mm/yyyy\");"
    const val DAY_FIRST_FORMAT_SCRIPT: String = "AFDate_FormatEx(\"dd/mm/yyyy\");"

    fun dateKeystrokeScript(dayFirst: Boolean): String = if (dayFirst) DAY_FIRST_KEYSTROKE_SCRIPT else DATE_KEYSTROKE_SCRIPT

    fun dateFormatScript(dayFirst: Boolean): String = if (dayFirst) DAY_FIRST_FORMAT_SCRIPT else DATE_FORMAT_SCRIPT

    /**
     * Whether the locale writes a numeric date day first: the order of the day and month letters in the locale's short date pattern. A
     * locale whose pattern has no day (or has the month first) is month first, which is the default the scripts have always had.
     */
    fun dayFirst(locale: Locale = Locale.getDefault()): Boolean {
        val pattern = (DateFormat.getDateInstance(DateFormat.SHORT, locale) as? SimpleDateFormat)?.toPattern() ?: return false
        val day = pattern.indexOf('d')
        val month = pattern.indexOf('M')
        return day >= 0 && (month < 0 || day < month)
    }

    /** A drag shorter than this, in points, is a tap. */
    const val MIN_DRAG_PT: Float = 6f

    /** A multiline field is at least this tall, so a proposal this tall is proposed as multiline. */
    const val MULTILINE_HEIGHT_PT: Float = 36f

    /** The confidence at which a proposal is shown as likely. */
    const val LIKELY_CONFIDENCE: Float = 0.9f

    /** The size a tap places a field at, in points, by tool. */
    fun defaultRect(tool: DesignTool, page: PdfSize, x: Float, y: Float): PdfRect {
        val (width, height) = when (tool) {
            DesignTool.MULTILINE -> 160f to 48f
            DesignTool.CHECKBOX, DesignTool.RADIO -> 14f to 14f
            DesignTool.BUTTON -> 80f to 24f
            DesignTool.SIGNATURE -> 180f to 60f
            else -> 160f to 20f
        }
        val left = x.coerceIn(0f, max(0f, page.width - width))
        val top = y.coerceIn(0f, max(0f, page.height - height))
        return PdfRect(left, top, left + width, top + height)
    }

    /** The rectangle a drag from ([startX], [startY]) to ([endX], [endY]) draws, or null when it is too small to be a field. */
    fun dragRect(startX: Float, startY: Float, endX: Float, endY: Float): PdfRect? {
        val rect = PdfRect(min(startX, endX), min(startY, endY), max(startX, endX), max(startY, endY))
        return if (rect.width < MIN_DRAG_PT || rect.height < MIN_DRAG_PT) null else rect
    }

    /** The field whose box holds the point, the smallest one when boxes overlap, or null. */
    fun hitTest(fields: List<PdfFormField>, x: Float, y: Float): PdfFormField? = fields
        .filter { x >= it.rect.left && x <= it.rect.right && y >= it.rect.top && y <= it.rect.bottom }
        .minByOrNull { it.rect.width * it.rect.height }

    /** [rect] moved by ([dx], [dy]) and kept on the page. */
    fun moved(rect: PdfRect, dx: Float, dy: Float, page: PdfSize): PdfRect {
        val left = (rect.left + dx).coerceIn(0f, max(0f, page.width - rect.width))
        val top = (rect.top + dy).coerceIn(0f, max(0f, page.height - rect.height))
        return PdfRect(left, top, left + rect.width, top + rect.height)
    }

    /** A length as typed: empty is no limit (0), a number is itself, and anything else is -1 so the rules refuse it. */
    fun parseLength(text: String): Int {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return 0
        return trimmed.toIntOrNull() ?: -1
    }

    /**
     * The options of a choice, one per line, with blank lines dropped. Other kinds have none. A label the field already has
     * keeps the export value it stores (the form may store `R` for `Red`); only a new or renamed label stands for itself.
     */
    fun parseOptions(text: String, kind: FormDesignKind, known: List<FormFieldOption> = emptyList()): List<FormFieldOption> {
        if (kind != FormDesignKind.COMBO_BOX && kind != FormDesignKind.LIST_BOX) return emptyList()
        return text.lines().map { it.trim() }.filter { it.isNotEmpty() }.map { label ->
            FormFieldOption(label = label, exportValue = known.firstOrNull { it.label == label }?.exportValue ?: label)
        }
    }

    /** The spec a proposal makes: its kind and box, a name no other field uses, and the flags its kind needs. */
    fun specOf(proposal: FieldProposal, taken: Set<String>): FormFieldSpec {
        val kind = proposal.kind
        val multiline = kind == FormDesignKind.TEXT && proposal.rect.height >= MULTILINE_HEIGHT_PT
        return FormFieldSpec(
            name = FieldNamer.unique(proposal.name, taken),
            kind = kind,
            rect = proposal.rect,
            multiline = multiline,
            onState = if (kind == FormDesignKind.CHECKBOX) FormDesignRules.DEFAULT_ON_STATE else "",
        )
    }

    /** Whether a proposal's confidence reads as likely. */
    fun likelihood(confidence: Float): Likelihood = if (confidence >= LIKELY_CONFIDENCE) Likelihood.LIKELY else Likelihood.POSSIBLE

    /** The calculated fields in calculation order: the names the form lists first, in its order, then the rest as they were. */
    fun inCalculationOrder(calculated: List<PdfFormField>, order: List<String>): List<PdfFormField> {
        val rank = order.withIndex().associate { (index, name) -> name to index }
        return calculated.sortedBy { rank[it.name] ?: Int.MAX_VALUE }
    }

    /** [items] with the entry at [index] moved by [delta] (-1 up, +1 down), or unchanged when it would leave the list. */
    fun <T> reordered(items: List<T>, index: Int, delta: Int): List<T> {
        val target = index + delta
        if (index !in items.indices || target !in items.indices) return items
        return items.toMutableList().also {
            val item = it.removeAt(index)
            it.add(target, item)
        }
    }

    /** One widget per field name, the first one of each name, in the order the fields are given. */
    fun firstOfEachName(fields: List<PdfFormField>): List<PdfFormField> = fields.groupBy { it.name }.values.map { it.first() }
}
