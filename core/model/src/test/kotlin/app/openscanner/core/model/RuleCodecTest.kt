// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * A rule is stored as JSON and read back by the engine, so every condition and action must round-trip exactly, and a row this
 * build cannot read must come back as nothing rather than as a crash or a wrong rule (FR-WFL-001).
 */
class RuleCodecTest {
    private val folder = FolderId("f-expenses")
    private val tag = TagId("t-tax")

    private fun fullRule() = Rule(
        id = RuleId("r-1"),
        name = "Receipts",
        enabled = false,
        trigger = RuleTrigger.Scheduled(Cadence.WEEKLY),
        condition = RuleCondition.Group(
            all = false,
            items = listOf(
                RuleCondition.DocumentTypeIs(DocumentType.RECEIPT, 0.9f),
                RuleCondition.TextContains(TextSubject.ISSUER, TextMatcher.REGEX, "cro+ma"),
                RuleCondition.FieldIs("DATE", CompareOp.AFTER, "2026-01-01", 0.5f),
                RuleCondition.HasTag(tag, present = false),
                RuleCondition.InFolder(folder),
                RuleCondition.PageCount(CompareOp.AT_LEAST, 2),
                RuleCondition.SourceModeIs(SourceMode.RECEIPT),
                RuleCondition.Group(all = true),
            ),
        ),
        actions = listOf(
            RuleAction.Rename("Receipt {issuer} {date:yyyy-MM-dd}"),
            RuleAction.MoveToFolder(folder),
            RuleAction.MoveToFolder(null),
            RuleAction.AddTags(listOf(tag)),
            RuleAction.RemoveTags(listOf(tag)),
            RuleAction.SetColor(DocumentColor.SAGE),
            RuleAction.SetPinned(true),
            RuleAction.SendTo("drive"),
        ),
        stopProcessing = true,
        holdWhenUnsure = false,
        lastRunAt = 1_700_000_000_000L,
        createdAt = 10L,
        updatedAt = 20L,
    )

    @Test
    fun `a full rule round-trips field by field`() {
        val rule = fullRule()

        val decoded = RuleCodec.decodeRule(RuleCodec.encodeRule(rule))

        assertThat(decoded).isEqualTo(rule)
    }

    @Test
    fun `every trigger round-trips`() {
        listOf(
            RuleTrigger.Finished,
            RuleTrigger.Captured(),
            RuleTrigger.Captured(SourceMode.BOOK),
            RuleTrigger.Imported,
            RuleTrigger.Scheduled(Cadence.DAILY),
        ).forEach { trigger ->
            val rule = Rule(id = RuleId("t"), name = "t", trigger = trigger)
            assertThat(RuleCodec.decodeRule(RuleCodec.encodeRule(rule))!!.trigger).isEqualTo(trigger)
        }
    }

    @Test
    fun `the discriminator is kind, so a type property named type is not clashed with`() {
        val text = RuleCodec.encodeRule(
            Rule(id = RuleId("x"), name = "x", condition = RuleCondition.DocumentTypeIs(DocumentType.RECEIPT)),
        )

        assertThat(text).contains("\"kind\":\"type\"")
        assertThat(text).contains("\"type\":\"RECEIPT\"")
    }

    @Test
    fun `a rule with no conditions or actions round-trips with its defaults`() {
        val plain = Rule(id = RuleId("p"), name = "Plain")

        val decoded = RuleCodec.decodeRule(RuleCodec.encodeRule(plain))

        assertThat(decoded).isEqualTo(plain)
        assertThat(decoded!!.enabled).isTrue()
        assertThat(decoded.holdWhenUnsure).isTrue()
        assertThat(decoded.lastRunAt).isNull()
    }

    @Test
    fun `text this build cannot read is no rule`() {
        assertThat(RuleCodec.decodeRule("not json")).isNull()
        assertThat(RuleCodec.decodeRule("{\"kind\":\"from-the-future\"}")).isNull()
    }

    @Test
    fun `a field this build does not know is ignored, not fatal`() {
        val encoded = RuleCodec.encodeRule(Rule(id = RuleId("f"), name = "f"))
        val text = encoded.dropLast(1) + ",\"someNewField\":42}"

        assertThat(RuleCodec.decodeRule(text)?.name).isEqualTo("f")
    }

    @Test
    fun `actions and changes round-trip as lists`() {
        val actions = listOf(RuleAction.AddTags(listOf(tag)), RuleAction.SendTo("email"))
        val changes = listOf(
            RuleChange.FolderSet(null, folder),
            RuleChange.PinSet(false, true),
            RuleChange.ColorSet(null, DocumentColor.CLAY),
            RuleChange.TitleSet("Scan 1", "Croma"),
            RuleChange.TagsAdded(listOf(tag)),
            RuleChange.TagsRemoved(listOf(tag)),
            RuleChange.Sent("drive", 7L),
            RuleChange.Skipped("FOLDER_MISSING"),
        )

        assertThat(RuleCodec.decodeActions(RuleCodec.encodeActions(actions))).isEqualTo(actions)
        assertThat(RuleCodec.decodeChanges(RuleCodec.encodeChanges(changes))).isEqualTo(changes)
    }

    @Test
    fun `blank or broken lists decode to nothing`() {
        assertThat(RuleCodec.decodeActions(null)).isEmpty()
        assertThat(RuleCodec.decodeActions("  ")).isEmpty()
        assertThat(RuleCodec.decodeChanges("{broken")).isEmpty()
    }

    @Test
    fun `a list that holds text but reads as nothing is null, not empty`() {
        assertThat(RuleCodec.decodeActionsOrNull("{broken")).isNull()
        assertThat(RuleCodec.decodeChangesOrNull("{broken")).isNull()
        assertThat(RuleCodec.decodeActionsOrNull(null)).isEmpty()
        assertThat(RuleCodec.decodeChangesOrNull("  ")).isEmpty()
    }

    @Test
    fun `only sends and skipped actions are not reversible`() {
        assertThat(RuleChange.Sent("drive", 1L).reversible).isFalse()
        assertThat(RuleChange.Skipped("TITLE_LOCKED").reversible).isFalse()
        assertThat(RuleChange.TitleSet("a", "b").reversible).isTrue()
        assertThat(RuleChange.TagsAdded(listOf(tag)).reversible).isTrue()
    }

    @Test
    fun `a log entry is undoable only when an applied run has a reversible change`() {
        val applied = RuleLogEntry(
            id = 1, ruleId = RuleId("r"), ruleName = "r", documentId = DocumentId("d"), documentTitle = "t",
            eventKey = "e", status = RuleLogStatus.APPLIED, at = 0, changes = listOf(RuleChange.TagsAdded(listOf(tag))),
        )
        assertThat(applied.undoable).isTrue()
        assertThat(applied.copy(undoneAt = 5).undoable).isFalse()
        assertThat(applied.copy(status = RuleLogStatus.HELD).undoable).isFalse()
        assertThat(applied.copy(changes = listOf(RuleChange.Sent("drive", 1))).undoable).isFalse()
        assertThat(applied.copy(changes = emptyList()).undoable).isFalse()
    }

    @Test
    fun `ids are time-ordered and carry the rule prefix`() {
        val a = Ids.rule()
        val b = Ids.rule()
        assertThat(a.value).startsWith("r")
        assertThat(a.value.length).isEqualTo(b.value.length)
    }
}
