// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.rules.impl

import app.openscanner.core.model.Automation
import app.openscanner.core.model.AutomationId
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
import app.openscanner.core.model.TagId
import app.openscanner.core.model.TextMatcher
import app.openscanner.core.model.TextSubject
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonObject
import org.junit.Test

/**
 * The sentence each trigger reads as (R.7, A2), with the English words of this module's strings, and the rules the sentence is
 * built by: whole templates with positional placeholders, the changeable words emphasised, lists joined the language's way.
 */
class AutomationSentenceTest {
    private val receipts = FolderId("f-receipts")
    private val tax = TagId("t-tax")

    private fun automation(trigger: AutomationTrigger, steps: List<AutomationStep>, conditions: RuleCondition = RuleCondition.Group()) =
        Automation(id = AutomationId("a"), name = "A", trigger = trigger, conditions = conditions, steps = steps)

    private fun text(automation: Automation): String = SentenceFormat.text(AutomationSentence.render(automation, EnglishWords))

    @Test
    fun `the board's receipt automation reads as one sentence`() {
        val sentence = text(
            automation(
                AutomationTrigger.Scanned(SourceMode.RECEIPT),
                listOf(AutomationStep.ReadTotals, AutomationStep.AddToExpenses(null), AutomationStep.MoveToFolder(receipts)),
            ),
        )
        assertThat(sentence).isEqualTo("When a receipt is scanned, read its totals, add it to Expenses and file it in Receipts 2026.")
    }

    @Test
    fun `each trigger has its own opening`() {
        val step = listOf(AutomationStep.AddTags(listOf(tax)))
        assertThat(text(automation(AutomationTrigger.Scanned(null), step))).isEqualTo("When a document is scanned, tag it Tax.")
        assertThat(text(automation(AutomationTrigger.Imported, step))).isEqualTo("When a document is imported, tag it Tax.")
        assertThat(text(automation(AutomationTrigger.Finished, step))).isEqualTo("When a document has been read, tag it Tax.")
        assertThat(text(automation(AutomationTrigger.Scheduled(Cadence.MONTHLY), step)))
            .isEqualTo("Once a month, for every document, tag it Tax.")
        assertThat(text(automation(AutomationTrigger.Manual, step))).isEqualTo("When I tap Run, tag it Tax.")
        assertThat(text(automation(AutomationTrigger.OtherApp, emptyList())))
            .isEqualTo("When Tasker, MacroDroid or Automate asks, scan a document, share it, upload it or search the library.")
    }

    @Test
    fun `a recipe reads as I tap Run with its file steps`() {
        val sentence = text(
            automation(
                AutomationTrigger.Manual,
                listOf(
                    AutomationStep.FileStep("compress", JsonObject(emptyMap())),
                    AutomationStep.FileStep("page-numbers", JsonObject(emptyMap())),
                    AutomationStep.SendTo("drive"),
                ),
            ),
        )
        assertThat(sentence).isEqualTo("When I tap Run, make it smaller, add page numbers and share it with Google Drive.")
    }

    @Test
    fun `conditions read as and it mentions, joined by and or by or`() {
        val mentions = RuleCondition.TextContains(terms = "Lidl, Aldi")
        val all = automation(
            AutomationTrigger.Scanned(SourceMode.RECEIPT),
            listOf(AutomationStep.ReadTotals),
            RuleCondition.Group(all = true, items = listOf(mentions)),
        )
        assertThat(text(all)).isEqualTo("When a receipt is scanned and it mentions Lidl, Aldi, read its totals.")

        val any = automation(
            AutomationTrigger.Finished,
            listOf(AutomationStep.SetPinned(true)),
            RuleCondition.Group(all = false, items = listOf(mentions, RuleCondition.DocumentTypeIs(DocumentType.RECEIPT))),
        )
        assertThat(text(any)).isEqualTo("When a document has been read and it mentions Lidl, Aldi or it is a receipt, pin it.")
    }

    @Test
    fun `a text condition says where it looks and how it matches (A11e)`() {
        val title = automation(
            AutomationTrigger.Finished,
            listOf(AutomationStep.SetPinned(true)),
            RuleCondition.Group(items = listOf(RuleCondition.TextContains(subject = TextSubject.TITLE, terms = "Invoice"))),
        )
        assertThat(text(title)).isEqualTo("When a document has been read and its name mentions Invoice, pin it.")

        val pattern = automation(
            AutomationTrigger.Finished,
            listOf(AutomationStep.SetPinned(true)),
            RuleCondition.Group(
                items = listOf(RuleCondition.TextContains(matcher = TextMatcher.REGEX, terms = "\\d{4}")),
            ),
        )
        assertThat(text(pattern)).isEqualTo("When a document has been read and it mentions \\d{4} (a pattern), pin it.")
    }

    @Test
    fun `the changeable words are emphasised and the rest is not`() {
        val spans = AutomationSentence.render(
            automation(AutomationTrigger.Scanned(SourceMode.RECEIPT), listOf(AutomationStep.MoveToFolder(receipts))),
            EnglishWords,
        )
        assertThat(spans.filter { it.emphasis }.map { it.text }).containsExactly("a receipt", "Receipts 2026").inOrder()
        assertThat(spans.filterNot { it.emphasis }.joinToString("") { it.text }).isEqualTo("When  is scanned, file it in .")
    }

    @Test
    fun `a rename step names its parts, with the name's words bold`() {
        val spans = AutomationSentence.step(AutomationStep.Rename("{date:yyyy-MM-dd} {issuer}"), EnglishWords)
        assertThat(SentenceFormat.text(spans)).isEqualTo("rename it Date · Issuer")
        assertThat(spans.filter { it.emphasis }.map { it.text }).containsExactly("Date · Issuer")
    }

    @Test
    fun `every step of the shared list has its words`() {
        val steps = listOf(
            AutomationStep.Rename("{date:yyyy-MM-dd} {issuer}"),
            AutomationStep.MoveToFolder(null),
            AutomationStep.RemoveTags(listOf(tax)),
            AutomationStep.SetColor(DocumentColor.SAGE),
            AutomationStep.SetColor(null),
            AutomationStep.SetPinned(false),
            AutomationStep.AddToExpenses(ExpenseCategoryId("c-food")),
            AutomationStep.FileStep("make-searchable"),
            AutomationStep.FileStep("watermark"),
            AutomationStep.FileStep("protect"),
            AutomationStep.FileStep("from-a-newer-build"),
        )
        assertThat(steps.map { SentenceFormat.text(AutomationSentence.step(it, EnglishWords)) }).containsExactly(
            "rename it Date · Issuer",
            "take it out of its folder",
            "take off Tax",
            "mark it Sage",
            "clear its colour",
            "unpin it",
            "add it to Groceries",
            "make it searchable",
            "add a watermark",
            "protect it with a password",
            "run a step from a newer version",
        ).inOrder()
    }

    @Test
    fun `a list of three or more joins the language's way`() {
        val items = listOf("a", "b", "c", "d").map { listOf(Span(it)) }
        assertThat(SentenceFormat.text(AutomationSentence.join(items, EnglishWords, or = false))).isEqualTo("a, b, c and d")
        assertThat(SentenceFormat.text(AutomationSentence.join(items.take(2), EnglishWords, or = true))).isEqualTo("a or b")
        assertThat(AutomationSentence.join(emptyList(), EnglishWords, or = false)).isEmpty()
    }

    @Test
    fun `a template may put its placeholders in any order`() {
        val spans = SentenceFormat.format("%2\$s, then %1\$s (100%%)", listOf(listOf(Span("one", true)), listOf(Span("two"))))
        assertThat(SentenceFormat.text(spans)).isEqualTo("two, then one (100%)")
        assertThat(spans.first { it.emphasis }.text).isEqualTo("one")
    }

    @Test
    fun `a naming template shows its tokens as words, never braces`() {
        assertThat(TemplateParts.label("{date:yyyy-MM-dd} {issuer|title}", { it.replaceFirstChar(Char::uppercase) }, " · "))
            .isEqualTo("Date · Issuer")
    }

    /** This module's English strings, as the screens read them. */
    private object EnglishWords : SentenceWords {
        override fun template(key: SentenceKey): String = when (key) {
            SentenceKey.WHEN_SCANNED_ANY -> "When a document is scanned"
            SentenceKey.WHEN_SCANNED_MODE -> "When %1\$s is scanned"
            SentenceKey.WHEN_IMPORTED -> "When a document is imported"
            SentenceKey.WHEN_FINISHED -> "When a document has been read"
            SentenceKey.EVERY -> "Once a %1\$s, for every document"
            SentenceKey.WHEN_I_TAP_RUN -> "When %1\$s"
            SentenceKey.TAP_RUN -> "I tap Run"
            SentenceKey.WHEN_APP_ASKS -> "When %1\$s asks"
            SentenceKey.OTHER_APP_SENTENCE -> "%1\$s, scan a document, share it, upload it or search the library."
            SentenceKey.SENTENCE -> "%1\$s, %2\$s."
            SentenceKey.SENTENCE_CONDITIONS -> "%1\$s and %2\$s, %3\$s."
            SentenceKey.SENTENCE_NO_STEPS -> "%1\$s, nothing yet."
            SentenceKey.LIST_TWO, SentenceKey.LIST_END -> "%1\$s and %2\$s"
            SentenceKey.LIST_START, SentenceKey.LIST_MIDDLE, SentenceKey.OR_START, SentenceKey.OR_MIDDLE -> "%1\$s, %2\$s"
            SentenceKey.OR_TWO, SentenceKey.OR_END -> "%1\$s or %2\$s"
            SentenceKey.COND_MENTIONS -> "it mentions %1\$s"
            SentenceKey.COND_MENTIONS_TITLE -> "its name mentions %1\$s"
            SentenceKey.COND_MENTIONS_ISSUER -> "who sent it mentions %1\$s"
            SentenceKey.COND_MATCH_HOW -> "%1\$s (%2\$s)"
            SentenceKey.COND_IS_TYPE -> "it is %1\$s"
            SentenceKey.COND_TAGGED -> "it is tagged %1\$s"
            SentenceKey.COND_NOT_TAGGED -> "it is not tagged %1\$s"
            SentenceKey.COND_IN_FOLDER -> "it is in %1\$s"
            SentenceKey.COND_SCANNED_AS -> "it was scanned as %1\$s"
            SentenceKey.COND_PAGES -> "its pages are %1\$s %2\$s"
            SentenceKey.COND_FIELD -> "its %1\$s is %2\$s %3\$s"
            SentenceKey.COND_GROUP -> "%1\$s more conditions match"
            SentenceKey.STEP_RENAME -> "rename it %1\$s"
            SentenceKey.STEP_MOVE -> "file it in %1\$s"
            SentenceKey.STEP_MOVE_TOP -> "take it out of its folder"
            SentenceKey.STEP_ADD_TAGS -> "tag it %1\$s"
            SentenceKey.STEP_REMOVE_TAGS -> "take off %1\$s"
            SentenceKey.STEP_COLOUR -> "mark it %1\$s"
            SentenceKey.STEP_COLOUR_CLEAR -> "clear its colour"
            SentenceKey.STEP_PIN -> "pin it"
            SentenceKey.STEP_UNPIN -> "unpin it"
            SentenceKey.STEP_SEND -> "share it with %1\$s"
            SentenceKey.STEP_READ_TOTALS -> "read its totals"
            SentenceKey.STEP_ADD_EXPENSES -> "add it to %1\$s"
            SentenceKey.STEP_MAKE_SMALLER -> "make it smaller"
            SentenceKey.STEP_MAKE_SEARCHABLE -> "make it searchable"
            SentenceKey.STEP_PAGE_NUMBERS -> "add page numbers"
            SentenceKey.STEP_WATERMARK -> "add a watermark"
            SentenceKey.STEP_PROTECT -> "protect it with a password"
            SentenceKey.STEP_OTHER_FILE -> "run %1\$s"
        }

        override fun modeNoun(mode: SourceMode): String = if (mode == SourceMode.RECEIPT) "a receipt" else "a document"

        override fun typeNoun(type: DocumentType): String = if (type == DocumentType.RECEIPT) "a receipt" else "a document"

        override fun renameTemplate(template: String): String =
            TemplateParts.label(template, { it.replaceFirstChar(Char::uppercase) }, " · ")

        override fun cadence(cadence: Cadence): String = when (cadence) {
            Cadence.DAILY -> "day"
            Cadence.WEEKLY -> "week"
            Cadence.MONTHLY -> "month"
        }

        override fun folder(id: FolderId): String = if (id.value == "f-receipts") "Receipts 2026" else "a folder that is gone"

        override fun tag(id: TagId): String = if (id.value == "t-tax") "Tax" else "a tag that is gone"

        override fun matcher(matcher: TextMatcher): String = when (matcher) {
            TextMatcher.ANY_WORD -> "any of the words"
            TextMatcher.ALL_WORDS -> "all of the words"
            TextMatcher.EXACT_PHRASE -> "an exact phrase"
            TextMatcher.REGEX -> "a pattern"
            TextMatcher.FUZZY -> "typos allowed"
        }

        override fun destination(id: String): String = if (id == "drive") "Google Drive" else "another place"

        override fun colour(colour: DocumentColor): String = colour.name.lowercase().replaceFirstChar(Char::uppercase)

        override fun category(id: ExpenseCategoryId?): String = if (id == null) "Expenses" else "Groceries"

        override fun fileStep(type: String): String = "a step from a newer version"

        override fun otherApps(): String = "Tasker, MacroDroid or Automate"

        override fun field(field: String): String = field.lowercase()

        override fun op(op: CompareOp): String = if (op == CompareOp.AT_LEAST) "at least" else "is"
    }
}
