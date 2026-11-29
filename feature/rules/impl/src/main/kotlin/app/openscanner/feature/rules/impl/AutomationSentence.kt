// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.rules.impl

import app.openscanner.core.model.Automation
import app.openscanner.core.model.AutomationStep
import app.openscanner.core.model.AutomationTrigger
import app.openscanner.core.model.Cadence
import app.openscanner.core.model.CompareOp
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.ExpenseCategoryId
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.RuleCondition
import app.openscanner.core.model.SourceMode
import app.openscanner.core.model.StepKind
import app.openscanner.core.model.TagId
import app.openscanner.core.model.TextMatcher
import app.openscanner.core.model.TextSubject
import app.openscanner.core.model.findAllIn

/*
 * The automation written as a sentence (Milestone R, R.7, pick A2): "When a receipt is scanned, read its totals, add it to
 * Expenses and file it in Receipts 2026."
 *
 * Every sentence is built from whole string resources with positional placeholders (`%1$s`), never from fragments glued in code, so
 * a translation can put the parts in its own order. The words a person can change are emphasised. Nothing here touches Android:
 * [SentenceWords] hands in the templates and names, so each trigger's sentence is tested on the JVM with English words.
 */

/** A run of text in a sentence; [emphasis] marks a word the person can change (drawn bold). */
data class Span(val text: String, val emphasis: Boolean = false)

/** The templates a sentence is built from. Each is one string resource; the Android side maps them in [ResourceSentenceWords]. */
enum class SentenceKey {
    WHEN_SCANNED_ANY,
    WHEN_SCANNED_MODE,
    WHEN_IMPORTED,
    WHEN_FINISHED,
    EVERY,
    WHEN_I_TAP_RUN,
    TAP_RUN,
    WHEN_APP_ASKS,
    OTHER_APP_SENTENCE,
    SENTENCE,
    SENTENCE_CONDITIONS,
    SENTENCE_NO_STEPS,
    LIST_TWO,
    LIST_START,
    LIST_MIDDLE,
    LIST_END,
    OR_TWO,
    OR_START,
    OR_MIDDLE,
    OR_END,
    COND_MENTIONS,
    COND_MENTIONS_TITLE,
    COND_MENTIONS_ISSUER,
    COND_MATCH_HOW,
    COND_IS_TYPE,
    COND_TAGGED,
    COND_NOT_TAGGED,
    COND_IN_FOLDER,
    COND_SCANNED_AS,
    COND_PAGES,
    COND_FIELD,
    COND_GROUP,
    STEP_RENAME,
    STEP_MOVE,
    STEP_MOVE_TOP,
    STEP_ADD_TAGS,
    STEP_REMOVE_TAGS,
    STEP_COLOUR,
    STEP_COLOUR_CLEAR,
    STEP_PIN,
    STEP_UNPIN,
    STEP_SEND,
    STEP_READ_TOTALS,
    STEP_ADD_EXPENSES,
    STEP_MAKE_SMALLER,
    STEP_MAKE_SEARCHABLE,
    STEP_PAGE_NUMBERS,
    STEP_WATERMARK,
    STEP_PROTECT,
    STEP_OTHER_FILE,
}

/** The words a sentence needs: its templates, and the names of the things it mentions, in the person's language. */
interface SentenceWords {
    fun template(key: SentenceKey): String

    /** "a receipt", "an ID card": a document of a capture mode, as a sentence names it. */
    fun modeNoun(mode: SourceMode): String

    /** "a receipt": a document of a type, as a sentence names it. */
    fun typeNoun(type: DocumentType): String

    /** The name a Rename step gives, in words ("Date · Issuer"): the tokens of its template, never braces. */
    fun renameTemplate(template: String): String

    /** "day", "week", "month". */
    fun cadence(cadence: Cadence): String

    /** A folder's name; a folder that no longer exists has a name too ("a folder that is gone"). */
    fun folder(id: FolderId): String

    /** One tag's name. */
    fun tag(id: TagId): String

    /** How a text condition matches, in words that follow "(" and ")": "all of the words", "a pattern" (A11e). */
    fun matcher(matcher: TextMatcher): String

    /** A destination's or profile's name. */
    fun destination(id: String): String

    fun colour(colour: DocumentColor): String

    /** An Expenses category's name, or "Expenses" for none. */
    fun category(id: ExpenseCategoryId?): String

    /** The name of a file step this build does not name (its recipe type). */
    fun fileStep(type: String): String

    /** "Tasker, MacroDroid or Automate". */
    fun otherApps(): String

    /** "Date", "Total": an extracted field's name. */
    fun field(field: String): String

    /** "is", "after", "at least": a comparison's words. */
    fun op(op: CompareOp): String
}

/** Fills positional placeholders (`%1$s`, `%2$s`, and plain `%s` in order) with spans. `%%` is a percent sign. */
object SentenceFormat {
    private val PLACEHOLDER = Regex("""%(?:(\d+)\$)?s|%%""")

    fun format(template: String, args: List<List<Span>>): List<Span> {
        val out = mutableListOf<Span>()
        var next = 0
        var last = 0
        for (match in PLACEHOLDER.findAllIn(template)) {
            if (match.range.first > last) out += Span(template.substring(last, match.range.first))
            if (match.value == "%%") {
                out += Span("%")
            } else {
                val index = match.groupValues[1].toIntOrNull()?.minus(1) ?: next++
                args.getOrNull(index)?.let { out += it }
            }
            last = match.range.last + 1
        }
        if (last < template.length) out += Span(template.substring(last))
        return merge(out)
    }

    /** The plain text of [spans], for TalkBack, a name or a test. */
    fun text(spans: List<Span>): String = spans.joinToString("") { it.text }

    /** Neighbouring spans of the same emphasis as one. */
    private fun merge(spans: List<Span>): List<Span> = spans.filter { it.text.isNotEmpty() }.fold(mutableListOf<Span>()) { acc, span ->
        val previous = acc.lastOrNull()
        if (previous != null && previous.emphasis == span.emphasis) {
            acc[acc.lastIndex] = previous.copy(text = previous.text + span.text)
        } else {
            acc += span
        }
        acc
    }
}

/** An automation as one sentence (A2). */
object AutomationSentence {
    fun render(automation: Automation, words: SentenceWords): List<Span> {
        if (automation.trigger is AutomationTrigger.OtherApp) return otherApps(words)
        val trigger = trigger(automation.trigger, words)
        val conditions = conditionsOf(automation.conditions)
        val steps = automation.steps.map { step(it, words) }
        val stepList = join(steps, words, or = false)
        return when {
            steps.isEmpty() -> SentenceFormat.format(words.template(SentenceKey.SENTENCE_NO_STEPS), listOf(trigger))

            conditions.items.isEmpty() -> SentenceFormat.format(words.template(SentenceKey.SENTENCE), listOf(trigger, stepList))

            else -> SentenceFormat.format(
                words.template(SentenceKey.SENTENCE_CONDITIONS),
                listOf(trigger, join(conditions.items.map { condition(it, words) }, words, or = !conditions.all), stepList),
            )
        }
    }

    /** "When Tasker, MacroDroid or Automate asks, scan a document, share it, upload it or search the library." */
    fun otherApps(words: SentenceWords): List<Span> = SentenceFormat.format(
        words.template(SentenceKey.OTHER_APP_SENTENCE),
        listOf(
            SentenceFormat.format(words.template(SentenceKey.WHEN_APP_ASKS), listOf(listOf(Span(words.otherApps(), true)))),
        ),
    )

    /** The trigger alone: "When a receipt is scanned". */
    fun trigger(trigger: AutomationTrigger, words: SentenceWords): List<Span> = when (trigger) {
        is AutomationTrigger.Scanned -> {
            when (val mode = trigger.mode) {
                null -> SentenceFormat.format(words.template(SentenceKey.WHEN_SCANNED_ANY), emptyList())
                else -> SentenceFormat.format(words.template(SentenceKey.WHEN_SCANNED_MODE), listOf(bold(words.modeNoun(mode))))
            }
        }

        AutomationTrigger.Imported -> {
            SentenceFormat.format(words.template(SentenceKey.WHEN_IMPORTED), emptyList())
        }

        AutomationTrigger.Finished -> {
            SentenceFormat.format(words.template(SentenceKey.WHEN_FINISHED), emptyList())
        }

        is AutomationTrigger.Scheduled -> {
            SentenceFormat.format(words.template(SentenceKey.EVERY), listOf(bold(words.cadence(trigger.every))))
        }

        AutomationTrigger.Manual -> {
            SentenceFormat.format(words.template(SentenceKey.WHEN_I_TAP_RUN), listOf(bold(words.template(SentenceKey.TAP_RUN))))
        }

        AutomationTrigger.OtherApp -> {
            SentenceFormat.format(words.template(SentenceKey.WHEN_APP_ASKS), listOf(bold(words.otherApps())))
        }
    }

    /** One condition: "it mentions Lidl, Aldi". */
    fun condition(condition: RuleCondition, words: SentenceWords): List<Span> = when (condition) {
        is RuleCondition.TextContains -> {
            // The sentence says where the words are looked for and how they match, so it is what the condition does (A11e).
            val key = when (condition.subject) {
                TextSubject.TEXT -> SentenceKey.COND_MENTIONS
                TextSubject.TITLE -> SentenceKey.COND_MENTIONS_TITLE
                TextSubject.ISSUER -> SentenceKey.COND_MENTIONS_ISSUER
            }
            val mentions = SentenceFormat.format(words.template(key), listOf(bold(condition.terms.trim())))
            if (condition.matcher == TextMatcher.ANY_WORD) {
                mentions
            } else {
                SentenceFormat.format(
                    words.template(SentenceKey.COND_MATCH_HOW),
                    listOf(mentions, plain(words.matcher(condition.matcher))),
                )
            }
        }

        is RuleCondition.DocumentTypeIs -> {
            SentenceFormat.format(words.template(SentenceKey.COND_IS_TYPE), listOf(bold(words.typeNoun(condition.type))))
        }

        is RuleCondition.HasTag -> {
            SentenceFormat.format(
                words.template(if (condition.present) SentenceKey.COND_TAGGED else SentenceKey.COND_NOT_TAGGED),
                listOf(bold(words.tag(condition.tag))),
            )
        }

        is RuleCondition.InFolder -> {
            SentenceFormat.format(words.template(SentenceKey.COND_IN_FOLDER), listOf(bold(words.folder(condition.folder))))
        }

        is RuleCondition.SourceModeIs -> {
            SentenceFormat.format(words.template(SentenceKey.COND_SCANNED_AS), listOf(bold(words.modeNoun(condition.mode))))
        }

        is RuleCondition.PageCount -> {
            SentenceFormat.format(
                words.template(SentenceKey.COND_PAGES),
                listOf(plain(words.op(condition.op)), bold(condition.count.toString())),
            )
        }

        is RuleCondition.FieldIs -> {
            SentenceFormat.format(
                words.template(SentenceKey.COND_FIELD),
                listOf(plain(words.field(condition.field)), plain(words.op(condition.op)), bold(condition.operand.trim())),
            )
        }

        is RuleCondition.Group -> {
            SentenceFormat.format(words.template(SentenceKey.COND_GROUP), listOf(bold(condition.items.size.toString())))
        }
    }

    /** One step: "file it in Receipts 2026". */
    fun step(step: AutomationStep, words: SentenceWords): List<Span> = when (step) {
        is AutomationStep.Rename -> {
            SentenceFormat.format(
                words.template(SentenceKey.STEP_RENAME),
                listOf(bold(words.renameTemplate(step.template))),
            )
        }

        is AutomationStep.MoveToFolder -> {
            when (val folder = step.folder) {
                null -> SentenceFormat.format(words.template(SentenceKey.STEP_MOVE_TOP), emptyList())
                else -> SentenceFormat.format(words.template(SentenceKey.STEP_MOVE), listOf(bold(words.folder(folder))))
            }
        }

        is AutomationStep.AddTags -> {
            SentenceFormat.format(words.template(SentenceKey.STEP_ADD_TAGS), listOf(tags(step.tags, words)))
        }

        is AutomationStep.RemoveTags -> {
            SentenceFormat.format(words.template(SentenceKey.STEP_REMOVE_TAGS), listOf(tags(step.tags, words)))
        }

        is AutomationStep.SetColor -> {
            when (val colour = step.color) {
                null -> SentenceFormat.format(words.template(SentenceKey.STEP_COLOUR_CLEAR), emptyList())
                else -> SentenceFormat.format(words.template(SentenceKey.STEP_COLOUR), listOf(bold(words.colour(colour))))
            }
        }

        is AutomationStep.SetPinned -> {
            SentenceFormat.format(words.template(if (step.pinned) SentenceKey.STEP_PIN else SentenceKey.STEP_UNPIN), emptyList())
        }

        is AutomationStep.SendTo -> {
            SentenceFormat.format(words.template(SentenceKey.STEP_SEND), listOf(bold(words.destination(step.destinationId))))
        }

        AutomationStep.ReadTotals -> {
            SentenceFormat.format(words.template(SentenceKey.STEP_READ_TOTALS), emptyList())
        }

        is AutomationStep.AddToExpenses -> {
            SentenceFormat.format(words.template(SentenceKey.STEP_ADD_EXPENSES), listOf(bold(words.category(step.categoryId))))
        }

        is AutomationStep.FileStep -> {
            when (StepKind.of(step)) {
                StepKind.MAKE_SMALLER -> SentenceFormat.format(words.template(SentenceKey.STEP_MAKE_SMALLER), emptyList())
                StepKind.MAKE_SEARCHABLE -> SentenceFormat.format(words.template(SentenceKey.STEP_MAKE_SEARCHABLE), emptyList())
                StepKind.PAGE_NUMBERS -> SentenceFormat.format(words.template(SentenceKey.STEP_PAGE_NUMBERS), emptyList())
                StepKind.WATERMARK -> SentenceFormat.format(words.template(SentenceKey.STEP_WATERMARK), emptyList())
                StepKind.PROTECT -> SentenceFormat.format(words.template(SentenceKey.STEP_PROTECT), emptyList())
                else -> SentenceFormat.format(words.template(SentenceKey.STEP_OTHER_FILE), listOf(bold(words.fileStep(step.type))))
            }
        }
    }

    /** Items as one list in the person's language: "a, b and c" (or "a, b or c"). */
    fun join(items: List<List<Span>>, words: SentenceWords, or: Boolean): List<Span> {
        if (items.isEmpty()) return emptyList()
        if (items.size == 1) return items.single()
        val two = words.template(if (or) SentenceKey.OR_TWO else SentenceKey.LIST_TWO)
        if (items.size == 2) return SentenceFormat.format(two, items)
        val start = words.template(if (or) SentenceKey.OR_START else SentenceKey.LIST_START)
        val middle = words.template(if (or) SentenceKey.OR_MIDDLE else SentenceKey.LIST_MIDDLE)
        val end = words.template(if (or) SentenceKey.OR_END else SentenceKey.LIST_END)
        var joined = SentenceFormat.format(start, listOf(items[0], items[1]))
        for (index in 2 until items.lastIndex) joined = SentenceFormat.format(middle, listOf(joined, items[index]))
        return SentenceFormat.format(end, listOf(joined, items.last()))
    }

    private fun tags(ids: List<TagId>, words: SentenceWords): List<Span> = join(ids.map { bold(words.tag(it)) }, words, or = false)

    /** The conditions as one flat group: the editor's all-of or any-of list. */
    private fun conditionsOf(condition: RuleCondition): RuleCondition.Group =
        condition as? RuleCondition.Group ?: RuleCondition.Group(all = true, items = listOf(condition))

    private fun bold(text: String): List<Span> = listOf(Span(text, emphasis = true))

    private fun plain(text: String): List<Span> = listOf(Span(text))
}
