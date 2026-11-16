// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.send.UploadQueueRepository
import app.openscanner.core.database.UploadJobState
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.DestinationPolicy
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    private lateinit var settings: TypedSettingsStore<SendToSettings>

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
        settings = settingsStore(FOLDER_CHOSEN)
        sendQueue = sendQueueOf(repository, setOf(folder), source, settings, scheduler)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(uploads: Set<UploadDestination> = setOf(folder)) =
        SendingViewModel(repository, sendQueue, uploads, DestinationPolicy.ALLOW_ALL, profileStore(), settings)

    /** A source whose copy is made but whose move to the chosen folder fails, as a folder that cannot be made does. */
    private fun movesFail(): SendSource = object : SendSource by source {
        override suspend fun moveAfterSending(id: DocumentId, folderId: String?): OsResult<Unit> =
            OsResult.failure(OsError.Failed(SendQueue.REASON_MOVE_FAILED, null))
    }

    @Test
    fun `the list is told whether the settings hold a waiting send back for Wi-Fi or charging`() = runBlocking {
        settings.update { it.copy(wifiOnly = true) }
        val state = viewModel().state.first { it.loaded }
        assertTrue(state.wifiOnly)
        assertFalse(state.chargingOnly)
    }

    @Test
    fun `Try again on a send that reached its folder but was not moved there moves it, and says so when that fails too`() = runBlocking {
        sendQueue = sendQueueOf(repository, setOf(folder), movesFail(), settings, scheduler)
        sendQueue.request(docId, DestinationIds.FOLDER, inboxRemove = true)
        val id = dao.all().single().id
        sendQueue.run(id)
        assertEquals(UploadJobState.SENT.name, dao.all().single().state)
        assertEquals(SendQueue.REASON_MOVE_FAILED, dao.all().single().reasonKey)

        val vm = viewModel()
        vm.retry(id)

        assertEquals(SendTargetsViewModel.MESSAGE_MOVE_FAILED, vm.state.first { it.messageKey != null }.messageKey)
        assertEquals(UploadJobState.SENT.name, dao.all().single().state)
        assertEquals(SendQueue.REASON_MOVE_FAILED, dao.all().single().reasonKey)
    }

    @Test
    fun `Try again on a send whose move failed clears the reason once the move works`() = runBlocking {
        sendQueue = sendQueueOf(repository, setOf(folder), movesFail(), settings, scheduler)
        sendQueue.request(docId, DestinationIds.FOLDER, inboxRemove = true)
        val id = dao.all().single().id
        sendQueue.run(id)

        sendQueue = sendQueueOf(repository, setOf(folder), source, settings, scheduler)
        viewModel().retry(id)

        assertNull(dao.all().single().reasonKey)
        assertEquals(docId, source.moved.single().first)
    }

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
