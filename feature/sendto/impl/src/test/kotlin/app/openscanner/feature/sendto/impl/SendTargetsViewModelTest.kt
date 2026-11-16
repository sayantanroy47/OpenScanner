// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.content.Context
import androidx.compose.ui.graphics.vector.ImageVector
import app.openscanner.core.data.send.UploadQueueRepository
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.DestinationPolicy
import app.openscanner.feature.sendto.api.IntentDestination
import app.openscanner.feature.sendto.api.UploadDestination
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Which destinations the share sheet lists, and in what order (FR-SND-003, FR-SND-005, FR-SND-006). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SendTargetsViewModelTest {
    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(
        uploads: Set<UploadDestination>,
        intents: Set<IntentDestination>,
    ): SendTargetsViewModel {
        val settings = settingsStore(FOLDER_CHOSEN)
        val queue = sendQueueOf(
            queue = UploadQueueRepository(FakeUploadJobDao(), TestDispatchers(eager = true)),
            destinations = uploads,
            source = FakeSendSource(File(System.getProperty("java.io.tmpdir").orEmpty())),
            settings = settings,
            scheduler = RecordingScheduler(),
        )
        return SendTargetsViewModel(uploads, intents, queue, settings, DestinationPolicy.ALLOW_ALL, profileStore())
    }

    private fun ids(vm: SendTargetsViewModel, settings: SendToSettings = SendToSettings.Default): List<String> =
        vm.targetsFor(settings).map { it.info.id }

    @Test
    fun `targets are listed in the order their contributions give`() {
        val vm = viewModel(
            uploads = setOf(
                ScriptedDestination(id = DestinationIds.DRIVE, order = 30),
                ScriptedDestination(id = DestinationIds.FOLDER, order = 10),
            ),
            intents = setOf(FakeIntentDestination(DestinationIds.EMAIL, order = 20)),
        )
        assertEquals(listOf(DestinationIds.FOLDER, DestinationIds.EMAIL, DestinationIds.DRIVE), ids(vm))
    }

    @Test
    fun `the email to me preset is hidden until the person sets their own address`() {
        val vm = viewModel(
            uploads = emptySet(),
            intents = setOf(
                FakeIntentDestination(DestinationIds.EMAIL, order = 20),
                FakeIntentDestination(DestinationIds.EMAIL_SELF, order = 21),
            ),
        )
        assertEquals(listOf(DestinationIds.EMAIL), ids(vm))
        assertEquals(
            listOf(DestinationIds.EMAIL, DestinationIds.EMAIL_SELF),
            ids(vm, SendToSettings(emailSelfAddress = "me@example.org")),
        )
    }

    @Test
    fun `a destination that is not offered is not listed, rather than shown as a dead button`() {
        val vm = viewModel(
            uploads = setOf(
                ScriptedDestination(id = DestinationIds.FOLDER, order = 10),
                NotOfferedDestination(id = DestinationIds.DRIVE, order = 30),
            ),
            intents = emptySet(),
        )
        assertEquals(listOf(DestinationIds.FOLDER), ids(vm))
    }

    @Test
    fun `an empty build lists nothing`() {
        assertEquals(emptyList<String>(), ids(viewModel(emptySet(), emptySet())))
    }

    // --- a tap on a saved place sends at once, and reports the queued send for Undo (Milestone R, R.fix1) ---

    @get:Rule
    val temp = TemporaryFolder()

    private val docId = DocumentId("doc-1")

    /** A send view model over one folder destination (or [destination]), with the document in place and the queue's parts kept. */
    private inner class Sending(
        destination: UploadDestination,
        initial: SendToSettings = FOLDER_CHOSEN,
    ) {
        val settings = settingsStore(initial)
        val scheduler = RecordingScheduler()
        val queue: SendQueue
        val vm: SendTargetsViewModel

        init {
            val source = FakeSendSource(temp.newFolder())
            source.documents[docId] = document()
            val destinations = setOf(destination)
            queue = sendQueueOf(
                queue = UploadQueueRepository(FakeUploadJobDao(), TestDispatchers(eager = true)),
                destinations = destinations,
                source = source,
                settings = this.settings,
                scheduler = scheduler,
            )
            vm = SendTargetsViewModel(destinations, emptySet(), queue, this.settings, DestinationPolicy.ALLOW_ALL, profileStore())
        }
    }

    @Test
    fun `a send that starts is reported once, with its job, and nothing waits for a folder on the phone`() {
        val sending = Sending(ScriptedDestination(id = DestinationIds.FOLDER, order = 10))
        val reported = mutableListOf<QueuedSend>()

        sending.vm.send(docId, DestinationIds.FOLDER) { reported += it }

        assertEquals(1, reported.size)
        assertFalse(reported.single().waits)
        assertEquals(SendTargetsViewModel.MESSAGE_QUEUED, sending.vm.state.value.messageKey)
    }

    @Test
    fun `asking again for a send already queued reports the same job, so Undo cancels that one send`() {
        val sending = Sending(ScriptedDestination(id = DestinationIds.FOLDER, order = 10))
        val reported = mutableListOf<QueuedSend>()

        sending.vm.send(docId, DestinationIds.FOLDER) { reported += it }
        sending.vm.send(docId, DestinationIds.FOLDER) { reported += it }

        assertEquals(2, reported.size)
        assertEquals(1, reported.map { it.jobId }.toSet().size)
        assertEquals(SendTargetsViewModel.MESSAGE_QUEUED, sending.vm.state.value.messageKey)
    }

    @Test
    fun `a cloud send under the Wi-Fi only setting is reported as waiting in Sending`() {
        val sending = Sending(ScriptedDestination(id = DestinationIds.DRIVE, order = 20))
        val reported = mutableListOf<QueuedSend>()

        sending.vm.send(docId, DestinationIds.DRIVE) { reported += it }

        assertTrue(reported.single().waits)
    }

    @Test
    fun `a place's choice is kept before its send is queued, so the send is built with it`() = runBlocking {
        val sending = Sending(ScriptedDestination(id = DestinationIds.FOLDER, order = 10))

        sending.vm.send(docId, DestinationIds.FOLDER, PlaceDefault(ExportFormat.JPG, presetId = null)) {}

        assertEquals(ExportFormat.JPG.id, sending.settings.get().placeFormats[DestinationIds.FOLDER])
    }

    @Test
    fun `undo cancels the send it was reported for while no worker has started it`() = runBlocking {
        val sending = Sending(ScriptedDestination(id = DestinationIds.FOLDER, order = 10))
        val reported = mutableListOf<QueuedSend>()
        sending.vm.send(docId, DestinationIds.FOLDER) { reported += it }
        sending.scheduler.cancelled.clear()

        assertTrue(sending.vm.undoQueued(reported.single().jobId))

        assertEquals(listOf(reported.single().jobId), sending.scheduler.cancelled)
    }

    @Test
    fun `undo after the send has finished says so by returning false`() = runBlocking {
        val sending =
            Sending(
                ScriptedDestination(
                    id = DestinationIds.FOLDER,
                    order = 10,
                    results = mutableListOf(UploadResult.Stored("r-1", remoteSize = 0L)),
                ),
            )
        val reported = mutableListOf<QueuedSend>()
        sending.vm.send(docId, DestinationIds.FOLDER) { reported += it }
        sending.queue.run(reported.single().jobId)

        assertFalse(sending.vm.undoQueued(reported.single().jobId))
    }
}

/** A destination this build cannot offer, such as Drive without a client id. */
internal class NotOfferedDestination(
    override val id: String,
    override val order: Int,
) : UploadDestination {
    override val icon: ImageVector get() = OsIcons.Share

    override fun label(context: Context): String = id

    override fun isOffered(): Boolean = false

    override suspend fun upload(request: UploadRequest): UploadResult = UploadResult.Failed("not_offered")
}
