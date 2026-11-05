// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.feature.sendto.api.DestinationPolicy
import app.openscanner.core.data.send.UploadQueueRepository
import app.openscanner.core.database.UploadJobState
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.UploadDestination
import app.openscanner.feature.sendto.api.UploadResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The Sending list's state and its retry and cancel actions (phase 2.4, FR-SND-007). */
@OptIn(ExperimentalCoroutinesApi::class)
class SendingViewModelTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val docId = DocumentId("doc-1")
    private lateinit var dao: FakeUploadJobDao
    private lateinit var repository: UploadQueueRepository
    private lateinit var folder: ScriptedDestination
    private lateinit var source: FakeSendSource
    private lateinit var scheduler: RecordingScheduler
    private lateinit var sendQueue: SendQueue

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        dao = FakeUploadJobDao()
        repository = UploadQueueRepository(dao, TestDispatchers(eager = true))
        folder = ScriptedDestination(
            id = DestinationIds.FOLDER,
            order = 10,
            results = mutableListOf(UploadResult.Stored("remote-1", remoteSize = 18L)),
            labelText = "Save to a folder",
        )
        source = FakeSendSource(temp.newFolder("exports"))
        source.documents[docId] = document()
        scheduler = RecordingScheduler()
        sendQueue = sendQueueOf(repository, setOf(folder), source, settingsStore(FOLDER_CHOSEN), scheduler)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(uploads: Set<UploadDestination> = setOf(folder)) = SendingViewModel(repository, sendQueue, uploads, DestinationPolicy.ALLOW_ALL, profileStore())

    @Test
    fun `the list holds every send, and names only the destinations this build offers, in order`() = runBlocking {
        sendQueue.request(docId, DestinationIds.FOLDER)
        val vm = viewModel(setOf(folder, NotOfferedDestination(DestinationIds.DRIVE, order = 30)))
        val state = vm.state.first { it.loaded }
        assertEquals(1, state.jobs.size)
        assertEquals(listOf(DestinationIds.FOLDER), state.destinations.map { it.id })
    }

    @Test
    fun `an empty queue is loaded and empty, not still loading`() = runBlocking {
        val state = viewModel().state.first { it.loaded }
        assertTrue(state.jobs.isEmpty())
    }

    @Test
    fun `retry starts a failed send again, and a worker is started for it`() = runBlocking {
        folder = ScriptedDestination(
            id = DestinationIds.FOLDER,
            order = 10,
            results = mutableListOf(UploadResult.Failed("folder_permission_lost")),
        )
        sendQueue = sendQueueOf(repository, setOf(folder), source, settingsStore(FOLDER_CHOSEN), scheduler)
        sendQueue.request(docId, DestinationIds.FOLDER)
        val id = dao.all().single().id
        sendQueue.run(id)
        assertEquals(UploadJobState.FAILED.name, dao.all().single().state)

        val vm = viewModel()
        vm.retry(id)

        assertEquals(UploadJobState.QUEUED.name, dao.all().single().state)
        assertEquals(2, scheduler.scheduled.size)
    }

    @Test
    fun `cancel stops a send that has not finished, and stops its worker`() = runBlocking {
        sendQueue.request(docId, DestinationIds.FOLDER)
        val id = dao.all().single().id
        viewModel().cancel(id)
        assertEquals(UploadJobState.CANCELLED.name, dao.all().single().state)
        assertEquals(listOf(id), scheduler.cancelled)
    }

    @Test
    fun `cancel does not undo a send that already reached its destination`() = runBlocking {
        sendQueue.request(docId, DestinationIds.FOLDER)
        val id = dao.all().single().id
        sendQueue.run(id)
        viewModel().cancel(id)
        assertEquals(UploadJobState.SENT.name, dao.all().single().state)
    }

    @Test
    fun `a retry the queue refuses says why, rather than doing nothing`() = runBlocking {
        val vm = viewModel()
        // No row has this id, so the queue has nothing to start: the list must say the document is missing, not stay silent (A10a-004).
        vm.retry(999L)
        val state = vm.state.first { it.messageKey != null }
        assertEquals(SendTargetsViewModel.MESSAGE_NO_DOCUMENT, state.messageKey)
    }
}
