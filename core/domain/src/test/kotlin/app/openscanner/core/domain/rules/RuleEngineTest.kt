// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.rules

import app.openscanner.core.domain.rules.Facts.EXPENSES
import app.openscanner.core.domain.rules.Facts.OTHER
import app.openscanner.core.domain.rules.Facts.TAX
import app.openscanner.core.model.Cadence
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.Rule
import app.openscanner.core.model.RuleAction
import app.openscanner.core.model.RuleChange
import app.openscanner.core.model.RuleCondition
import app.openscanner.core.model.RuleId
import app.openscanner.core.model.RuleLogStatus
import app.openscanner.core.model.RuleTrigger
import app.openscanner.core.model.SourceMode
import app.openscanner.core.model.TagId
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.util.Locale

class RuleEngineTest {
    private val clock = FixedClock()
    private val store = FakeRuleStore()
    private val docs = FakeRuleDocuments(
        docs = mutableMapOf(DocumentId("d1") to Facts.doc()),
        folderIds = setOf(EXPENSES),
    )
    private val sender = FakeRuleSender()
    private val engine = RuleEngine(store, docs, sender, clock = { clock.read() }, locale = { Locale.US })
    private val d1 = DocumentId("d1")

    private fun rule(
        id: String,
        actions: List<RuleAction>,
        condition: RuleCondition = RuleCondition.Group(all = true),
        trigger: RuleTrigger = RuleTrigger.Finished,
        stop: Boolean = false,
        hold: Boolean = true,
        enabled: Boolean = true,
    ) = Rule(
        id = RuleId(id),
        name = "Rule $id",
        enabled = enabled,
        trigger = trigger,
        condition = condition,
        actions = actions,
        stopProcessing = stop,
        holdWhenUnsure = hold,
    )

    private suspend fun save(rule: Rule) = store.save(rule)

    private val receiptRule = rule(
        id = "receipts",
        condition = RuleCondition.SourceModeIs(SourceMode.RECEIPT),
        actions = listOf(
            RuleAction.Rename("Receipt {issuer} {date:yyyy-MM-dd}"),
            RuleAction.MoveToFolder(EXPENSES),
            RuleAction.AddTags(listOf(TAX)),
            RuleAction.SetColor(DocumentColor.SAGE),
            RuleAction.SendTo("drive"),
        ),
    )

    // ---------------------------------------------------------------- applying

    @Test
    fun `a matching document is renamed, moved, tagged, coloured and sent, as one applied entry`() = runTest {
        save(receiptRule)

        val runs = engine.documentFinished(d1)

        assertThat(runs).hasSize(1)
        assertThat(runs.single().status).isEqualTo(RuleLogStatus.APPLIED)
        val facts = docs.facts(d1)!!
        assertThat(facts.title).contains("Croma")
        assertThat(facts.title).contains("2026-10-05")
        assertThat(facts.folder).isEqualTo(EXPENSES)
        assertThat(facts.tags).contains(TAX)
        assertThat(facts.color).isEqualTo(DocumentColor.SAGE)
        assertThat(sender.sent).containsExactly(d1 to "drive")
        val entry = store.entriesSnapshot.single()
        assertThat(entry.changes).hasSize(5)
        assertThat(entry.changes.last()).isInstanceOf(RuleChange.Sent::class.java)
    }

    @Test
    fun `a rule that does not match writes nothing and logs nothing`() = runTest {
        save(rule("imports", condition = RuleCondition.SourceModeIs(SourceMode.IMPORT), actions = listOf(RuleAction.AddTags(listOf(TAX)))))

        val runs = engine.documentFinished(d1)

        assertThat(runs).isEmpty()
        assertThat(store.entriesSnapshot).isEmpty()
        assertThat(docs.writes).isEmpty()
    }

    @Test
    fun `an event delivered twice acts once`() = runTest {
        save(receiptRule)

        engine.documentFinished(d1)
        val second = engine.documentFinished(d1)

        assertThat(second).isEmpty()
        assertThat(sender.sent).hasSize(1)
        assertThat(store.entriesSnapshot).hasSize(1)
    }

    @Test
    fun `one finish is one run per rule, even though the rule changes the document it ran on`() = runTest {
        save(rule("tagger", actions = listOf(RuleAction.AddTags(listOf(TAX)))))

        engine.documentFinished(d1)

        assertThat(store.entriesSnapshot).hasSize(1)
        assertThat(docs.writes.count { it.startsWith("addTags") }).isEqualTo(1)
    }

    @Test
    fun `a document that finishes again is not acted on again, so a page move does not send it twice`() = runTest {
        // A "when finished" rule fires once per document. A page move, a duplicate or a re-processing finishes the document again,
        // and that must not send, copy or file it a second time, so the finish is one event whatever the clock says.
        save(receiptRule)

        engine.documentFinished(d1)
        clock.now += 1
        val again = engine.documentFinished(d1)

        assertThat(again).isEmpty()
        assertThat(sender.sent).hasSize(1)
        assertThat(store.entriesSnapshot).hasSize(1)
    }

    @Test
    fun `a document that is gone or in the trash is not touched`() = runTest {
        save(receiptRule)
        docs.trashed += d1

        val runs = engine.documentFinished(d1)

        assertThat(runs).isEmpty()
        assertThat(sender.sent).isEmpty()
    }

    @Test
    fun `a disabled rule does not run`() = runTest {
        save(rule("off", enabled = false, actions = listOf(RuleAction.AddTags(listOf(TAX)))))

        assertThat(engine.documentFinished(d1)).isEmpty()
        assertThat(docs.facts(d1)!!.tags).isEmpty()
    }

    @Test
    fun `rules run in the order they were saved`() = runTest {
        val first = TagId("t-first")
        save(rule("a", actions = listOf(RuleAction.AddTags(listOf(first)))))
        save(rule("b", actions = listOf(RuleAction.AddTags(listOf(TAX)))))

        val runs = engine.documentFinished(d1)

        assertThat(runs.map { it.ruleId }).containsExactly(RuleId("a"), RuleId("b")).inOrder()
    }

    @Test
    fun `stop processing ends the run for that document, so a later rule does not see it`() = runTest {
        save(rule("first", stop = true, actions = listOf(RuleAction.AddTags(listOf(TAX)))))
        save(rule("second", actions = listOf(RuleAction.AddTags(listOf(OTHER_TAG)))))

        val runs = engine.documentFinished(d1)

        assertThat(runs.map { it.ruleId }).containsExactly(RuleId("first"))
        assertThat(docs.facts(d1)!!.tags).containsExactly(TAX)
    }

    @Test
    fun `a rule without stop processing lets the next rule act`() = runTest {
        save(rule("first", actions = listOf(RuleAction.AddTags(listOf(TAX)))))
        save(rule("second", actions = listOf(RuleAction.AddTags(listOf(OTHER_TAG)))))

        engine.documentFinished(d1)

        assertThat(docs.facts(d1)!!.tags).containsExactly(TAX, OTHER_TAG)
    }

    @Test
    fun `a held match does not stop processing, because it acted on nothing`() = runTest {
        docs.docs[d1] = Facts.doc(typeConfidence = 0.5f)
        save(
            rule(
                "unsure",
                stop = true,
                condition = RuleCondition.DocumentTypeIs(DocumentType.RECEIPT, 0.8f),
                actions = listOf(RuleAction.AddTags(listOf(TAX))),
            ),
        )
        save(rule("next", actions = listOf(RuleAction.AddTags(listOf(OTHER_TAG)))))

        val runs = engine.documentFinished(d1)

        assertThat(runs.map { it.status }).containsExactly(RuleLogStatus.HELD, RuleLogStatus.APPLIED).inOrder()
    }

    @Test
    fun `a trigger filters by how the document came in`() = runTest {
        docs.docs[DocumentId("d2")] = Facts.doc(id = "d2", sourceMode = SourceMode.IMPORT)
        save(rule("captured", trigger = RuleTrigger.Captured(), actions = listOf(RuleAction.AddTags(listOf(TAX)))))
        save(rule("imported", trigger = RuleTrigger.Imported, actions = listOf(RuleAction.AddTags(listOf(OTHER_TAG)))))

        engine.documentFinished(DocumentId("d2"))

        assertThat(docs.facts(DocumentId("d2"))!!.tags).containsExactly(OTHER_TAG)
    }

    @Test
    fun `a scheduled rule is not run by a document finishing`() = runTest {
        save(rule("monthly", trigger = RuleTrigger.Scheduled(Cadence.MONTHLY), actions = listOf(RuleAction.AddTags(listOf(TAX)))))

        assertThat(engine.documentFinished(d1)).isEmpty()
    }

    // ---------------------------------------------------------------- holding and review

    @Test
    fun `an unsure match is held, and applying the held entry runs its actions`() = runTest {
        docs.docs[d1] = Facts.doc(typeConfidence = 0.5f)
        save(
            rule(
                "unsure",
                condition = RuleCondition.DocumentTypeIs(DocumentType.RECEIPT, 0.8f),
                actions = listOf(RuleAction.AddTags(listOf(TAX))),
            ),
        )

        val held = engine.documentFinished(d1).single()
        assertThat(held.status).isEqualTo(RuleLogStatus.HELD)
        assertThat(docs.facts(d1)!!.tags).isEmpty()
        assertThat(store.entry(held.entryId)!!.planned).containsExactly(RuleAction.AddTags(listOf(TAX)))

        val applied = engine.applyHeld(held.entryId)

        assertThat(applied!!.status).isEqualTo(RuleLogStatus.APPLIED)
        assertThat(docs.facts(d1)!!.tags).containsExactly(TAX)
        assertThat(applied.changes).containsExactly(RuleChange.TagsAdded(listOf(TAX)))
    }

    @Test
    fun `dismissing a held entry runs nothing, and it cannot be applied afterwards`() = runTest {
        docs.docs[d1] = Facts.doc(typeConfidence = 0.5f)
        save(
            rule(
                "unsure",
                condition = RuleCondition.DocumentTypeIs(DocumentType.RECEIPT, 0.8f),
                actions = listOf(RuleAction.AddTags(listOf(TAX))),
            ),
        )
        val held = engine.documentFinished(d1).single()

        assertThat(engine.dismissHeld(held.entryId)).isTrue()

        assertThat(store.entry(held.entryId)!!.status).isEqualTo(RuleLogStatus.DISMISSED)
        assertThat(docs.facts(d1)!!.tags).isEmpty()
        assertThat(engine.applyHeld(held.entryId)).isNull()
    }

    @Test
    fun `a held entry whose send dies part way stays pending, and applying it again does not send`() = runTest {
        docs.docs[d1] = Facts.doc(typeConfidence = 0.5f)
        save(
            rule(
                "unsure",
                condition = RuleCondition.DocumentTypeIs(DocumentType.RECEIPT, 0.8f),
                actions = listOf(RuleAction.SendTo("drive")),
            ),
        )
        val held = engine.documentFinished(d1).single()
        var failOnce = true
        val flaky = object : RuleSender {
            override suspend fun offered(): Set<String> = sender.offered()

            override suspend fun send(documentId: DocumentId, destinationId: String): Long? {
                if (failOnce) {
                    failOnce = false
                    throw IllegalStateException("killed mid-run")
                }
                return sender.send(documentId, destinationId)
            }
        }
        val retrying = RuleEngine(store, docs, flaky, clock = { clock.read() }, locale = { Locale.US })

        runCatching { retrying.applyHeld(held.entryId) }
        assertThat(retrying.applyHeld(held.entryId)).isNull()

        assertThat(sender.sent).isEmpty()
        assertThat(store.entry(held.entryId)!!.status).isEqualTo(RuleLogStatus.PENDING)
    }

    @Test
    fun `an unsure match with holding switched off is left alone and logged nowhere`() = runTest {
        docs.docs[d1] = Facts.doc(typeConfidence = 0.5f)
        save(
            rule(
                "unsure",
                hold = false,
                condition = RuleCondition.DocumentTypeIs(DocumentType.RECEIPT, 0.8f),
                actions = listOf(RuleAction.AddTags(listOf(TAX))),
            ),
        )

        assertThat(engine.documentFinished(d1)).isEmpty()
        assertThat(store.entriesSnapshot).isEmpty()
    }

    @Test
    fun `only a held entry can be applied or dismissed`() = runTest {
        save(rule("tagger", actions = listOf(RuleAction.AddTags(listOf(TAX)))))
        val applied = engine.documentFinished(d1).single()

        assertThat(engine.applyHeld(applied.entryId)).isNull()
        assertThat(engine.dismissHeld(applied.entryId)).isFalse()
        assertThat(engine.applyHeld(999)).isNull()
        assertThat(engine.dismissHeld(999)).isFalse()
    }

    // ---------------------------------------------------------------- undo

    @Test
    fun `undo takes back every change and marks the entry undone`() = runTest {
        save(
            rule(
                "filer",
                actions = listOf(
                    RuleAction.Rename("Receipt {issuer} {date:yyyy-MM-dd}"),
                    RuleAction.MoveToFolder(EXPENSES),
                    RuleAction.AddTags(listOf(TAX)),
                    RuleAction.SetPinned(true),
                ),
            ),
        )
        val run = engine.documentFinished(d1).single()

        val result = engine.undo(run.entryId)

        assertThat(result).isEqualTo(UndoResult.Undone(reverted = 4, kept = 0))
        val facts = docs.facts(d1)!!
        assertThat(facts.title).isEqualTo("Scan 1")
        assertThat(facts.folder).isNull()
        assertThat(facts.tags).isEmpty()
        assertThat(facts.pinned).isFalse()
        assertThat(store.entry(run.entryId)!!.status).isEqualTo(RuleLogStatus.UNDONE)
        assertThat(store.entry(run.entryId)!!.undoneAt).isNotNull()
    }

    @Test
    fun `undo keeps a name the person has set since, and takes back the rest`() = runTest {
        save(
            rule(
                "filer",
                actions = listOf(
                    RuleAction.Rename("Receipt {issuer} {date:yyyy-MM-dd}"),
                    RuleAction.MoveToFolder(EXPENSES),
                    RuleAction.AddTags(listOf(TAX)),
                ),
            ),
        )
        val run = engine.documentFinished(d1).single()
        docs.docs[d1] = docs.docs[d1]!!.copy(titleLocked = true)

        val result = engine.undo(run.entryId)

        assertThat(result).isEqualTo(UndoResult.Undone(reverted = 2, kept = 1))
        assertThat(docs.facts(d1)!!.title).contains("Croma")
        assertThat(docs.facts(d1)!!.folder).isNull()
    }

    @Test
    fun `undo keeps a folder the person has set since, and takes back only what still stands`() = runTest {
        save(rule("mover", actions = listOf(RuleAction.MoveToFolder(EXPENSES), RuleAction.AddTags(listOf(TAX)))))
        val run = engine.documentFinished(d1).single()
        // The person files the document elsewhere after the rule ran: Undo must not move it back over that.
        docs.docs[d1] = docs.docs[d1]!!.copy(folder = OTHER)

        val result = engine.undo(run.entryId)

        assertThat(result).isEqualTo(UndoResult.Undone(reverted = 1, kept = 1))
        assertThat(docs.facts(d1)!!.folder).isEqualTo(OTHER)
        assertThat(docs.facts(d1)!!.tags).isEmpty()
    }

    @Test
    fun `an automation whose send fails does not stop the automations after it for the same document`() = runTest {
        save(rule("sender", actions = listOf(RuleAction.SendTo("drive"))))
        save(rule("tagger", actions = listOf(RuleAction.AddTags(listOf(TAX)))))
        val retrying = RuleEngine(store, docs, failingSender(), clock = { clock.read() }, locale = { Locale.US })

        val runs = retrying.documentFinished(d1)

        assertThat(runs.map { it.ruleId }).containsExactly(RuleId("tagger"))
        assertThat(docs.facts(d1)!!.tags).containsExactly(TAX)
    }

    @Test
    fun `a run that fails part way keeps the changes it made, and a later finish does not run it again`() = runTest {
        save(rule("filer", actions = listOf(RuleAction.AddTags(listOf(TAX)), RuleAction.SendTo("drive"))))
        val retrying = RuleEngine(store, docs, failingSender(), clock = { clock.read() }, locale = { Locale.US })

        retrying.documentFinished(d1)
        val again = retrying.documentFinished(d1)

        assertThat(again).isEmpty()
        val entry = store.entriesSnapshot.single()
        assertThat(entry.status).isEqualTo(RuleLogStatus.PENDING)
        assertThat(entry.changes).containsExactly(RuleChange.TagsAdded(listOf(TAX)))
        assertThat(docs.facts(d1)!!.tags).containsExactly(TAX)
    }

    @Test
    fun `a send cannot be taken back, so an entry that only sent is not undoable`() = runTest {
        save(rule("sender", actions = listOf(RuleAction.SendTo("drive"))))
        val run = engine.documentFinished(d1).single()

        assertThat(store.entry(run.entryId)!!.undoable).isFalse()
        assertThat(engine.undo(run.entryId)).isEqualTo(UndoResult.NotUndoable)
        assertThat(sender.sent).hasSize(1)
    }

    @Test
    fun `an entry is undone once, and a second undo is refused`() = runTest {
        save(rule("tagger", actions = listOf(RuleAction.AddTags(listOf(TAX)))))
        val run = engine.documentFinished(d1).single()

        engine.undo(run.entryId)

        assertThat(engine.undo(run.entryId)).isEqualTo(UndoResult.NotUndoable)
        assertThat(engine.undo(999)).isEqualTo(UndoResult.NotFound)
    }

    // ---------------------------------------------------------------- skipped actions

    @Test
    fun `a send to a destination that is off is logged as skipped and sends nothing`() = runTest {
        save(rule("sender", actions = listOf(RuleAction.SendTo("email"))))

        val run = engine.documentFinished(d1).single()

        assertThat(sender.sent).isEmpty()
        val entry = store.entry(run.entryId)!!
        assertThat(entry.changes).containsExactly(RuleChange.Skipped("DESTINATION_UNAVAILABLE"))
        assertThat(entry.undoable).isFalse()
    }

    @Test
    fun `a move to a folder that no longer exists is skipped`() = runTest {
        save(rule("mover", actions = listOf(RuleAction.MoveToFolder(FolderId("gone")))))

        val run = engine.documentFinished(d1).single()

        assertThat(docs.facts(d1)!!.folder).isNull()
        assertThat(store.entry(run.entryId)!!.changes).containsExactly(RuleChange.Skipped("FOLDER_MISSING"))
    }

    @Test
    fun `a rename of a title the person has locked is skipped and the title kept`() = runTest {
        docs.docs[d1] = Facts.doc(titleLocked = true)
        save(rule("renamer", actions = listOf(RuleAction.Rename("Receipt {issuer}"))))

        val run = engine.documentFinished(d1).single()

        assertThat(docs.facts(d1)!!.title).isEqualTo("Scan 1")
        assertThat(store.entry(run.entryId)!!.changes).containsExactly(RuleChange.Skipped("TITLE_LOCKED"))
    }

    @Test
    fun `an action that would change nothing writes no log entry, so the log counts only runs that did something`() = runTest {
        docs.docs[d1] = Facts.doc(tags = setOf(TAX))
        save(rule("again", actions = listOf(RuleAction.AddTags(listOf(TAX)))))

        val run = engine.documentFinished(d1).single()

        assertThat(run.status).isEqualTo(RuleLogStatus.APPLIED)
        assertThat(run.entryId).isEqualTo(-1L)
        assertThat(store.entriesSnapshot).isEmpty()
        assertThat(docs.writes).isEmpty()
    }

    // ---------------------------------------------------------------- scheduled

    @Test
    fun `a scheduled rule runs over every live document once its period has passed, and records the run`() = runTest {
        docs.docs[DocumentId("d2")] = Facts.doc(id = "d2")
        docs.trashed += DocumentId("d2")
        save(rule("monthly", trigger = RuleTrigger.Scheduled(Cadence.MONTHLY), actions = listOf(RuleAction.AddTags(listOf(TAX)))))

        val ran = engine.runScheduled()

        assertThat(ran).isEqualTo(1)
        assertThat(docs.facts(d1)!!.tags).containsExactly(TAX)
        assertThat(store.rule(RuleId("monthly"))!!.lastRunAt).isEqualTo(clock.now)
    }

    @Test
    fun `a scheduled rule does not run again before its period has passed`() = runTest {
        save(rule("monthly", trigger = RuleTrigger.Scheduled(Cadence.MONTHLY), actions = listOf(RuleAction.AddTags(listOf(TAX)))))
        engine.runScheduled()

        clock.now += 10 * DAY_MILLIS
        assertThat(engine.runScheduled()).isEqualTo(0)

        // 35 days after the first run is past the calendar month in any time zone.
        clock.now += 25 * DAY_MILLIS
        assertThat(engine.runScheduled()).isEqualTo(1)
    }

    @Test
    fun `a scheduled run that dies part way does not send the document it died on again, nor the ones it finished`() = runTest {
        docs.docs[DocumentId("d2")] = Facts.doc(id = "d2")
        save(rule("monthly", trigger = RuleTrigger.Scheduled(Cadence.MONTHLY), actions = listOf(RuleAction.SendTo("drive"))))
        // The sender fails once, on the second document, as a process that is killed mid-run would.
        var failOnce = true
        val flaky = object : RuleSender {
            override suspend fun offered(): Set<String> = sender.offered()

            override suspend fun send(documentId: DocumentId, destinationId: String): Long? {
                if (failOnce && documentId == DocumentId("d2")) {
                    failOnce = false
                    throw IllegalStateException("killed mid-run")
                }
                return sender.send(documentId, destinationId)
            }
        }
        val retrying = RuleEngine(store, docs, flaky, clock = { clock.read() }, locale = { Locale.US })

        runCatching { retrying.runScheduled() }
        clock.now += 60_000L
        retrying.runScheduled()

        assertThat(sender.sent.filter { it.first == d1 }).hasSize(1)
        // The send that died may have gone, so it is not tried again: the log shows the document as stopped part way.
        assertThat(sender.sent.filter { it.first == DocumentId("d2") }).isEmpty()
        assertThat(store.entriesSnapshot.filter { it.documentId == DocumentId("d2") }.map { it.status })
            .containsExactly(RuleLogStatus.PENDING)
    }

    @Test
    fun `a finish that dies part way is logged as stopped part way, and a later finish does not run it again`() = runTest {
        save(rule("send", actions = listOf(RuleAction.SendTo("drive"))))
        var failOnce = true
        val flaky = object : RuleSender {
            override suspend fun offered(): Set<String> = sender.offered()

            override suspend fun send(documentId: DocumentId, destinationId: String): Long? {
                if (failOnce) {
                    failOnce = false
                    throw IllegalStateException("killed mid-run")
                }
                return sender.send(documentId, destinationId)
            }
        }
        val retrying = RuleEngine(store, docs, flaky, clock = { clock.read() }, locale = { Locale.US })

        runCatching { retrying.documentFinished(d1) }
        val again = retrying.documentFinished(d1)

        assertThat(again).isEmpty()
        assertThat(sender.sent).isEmpty()
        assertThat(store.entriesSnapshot.map { it.status }).containsExactly(RuleLogStatus.PENDING)
    }

    @Test
    fun `a run that finishes its steps is logged as applied, not as stopped part way`() = runTest {
        save(receiptRule)

        engine.documentFinished(d1)

        assertThat(store.entriesSnapshot.map { it.status }).containsExactly(RuleLogStatus.APPLIED)
    }

    @Test
    fun `a disabled scheduled rule never runs`() = runTest {
        save(
            rule(
                "monthly",
                enabled = false,
                trigger = RuleTrigger.Scheduled(Cadence.DAILY),
                actions = listOf(RuleAction.AddTags(listOf(TAX))),
            ),
        )

        assertThat(engine.runScheduled()).isEqualTo(0)
        assertThat(docs.facts(d1)!!.tags).isEmpty()
    }

    // ---------------------------------------------------------------- dry run

    @Test
    fun `a dry run plans what the rule would do and writes nothing`() = runTest {
        val report = engine.dryRun(receiptRule, listOf(d1))

        assertThat(report.acting).isEqualTo(1)
        val line = report.lines.single()
        assertThat(line.outcome).isEqualTo(DryRunOutcome.ACTS)
        assertThat(line.steps).hasSize(5)
        assertThat(line.steps.first()).isInstanceOf(PlannedStep.Rename::class.java)
        assertThat(docs.writes).isEmpty()
        assertThat(sender.sent).isEmpty()
        assertThat(store.entriesSnapshot).isEmpty()
        assertThat(docs.facts(d1)!!.folder).isNull()
    }

    @Test
    fun `a dry run of an unsure match says it would be held for review`() = runTest {
        docs.docs[d1] = Facts.doc(typeConfidence = 0.5f)
        val report = engine.dryRun(
            rule(
                "unsure",
                condition = RuleCondition.DocumentTypeIs(DocumentType.RECEIPT, 0.8f),
                actions = listOf(RuleAction.AddTags(listOf(TAX))),
            ),
            listOf(d1),
        )

        assertThat(report.held).isEqualTo(1)
        assertThat(report.lines.single().outcome).isEqualTo(DryRunOutcome.HELD_FOR_REVIEW)
        assertThat(store.entriesSnapshot).isEmpty()
    }

    @Test
    fun `a dry run of a rule that does not match plans nothing`() = runTest {
        val report = engine.dryRun(
            rule("imports", condition = RuleCondition.SourceModeIs(SourceMode.IMPORT), actions = listOf(RuleAction.AddTags(listOf(TAX)))),
            listOf(d1),
        )

        assertThat(report.lines.single().outcome).isEqualTo(DryRunOutcome.NO_MATCH)
        assertThat(report.lines.single().steps).isEmpty()
    }

    @Test
    fun `a dry run reports a document that is missing`() = runTest {
        val report = engine.dryRun(receiptRule, listOf(DocumentId("nope")))

        assertThat(report.lines.single().outcome).isEqualTo(DryRunOutcome.MISSING)
        assertThat(report.acting).isEqualTo(0)
    }

    @Test
    fun `a dry run with a send to a destination that is off shows it would be skipped`() = runTest {
        val report = engine.dryRun(rule("sender", actions = listOf(RuleAction.SendTo("email"))), listOf(d1))

        assertThat(report.lines.single().steps.single())
            .isEqualTo(PlannedStep.Skipped(RuleAction.SendTo("email"), SkipReason.DESTINATION_UNAVAILABLE))
    }

    /** A sender whose every send throws, as a queue that is down would. */
    private fun failingSender(): RuleSender = object : RuleSender {
        override suspend fun offered(): Set<String> = sender.offered()

        override suspend fun send(documentId: DocumentId, destinationId: String): Long? = throw IllegalStateException("upload queue down")
    }

    /** JUnit 4 wants a void test method, and the engine is suspending: this runs a test body and returns nothing. */
    private fun runTest(block: suspend () -> Unit) {
        runBlocking { block() }
    }

    private companion object {
        val OTHER_TAG = TagId("t-other")
        const val DAY_MILLIS = 24L * 60 * 60 * 1000
    }
}
