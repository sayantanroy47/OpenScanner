// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.proactive

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.proactive.DueCandidate
import app.openscanner.core.domain.proactive.DueKind
import app.openscanner.core.domain.proactive.DueState
import app.openscanner.core.domain.proactive.LinkKind
import app.openscanner.core.domain.proactive.ProactiveInsights
import app.openscanner.core.domain.proactive.ReminderScheduler
import app.openscanner.core.domain.proactive.UserConfirmation
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.feature.document.impl.noExtracted
import app.openscanner.feature.document.impl.noOcr
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate

/**
 * The document's proactive section (M6 6.3): what it lists, and that a reminder is set only after the person asks and confirms,
 * that a dismissal and a link are the person's own decisions, and that nothing is queued by merely showing the section.
 */
class ProactiveViewModelTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    /** Longer than the view model's settle time, so the first analysis has run when the test opens the section. */
    private val settleForTestMs = 1_000L

    private val fake = FakeDocumentStore()
    private val dispatchers = TestDispatchers(eager = true)
    private val repository by lazy {
        DocumentRepository(fake.documents, fake.pages, fake.versions, temp.store, dispatchers)
    }
    private val store = ProactiveFakeStore()
    private val queue = ProactiveFakeQueue()
    private val scheduler = ReminderScheduler(store, queue)

    @Before
    fun main() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun resetMain() {
        Dispatchers.resetMain()
    }

    private fun viewModel(documentId: DocumentId) = ProactiveViewModel(
        documentId = documentId,
        repository = repository,
        ocr = noOcr(),
        extracted = noExtracted(),
        store = store,
        insights = ProactiveInsights(store, dispatchers) { emptySet() },
        reminders = scheduler,
        dispatchers = dispatchers,
    )

    /** Starts collecting the state, as the sheet does, and lets the analysis run once, after the pages have settled. */
    private suspend fun TestScope.open(viewModel: ProactiveViewModel) {
        backgroundScope.launch { viewModel.state.collect { } }
        advanceTimeBy(settleForTestMs)
        runCurrent()
    }

    private fun candidate(date: LocalDate, kind: DueKind = DueKind.DUE) =
        DueCandidate(kind = kind, date = date, pageIndex = 0, literal = date.toString(), confidence = 0.8f)

    /** A date a month ahead, so a reminder for it is still in the future whenever the test runs. */
    private val inAMonth: LocalDate = LocalDate.now().plusDays(30)

    private suspend fun TestScope.documentWithDueDate(): DocumentId {
        val document = repository.create(title = "Bill", docType = DocumentType.UNKNOWN)
        store.keep(document.id, candidate(inAMonth))
        return document.id
    }

    @Test
    fun the_dates_read_from_the_text_are_listed_and_a_dismissed_one_is_not() = runTest {
        val id = documentWithDueDate()
        store.keep(id, candidate(inAMonth.plusDays(1), DueKind.EXPIRY))
        val vm = viewModel(id)
        open(vm)

        assertThat(vm.state.value.dueDates).hasSize(2)

        vm.onAction(ProactiveAction.DismissDue(vm.state.value.dueDates.first()))
        yield()

        assertThat(vm.state.value.dueDates.map { it.kind }).containsExactly(DueKind.EXPIRY)
    }

    @Test
    fun showing_the_section_queues_no_reminder_and_changes_no_date() = runTest {
        val id = documentWithDueDate()
        val vm = viewModel(id)
        open(vm)

        assertThat(queue.enqueued).isEmpty()
        assertThat(store.dueOf(id).single().state).isEqualTo(DueState.SUGGESTED)
        assertThat(store.dueOf(id).single().reminderAt).isNull()
    }

    @Test
    fun asking_for_a_reminder_sets_nothing_until_the_person_confirms() = runTest {
        val id = documentWithDueDate()
        val vm = viewModel(id)
        open(vm)
        val due = vm.state.value.dueDates.single()

        vm.onAction(ProactiveAction.AskReminder(due))
        yield()

        assertThat(vm.state.value.pendingReminder).isEqualTo(due)
        assertThat(queue.enqueued).isEmpty()
        assertThat(store.dueOf(id).single().state).isEqualTo(DueState.SUGGESTED)
    }

    @Test
    fun a_reminder_is_set_when_the_person_confirms_with_a_tap() = runTest {
        val id = documentWithDueDate()
        val vm = viewModel(id)
        open(vm)
        vm.onAction(ProactiveAction.AskReminder(vm.state.value.dueDates.single()))

        vm.onAction(ProactiveAction.ConfirmReminder(UserConfirmation.fromTap()))
        yield()

        assertThat(queue.enqueued).hasSize(1)
        val due = store.dueOf(id).single()
        assertThat(due.state).isEqualTo(DueState.REMINDER_SET)
        assertThat(due.reminderAt).isNotNull()
        assertThat(vm.state.value.pendingReminder).isNull()
        assertThat(vm.state.value.notice).isEqualTo(ProactiveNotice.REMINDER_SET)
    }

    @Test
    fun cancelling_the_question_sets_nothing() = runTest {
        val id = documentWithDueDate()
        val vm = viewModel(id)
        open(vm)
        vm.onAction(ProactiveAction.AskReminder(vm.state.value.dueDates.single()))

        vm.onAction(ProactiveAction.CancelAskReminder)
        yield()

        assertThat(vm.state.value.pendingReminder).isNull()
        assertThat(queue.enqueued).isEmpty()
    }

    @Test
    fun a_reminder_whose_time_has_passed_is_refused_and_says_so() = runTest {
        val document = repository.create(title = "Old bill", docType = DocumentType.UNKNOWN)
        store.keep(document.id, candidate(LocalDate.now().minusDays(3)))
        val vm = viewModel(document.id)
        open(vm)
        vm.onAction(ProactiveAction.AskReminder(vm.state.value.dueDates.single()))

        vm.onAction(ProactiveAction.ConfirmReminder(UserConfirmation.fromTap()))
        yield()

        assertThat(queue.enqueued).isEmpty()
        assertThat(vm.state.value.notice).isEqualTo(ProactiveNotice.REMINDER_TOO_LATE)
    }

    @Test
    fun taking_a_reminder_back_cancels_its_work_and_the_date_is_a_suggestion_again() = runTest {
        val id = documentWithDueDate()
        val vm = viewModel(id)
        open(vm)
        vm.onAction(ProactiveAction.AskReminder(vm.state.value.dueDates.single()))
        vm.onAction(ProactiveAction.ConfirmReminder(UserConfirmation.fromTap()))
        yield()

        vm.onAction(ProactiveAction.TakeBackReminder(vm.state.value.dueDates.single(), UserConfirmation.fromTap()))
        yield()

        assertThat(queue.cancelled).hasSize(1)
        assertThat(store.dueOf(id).single().state).isEqualTo(DueState.SUGGESTED)
        assertThat(vm.state.value.notice).isEqualTo(ProactiveNotice.REMINDER_TAKEN_BACK)
    }

    @Test
    fun a_document_can_be_linked_to_another_as_a_chosen_kind_and_the_chain_shows_it() = runTest {
        val bill = repository.create(title = "Bill", docType = DocumentType.UNKNOWN)
        val payment = repository.create(title = "Bank transfer", docType = DocumentType.UNKNOWN)
        val vm = viewModel(bill.id)
        open(vm)

        vm.onAction(ProactiveAction.StartLinking)
        yield()
        assertThat(vm.state.value.linkChoices.map { it.id }).contains(payment.id)
        assertThat(vm.state.value.linkChoices.map { it.id }).doesNotContain(bill.id)

        vm.onAction(ProactiveAction.Link(payment.id, LinkKind.PAYMENT_FOR))
        yield()

        val step = vm.state.value.chain.single { it.documentId == payment.id }
        assertThat(step.depth).isEqualTo(1)
        assertThat(step.kind).isEqualTo(LinkKind.PAYMENT_FOR)
        assertThat(vm.state.value.linking).isFalse()
        assertThat(vm.state.value.notice).isEqualTo(ProactiveNotice.LINKED)
    }

    @Test
    fun a_document_cannot_be_linked_to_itself() = runTest {
        val bill = repository.create(title = "Bill", docType = DocumentType.UNKNOWN)
        val vm = viewModel(bill.id)
        open(vm)

        vm.onAction(ProactiveAction.Link(bill.id, LinkKind.RELATED))
        yield()

        assertThat(store.linksOf(bill.id)).isEmpty()
    }

    @Test
    fun unlinking_removes_the_link_in_both_directions() = runTest {
        val bill = repository.create(title = "Bill", docType = DocumentType.UNKNOWN)
        val payment = repository.create(title = "Bank transfer", docType = DocumentType.UNKNOWN)
        val vm = viewModel(bill.id)
        open(vm)
        vm.onAction(ProactiveAction.Link(payment.id, LinkKind.PAYMENT_FOR))
        yield()

        vm.onAction(ProactiveAction.Unlink(payment.id))
        yield()

        assertThat(store.linksOf(bill.id)).isEmpty()
        assertThat(vm.state.value.chain.map { it.documentId }).containsExactly(bill.id)
    }

    @Test
    fun an_unlink_can_be_undone_and_the_links_come_back_with_their_kinds() = runTest {
        val bill = repository.create(title = "Bill", docType = DocumentType.UNKNOWN)
        val payment = repository.create(title = "Bank transfer", docType = DocumentType.UNKNOWN)
        val vm = viewModel(bill.id)
        open(vm)
        vm.onAction(ProactiveAction.Link(payment.id, LinkKind.PAYMENT_FOR))
        yield()

        vm.onAction(ProactiveAction.Unlink(payment.id))
        yield()
        assertThat(store.linksOf(bill.id)).isEmpty()
        val undo = vm.state.value.unlinked!!

        vm.onAction(ProactiveAction.RestoreLinks(undo.links))
        yield()

        val restored = store.linksOf(bill.id).single()
        assertThat(restored.from).isEqualTo(bill.id)
        assertThat(restored.to).isEqualTo(payment.id)
        assertThat(restored.kind).isEqualTo(LinkKind.PAYMENT_FOR)
        assertThat(vm.state.value.chain.single { it.documentId == payment.id }.kind).isEqualTo(LinkKind.PAYMENT_FOR)
    }

    @Test
    fun the_notice_is_cleared_once_it_has_been_shown() = runTest {
        val bill = repository.create(title = "Bill", docType = DocumentType.UNKNOWN)
        val payment = repository.create(title = "Bank transfer", docType = DocumentType.UNKNOWN)
        val vm = viewModel(bill.id)
        open(vm)
        vm.onAction(ProactiveAction.Link(payment.id, LinkKind.RELATED))
        yield()
        vm.onAction(ProactiveAction.Unlink(payment.id))
        yield()
        assertThat(vm.state.value.unlinked).isNotNull()

        vm.onAction(ProactiveAction.NoticeShown)
        yield()

        assertThat(vm.state.value.notice).isNull()
    }

    @Test
    fun a_dismissed_date_stays_dismissed_and_is_not_listed() = runTest {
        val id = documentWithDueDate()
        val vm = viewModel(id)
        open(vm)
        vm.onAction(ProactiveAction.DismissDue(vm.state.value.dueDates.single()))
        yield()

        assertThat(store.dueOf(id).single().state).isEqualTo(DueState.DISMISSED)
        assertThat(vm.state.value.dueDates).isEmpty()
    }

    @Test
    fun a_date_dismissed_by_mistake_is_listed_again_when_its_undo_restores_it() = runTest {
        val id = documentWithDueDate()
        val vm = viewModel(id)
        open(vm)
        val due = vm.state.value.dueDates.single()
        vm.onAction(ProactiveAction.DismissDue(due))
        yield()
        assertThat(vm.state.value.dueDates).isEmpty()

        vm.onAction(ProactiveAction.RestoreDue(due))
        yield()

        assertThat(store.dueOf(id).single().state).isEqualTo(due.state)
        assertThat(vm.state.value.dueDates).hasSize(1)
    }

    @Test
    fun a_page_whose_text_was_never_read_is_counted_so_the_section_can_say_why_it_is_empty() = runTest {
        val document = repository.create(title = "Letter", docType = DocumentType.UNKNOWN)
        // No text file exists for this page, so the text was never read (A3-021).
        repository.addPage(document.id, originalPath = "never-read.jpg", originalHash = "hash", engineVersion = "test")
        val vm = viewModel(document.id)
        open(vm)

        assertThat(vm.state.value.unreadPages).isEqualTo(1)
        assertThat(vm.state.value.stalePages).isEqualTo(0)
        assertThat(vm.state.value.dueDates).isEmpty()
    }
}
