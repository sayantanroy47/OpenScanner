// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.inbox.impl

import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.tag.TagRepository
import app.openscanner.core.domain.correspondent.CorrespondentRepository
import app.openscanner.core.domain.fields.CustomFieldRepository
import app.openscanner.core.domain.fields.FieldKind
import app.openscanner.core.domain.learn.ClassifierRepository
import app.openscanner.core.domain.naming.ExtractedFieldRepository
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.domain.suggest.Choice
import app.openscanner.core.domain.suggest.DocumentText
import app.openscanner.core.domain.suggest.HeldRuleActions
import app.openscanner.core.domain.suggest.Proposal
import app.openscanner.core.domain.suggest.Reason
import app.openscanner.core.domain.suggest.RuleMatchSuggestions
import app.openscanner.core.domain.suggest.Suggestion
import app.openscanner.core.domain.suggest.SuggestionActions
import app.openscanner.core.domain.suggest.SuggestionKinds
import app.openscanner.core.domain.suggest.SuggestionRepository
import app.openscanner.core.domain.suggest.SuggestionStatus
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.RuleId
import app.openscanner.core.model.RuleLogEntry
import app.openscanner.core.model.RuleLogStatus
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.FakeSuggestStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.ocr.RecognizerRegistry
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * The inbox's ViewModel over the real repositories and use cases, on the in-memory stores (M6 6.1). Each test drives it through
 * [InboxAction]s and reads the [InboxState] it publishes: the tabs, the pending list, the notices, the picker and the fields.
 */
class InboxViewModelTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    /** `viewModelScope` runs on `Dispatchers.Main`, which a plain JVM test does not have; the same setup as the search ViewModel's test. */
    private val main = UnconfinedTestDispatcher()

    @Before
    fun installMainDispatcher() {
        Dispatchers.setMain(main)
    }

    @After
    fun restoreMainDispatcher() {
        Dispatchers.resetMain()
    }

    private val io = TestDispatchers(eager = true)

    /** The rules engine a test stands in for: it records the held entries Apply and Dismiss were asked to settle. */
    private class FakeHeld : HeldRuleActions {
        val applied = mutableListOf<Long>()
        val dismissed = mutableListOf<Long>()

        override suspend fun apply(entryId: Long): Boolean {
            applied += entryId
            return true
        }

        override suspend fun dismiss(entryId: Long): Boolean {
            dismissed += entryId
            return true
        }
    }

    private val held = FakeHeld()
    private val store = FakeDocumentStore()
    private val fake = FakeSuggestStore()
    // `by lazy`: the rule creates the store in `before()`, which runs after this class is constructed, so anything that reads
    // `temp.store` must wait until a test asks for it.
    private val documents by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, io, search = store.search)
    }
    private val suggestions = SuggestionRepository(fake.suggestions, fake.history, io)
    private val correspondents = CorrespondentRepository(fake.correspondents, io)
    private val fields = CustomFieldRepository(fake.customFields, io)
    private val classifier = ClassifierRepository(fake.classifier, io)
    private val folders = FolderRepository(folders = store.folders, documents = store.documents, dispatchers = io)
    private val tags = TagRepository(tags = store.tags, dispatchers = io)
    private val extracted = ExtractedFieldRepository(store.extractedFields, io)
    private val ocr by lazy { OcrJob(RecognizerRegistry(emptyList()), temp.store, { OsResult.success(Unit) }, io) }
    private val actions by lazy {
        SuggestionActions(
            store = suggestions,
            documents = documents,
            tags = tags,
            folders = folders,
            correspondents = correspondents,
            fields = fields,
            classifier = classifier,
            extracted = extracted,
            text = DocumentText(documents, ocr),
            held = held,
        )
    }

    private fun viewModel(heldMatches: Flow<List<Suggestion>> = flowOf(emptyList())) =
        InboxViewModel(suggestions, actions, correspondents, fields, heldMatches)

    /**
     * Puts [proposal] in the inbox for [documentId], as the suggestion stage does: it replaces the pending suggestions of its own
     * kind and leaves the other kinds alone, so two proposals of different kinds for one document both stay pending.
     */
    private suspend fun propose(documentId: DocumentId, proposal: Proposal): String {
        val row = suggestions.pendingFrom(documentId, proposal)
        suggestions.replacePending(documentId, proposal.kind, listOf(row))
        return row.id
    }

    private fun title(value: String) = Proposal(SuggestionKinds.TITLE, value, 0.6f, Reason(Reason.TITLE_LINE, value))

    private fun folderProposal(folderId: String) = Proposal(
        kind = SuggestionKinds.FOLDER,
        value = "Utilities",
        confidence = 0.7f,
        reason = Reason(Reason.LEARNED_LABEL, "Utilities"),
        targetId = folderId,
        learned = true,
    )

    // ------------------------------------------------------------------ the tabs and the pending list

    @Test
    fun `the state holds the pending suggestions, most confident first, and starts on the review tab`() = runTest {
        val doc = documents.create(title = "Scan 14:03").id
        val low = propose(doc, Proposal(SuggestionKinds.DATE, "2026-03-14", 0.55f, Reason(Reason.DATE_UNLABELLED, "x")))
        val high = propose(doc, title("Invoice INV-1042"))
        val vm = viewModel()
        backgroundScope.launch { vm.state.collect { } }
        yield()
        assertThat(vm.state.value.tab).isEqualTo(InboxTab.REVIEW)
        assertThat(vm.state.value.pending.map { it.id }).containsExactly(high, low).inOrder()
    }

    @Test
    fun `selecting a tab shows that tab and leaves the rest of the state as it was`() = runTest {
        val vm = viewModel()
        backgroundScope.launch { vm.state.collect { } }
        yield()
        vm.onAction(InboxAction.SelectTab(InboxTab.HISTORY))
        yield()
        assertThat(vm.state.value.tab).isEqualTo(InboxTab.HISTORY)
        assertThat(vm.state.value.pending).isEmpty()
    }

    // ------------------------------------------------------------------ accept, edit, reject

    @Test
    fun `accepting a title renames the document, shows an accepted notice, and records the change in the history`() = runTest {
        val doc = documents.create(title = "Scan 14:03").id
        val id = propose(doc, title("Invoice INV-1042"))
        val vm = viewModel()
        backgroundScope.launch { vm.state.collect { } }
        yield()
        vm.onAction(InboxAction.Accept(id))
        yield()
        assertThat(documents.document(doc)?.title).isEqualTo("Invoice INV-1042")
        assertThat(vm.state.value.notice).isEqualTo(InboxNotice.ACCEPTED)
        assertThat(vm.state.value.pending).isEmpty()
        assertThat(vm.state.value.history.map { it.kind }).containsExactly(SuggestionKinds.TITLE)
    }

    @Test
    fun `an edited title is the one applied`() = runTest {
        val doc = documents.create(title = "Scan 14:03").id
        val id = propose(doc, title("Invoice INV-1042"))
        val vm = viewModel()
        backgroundScope.launch { vm.state.collect { } }
        yield()
        vm.onAction(InboxAction.StartEdit(id))
        yield()
        assertThat(vm.state.value.editing?.id).isEqualTo(id)
        vm.onAction(InboxAction.AcceptEdited(id, "Acme invoice"))
        yield()
        assertThat(documents.document(doc)?.title).isEqualTo("Acme invoice")
        assertThat(vm.state.value.editing).isNull()
    }

    @Test
    fun `rejecting a suggestion takes it out of the pending list and says so`() = runTest {
        val doc = documents.create(title = "Scan 14:03").id
        val id = propose(doc, title("Invoice INV-1042"))
        val vm = viewModel()
        backgroundScope.launch { vm.state.collect { } }
        yield()
        vm.onAction(InboxAction.Reject(id))
        yield()
        assertThat(vm.state.value.pending).isEmpty()
        assertThat(vm.state.value.notice).isEqualTo(InboxNotice.REJECTED)
        assertThat(suggestions.get(id)?.status).isEqualTo(SuggestionStatus.REJECTED)
        assertThat(documents.document(doc)?.title).isEqualTo("Scan 14:03")
    }

    @Test
    fun `accepting a suggestion that is no longer there gives a refused notice and changes nothing`() = runTest {
        val vm = viewModel()
        backgroundScope.launch { vm.state.collect { } }
        yield()
        vm.onAction(InboxAction.Accept("no-such-suggestion"))
        yield()
        assertThat(vm.state.value.notice).isEqualTo(InboxNotice.REFUSED)
        assertThat(vm.state.value.history).isEmpty()
    }

    @Test
    fun `dismissing a notice clears it`() = runTest {
        val vm = viewModel()
        backgroundScope.launch { vm.state.collect { } }
        yield()
        vm.onAction(InboxAction.Accept("no-such-suggestion"))
        yield()
        vm.onAction(InboxAction.DismissNotice)
        yield()
        assertThat(vm.state.value.notice).isNull()
    }

    @Test
    fun `undoing a change from the history puts the title back and shows an undone notice`() = runTest {
        val doc = documents.create(title = "Scan 14:03").id
        val id = propose(doc, title("Invoice INV-1042"))
        val vm = viewModel()
        backgroundScope.launch { vm.state.collect { } }
        yield()
        vm.onAction(InboxAction.Accept(id))
        yield()
        val change = vm.state.value.history.single()
        vm.onAction(InboxAction.Undo(change.id))
        yield()
        assertThat(documents.document(doc)?.title).isEqualTo("Scan 14:03")
        assertThat(vm.state.value.notice).isEqualTo(InboxNotice.UNDONE)
    }

    @Test
    fun `an accept offers Undo, and Undo takes the change back and puts the suggestion in the inbox again`() = runTest {
        val doc = documents.create(title = "Scan 14:03").id
        val id = propose(doc, title("Invoice INV-1042"))
        val vm = viewModel()
        backgroundScope.launch { vm.state.collect { } }
        yield()
        vm.onAction(InboxAction.Accept(id))
        yield()
        val offer = vm.state.value.taken
        assertThat(offer?.suggestionId).isEqualTo(id)
        assertThat(offer?.changeId).isNotNull()
        vm.onAction(InboxAction.UndoTaken(offer!!))
        yield()
        assertThat(documents.document(doc)?.title).isEqualTo("Scan 14:03")
        assertThat(vm.state.value.taken).isNull()
        assertThat(vm.state.value.pending.map { it.id }).containsExactly(id)
        assertThat(suggestions.get(id)?.status).isEqualTo(SuggestionStatus.PENDING)
        assertThat(vm.state.value.notice).isEqualTo(InboxNotice.UNDONE)
    }

    @Test
    fun `a reject offers Undo, and Undo puts the rejected suggestion back in the inbox`() = runTest {
        val doc = documents.create(title = "Scan 14:03").id
        val id = propose(doc, title("Invoice INV-1042"))
        val vm = viewModel()
        backgroundScope.launch { vm.state.collect { } }
        yield()
        vm.onAction(InboxAction.Reject(id))
        yield()
        val offer = vm.state.value.taken
        assertThat(offer).isEqualTo(Taken(id, changeId = null, rejected = true))
        vm.onAction(InboxAction.UndoTaken(offer!!))
        yield()
        assertThat(suggestions.get(id)?.status).isEqualTo(SuggestionStatus.PENDING)
        assertThat(vm.state.value.pending.map { it.id }).containsExactly(id)
        assertThat(vm.state.value.notice).isEqualTo(InboxNotice.UNDONE)
    }

    @Test
    fun `an offer the snackbar closes without an Undo is no longer offered, and its accepted line goes with it`() = runTest {
        val doc = documents.create(title = "Scan 14:03").id
        val id = propose(doc, title("Invoice INV-1042"))
        val vm = viewModel()
        backgroundScope.launch { vm.state.collect { } }
        yield()
        vm.onAction(InboxAction.Accept(id))
        yield()
        val offer = vm.state.value.taken!!
        vm.onAction(InboxAction.TakenClosed(offer))
        yield()
        assertThat(vm.state.value.taken).isNull()
        assertThat(vm.state.value.notice).isNull()
        assertThat(documents.document(doc)?.title).isEqualTo("Invoice INV-1042")
    }

    @Test
    fun `a history row can name the folder it filed under, by the folder's name rather than its id`() = runTest {
        val doc = documents.create(title = "Scan 14:03").id
        val utilities = folders.create("Utilities", parent = null).getOrThrow()
        val id = propose(doc, folderProposal(utilities.id.value))
        val vm = InboxViewModel(
            suggestions,
            actions,
            correspondents,
            fields,
            folderAndTagNames = flowOf(mapOf(utilities.id.value to utilities.name)),
        )
        backgroundScope.launch { vm.state.collect { } }
        yield()
        vm.onAction(InboxAction.Accept(id))
        yield()

        val change = vm.state.value.history.single { it.kind == SuggestionKinds.FOLDER }
        assertThat(vm.state.value.names[change.newValue]).isEqualTo("Utilities")
    }

    // ------------------------------------------------------------------ the picker

    @Test
    fun `choose another lists the library's folders, and accepting one files the document there`() = runTest {
        val doc = documents.create(title = "Scan 14:03").id
        val utilities = folders.create("Utilities", parent = null).getOrThrow()
        val tax = folders.create("Tax", parent = null).getOrThrow()
        val id = propose(doc, folderProposal(utilities.id.value))
        val vm = viewModel()
        backgroundScope.launch { vm.state.collect { } }
        yield()

        vm.onAction(InboxAction.OpenPicker(id, SuggestionKinds.FOLDER))
        yield()
        assertThat(vm.state.value.pickerFor).isEqualTo(id)
        assertThat(vm.state.value.pickerOptions.map { it.label }).containsAtLeast("Utilities", "Tax")

        vm.onAction(InboxAction.AcceptChoice(id, Choice(tax.id.value, "Tax")))
        yield()
        assertThat(documents.document(doc)?.folder).isEqualTo(FolderId(tax.id.value))
        assertThat(vm.state.value.pickerFor).isNull()
        assertThat(vm.state.value.notice).isEqualTo(InboxNotice.ACCEPTED)
    }

    // ------------------------------------------------------------------ rule matches

    @Test
    fun `a held rule match waits in the inbox beside the stored suggestions, and apply runs it through the rules engine`() = runTest {
        val doc = documents.create(title = "Scan 14:03").id
        propose(doc, title("Invoice INV-1042"))
        val heldEntry = RuleLogEntry(
            id = 7L,
            ruleId = RuleId("rule-7"),
            ruleName = "File invoices",
            documentId = doc,
            documentTitle = "Scan 14:03",
            eventKey = "finished:7",
            status = RuleLogStatus.HELD,
            at = 1_000L,
        )
        val vm = viewModel(heldMatches = flowOf(RuleMatchSuggestions.from(listOf(heldEntry))))
        backgroundScope.launch { vm.state.collect { } }
        yield()
        assertThat(vm.state.value.pending.map { it.kind }).containsExactly(SuggestionKinds.TITLE, SuggestionKinds.RULE).inOrder()

        vm.onAction(InboxAction.Accept("rule:7"))
        yield()
        assertThat(held.applied).containsExactly(7L)
        assertThat(vm.state.value.notice).isEqualTo(InboxNotice.ACCEPTED)
    }

    @Test
    fun `dismissing a held rule match drops it through the rules engine`() = runTest {
        val doc = documents.create(title = "Scan 14:03").id
        val heldEntry = RuleLogEntry(
            id = 9L,
            ruleId = RuleId("rule-9"),
            ruleName = "Tag receipts",
            documentId = doc,
            documentTitle = "Scan 14:03",
            eventKey = "finished:9",
            status = RuleLogStatus.HELD,
            at = 1_000L,
        )
        val vm = viewModel(heldMatches = flowOf(RuleMatchSuggestions.from(listOf(heldEntry))))
        backgroundScope.launch { vm.state.collect { } }
        yield()
        vm.onAction(InboxAction.Reject("rule:9"))
        yield()
        assertThat(held.dismissed).containsExactly(9L)
        assertThat(vm.state.value.notice).isEqualTo(InboxNotice.REJECTED)
    }

    @Test
    fun `closing the picker closes it without filing anything`() = runTest {
        val doc = documents.create(title = "Scan 14:03").id
        val utilities = folders.create("Utilities", parent = null).getOrThrow()
        val id = propose(doc, folderProposal(utilities.id.value))
        val vm = viewModel()
        backgroundScope.launch { vm.state.collect { } }
        yield()
        vm.onAction(InboxAction.OpenPicker(id, SuggestionKinds.FOLDER))
        yield()
        vm.onAction(InboxAction.ClosePicker)
        yield()
        assertThat(vm.state.value.pickerFor).isNull()
        assertThat(vm.state.value.pickerOptions).isEmpty()
        assertThat(documents.document(doc)?.folder).isNull()
    }

    @Test
    fun `the learned alternatives for a folder suggestion are on the state, and never include the one proposed`() = runTest {
        val utilities = folders.create("Utilities", parent = null).getOrThrow()
        val tax = folders.create("Tax", parent = null).getOrThrow()
        val medical = folders.create("Medical", parent = null).getOrThrow()
        listOf(
            utilities.id.value to listOf("meter"),
            tax.id.value to listOf("vat"),
            medical.id.value to listOf("clinic"),
        ).forEach { (label, words) ->
            repeat(2) { n -> classifier.learn(DocumentId("filed-$label-$n"), SuggestionKinds.FOLDER, label, words) }
        }
        val doc = documents.create(title = "Scan 14:03").id
        val id = propose(doc, folderProposal(utilities.id.value))
        val vm = viewModel()
        backgroundScope.launch { vm.state.collect { } }
        yield()
        val alternatives = vm.state.value.alternatives[id].orEmpty()
        assertThat(alternatives).isNotEmpty()
        assertThat(alternatives.map { it.targetId }).doesNotContain(utilities.id.value)
        assertThat(alternatives.size).isAtMost(3)
    }

    // ------------------------------------------------------------------ custom fields

    @Test
    fun `adding a field to the document type shows it in the fields tab`() = runTest {
        val vm = viewModel()
        backgroundScope.launch { vm.state.collect { } }
        yield()
        vm.onAction(InboxAction.SelectTab(InboxTab.FIELDS))
        vm.onAction(InboxAction.AddField("Policy no", FieldKind.TEXT, emptyList()))
        yield()
        assertThat(vm.state.value.fieldDefs.map { it.name }).containsExactly("Policy no")
        assertThat(vm.state.value.notice).isNull()
    }

    @Test
    fun `a field whose name is already used on its type is refused, and nothing is added`() = runTest {
        val vm = viewModel()
        backgroundScope.launch { vm.state.collect { } }
        yield()
        vm.onAction(InboxAction.AddField("Policy no", FieldKind.TEXT, emptyList()))
        yield()
        vm.onAction(InboxAction.AddField("policy NO", FieldKind.TEXT, emptyList()))
        yield()
        assertThat(vm.state.value.fieldDefs).hasSize(1)
        assertThat(vm.state.value.notice).isEqualTo(InboxNotice.REFUSED)
    }

    @Test
    fun `removing a field takes it off the type`() = runTest {
        val vm = viewModel()
        backgroundScope.launch { vm.state.collect { } }
        yield()
        vm.onAction(InboxAction.AddField("Policy no", FieldKind.TEXT, emptyList()))
        yield()
        val id = vm.state.value.fieldDefs.single().id
        vm.onAction(InboxAction.RemoveField(id))
        yield()
        assertThat(vm.state.value.fieldDefs).isEmpty()
    }

    @Test
    fun `a choice field with one option is refused`() = runTest {
        val vm = viewModel()
        backgroundScope.launch { vm.state.collect { } }
        yield()
        vm.onAction(InboxAction.AddField("Paid", FieldKind.CHOICE, listOf("Yes")))
        yield()
        assertThat(vm.state.value.fieldDefs).isEmpty()
        assertThat(vm.state.value.notice).isEqualTo(InboxNotice.REFUSED)
    }

    @Test
    fun `the people tab lists correspondents, and opening one lists its documents`() = runTest {
        val acme = correspondents.ensure("Acme Ltd")!!
        val doc = documents.create(title = "Invoice").id
        correspondents.assign(doc, acme.id)
        val vm = viewModel()
        backgroundScope.launch { vm.state.collect { } }
        yield()
        vm.onAction(InboxAction.SelectTab(InboxTab.PEOPLE))
        assertThat(vm.state.value.correspondents.map { it.name }).containsExactly("Acme Ltd")
        vm.onAction(InboxAction.OpenCorrespondent(acme.id))
        yield()
        assertThat(vm.state.value.openCorrespondent).isEqualTo(acme.id)
        // Opening the same correspondent again closes it.
        vm.onAction(InboxAction.OpenCorrespondent(acme.id))
        yield()
        assertThat(vm.state.value.openCorrespondent).isNull()
    }
}
