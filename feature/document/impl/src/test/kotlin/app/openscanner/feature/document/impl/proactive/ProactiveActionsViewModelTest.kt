// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.proactive

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.proactive.ActionCandidate
import app.openscanner.core.domain.proactive.ActionKind
import app.openscanner.core.domain.proactive.DueState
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
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * The requests read from the text (FR-AI-011, not dates): they are listed, a reminder for one is asked for and then confirmed by a tap,
 * and it is dismissed or taken back by the person's own tap. Nothing is queued by showing one.
 */
class ProactiveActionsViewModelTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val fake = FakeDocumentStore()
    private val dispatchers = TestDispatchers(eager = true)
    private val repository by lazy {
        DocumentRepository(fake.documents, fake.pages, fake.versions, temp.store, dispatchers)
    }
    private val store = ProactiveFakeStore()
    private val queue = ProactiveFakeQueue()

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
        reminders = ReminderScheduler(store, queue),
        dispatchers = dispatchers,
    )

    private suspend fun TestScope.open(viewModel: ProactiveViewModel) {
        backgroundScope.launch { viewModel.state.collect { } }
        yield()
    }

    private suspend fun TestScope.documentWithRequest(): DocumentId {
        val document = repository.create(title = "Form", docType = DocumentType.UNKNOWN)
        store.keepAction(
            document.id,
            ActionCandidate(
                kind = ActionKind.SIGN,
                pageIndex = 0,
                literal = "Please sign and return the form",
                itemKey = "pleasesignandreturntheform",
                confidence = 0.8f,
            ),
        )
        return document.id
    }

    @Test
    fun a_request_read_from_the_text_is_listed_with_its_line() = runTest {
        val id = documentWithRequest()
        val vm = viewModel(id)
        open(vm)

        assertThat(vm.state.value.actions.map { it.literal }).containsExactly("Please sign and return the form")
    }

    @Test
    fun showing_a_request_queues_no_reminder() = runTest {
        val id = documentWithRequest()
        val vm = viewModel(id)
        open(vm)

        assertThat(queue.enqueued).isEmpty()
        assertThat(store.actionsOf(id).single().state).isEqualTo(DueState.SUGGESTED)
    }

    @Test
    fun asking_for_a_request_reminder_sets_nothing_until_the_person_confirms() = runTest {
        val id = documentWithRequest()
        val vm = viewModel(id)
        open(vm)
        val action = vm.state.value.actions.single()

        vm.onAction(ProactiveAction.AskActionReminder(action))
        yield()

        assertThat(vm.state.value.pendingAction).isEqualTo(action)
        assertThat(queue.enqueued).isEmpty()
    }

    @Test
    fun a_request_reminder_is_set_for_the_next_morning_once_the_person_confirms_with_a_tap() = runTest {
        val id = documentWithRequest()
        val vm = viewModel(id)
        open(vm)
        vm.onAction(ProactiveAction.AskActionReminder(vm.state.value.actions.single()))

        vm.onAction(ProactiveAction.ConfirmActionReminder(UserConfirmation.fromTap()))
        yield()

        assertThat(queue.enqueued).hasSize(1)
        assertThat(store.actionsOf(id).single().state).isEqualTo(DueState.REMINDER_SET)
        assertThat(vm.state.value.pendingAction).isNull()
        assertThat(vm.state.value.notice).isEqualTo(ProactiveNotice.REMINDER_SET)
    }

    @Test
    fun cancelling_the_request_question_sets_nothing() = runTest {
        val id = documentWithRequest()
        val vm = viewModel(id)
        open(vm)
        vm.onAction(ProactiveAction.AskActionReminder(vm.state.value.actions.single()))

        vm.onAction(ProactiveAction.CancelAskActionReminder)
        yield()

        assertThat(vm.state.value.pendingAction).isNull()
        assertThat(queue.enqueued).isEmpty()
    }

    @Test
    fun taking_a_request_reminder_back_cancels_it() = runTest {
        val id = documentWithRequest()
        val vm = viewModel(id)
        open(vm)
        vm.onAction(ProactiveAction.AskActionReminder(vm.state.value.actions.single()))
        vm.onAction(ProactiveAction.ConfirmActionReminder(UserConfirmation.fromTap()))
        yield()

        vm.onAction(ProactiveAction.TakeBackActionReminder(vm.state.value.actions.single(), UserConfirmation.fromTap()))
        yield()

        assertThat(queue.cancelled).hasSize(1)
        assertThat(store.actionsOf(id).single().state).isEqualTo(DueState.SUGGESTED)
    }

    @Test
    fun a_request_marked_not_an_action_leaves_the_list_and_stays_out() = runTest {
        val id = documentWithRequest()
        val vm = viewModel(id)
        open(vm)

        vm.onAction(ProactiveAction.DismissAction(vm.state.value.actions.single()))
        yield()

        assertThat(store.actionsOf(id).single().state).isEqualTo(DueState.DISMISSED)
        assertThat(vm.state.value.actions).isEmpty()
    }
}
