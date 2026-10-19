// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.core.common.sha256Hex
import app.openscanner.core.data.send.UploadQueueRepository
import app.openscanner.core.database.UploadJobState
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.feature.sendto.api.DestinationConnection
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.UploadResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SendQueueTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var dao: FakeUploadJobDao
    private lateinit var source: FakeSendSource
    private lateinit var scheduler: RecordingScheduler
    private lateinit var settings: app.openscanner.core.datastore.TypedSettingsStore<SendToSettings>
    private lateinit var folder: ScriptedDestination
    private val docId = DocumentId("doc-1")

    @Before
    fun setUp() {
        dao = FakeUploadJobDao()
        source = FakeSendSource(temp.newFolder("exports"))
        scheduler = RecordingScheduler()
        settings = settingsStore()
        // The export writes 18 bytes (see FakeSendSource.content), so a folder that confirms them is a full confirmation.
        folder = ScriptedDestination(id = DestinationIds.FOLDER, results = mutableListOf(UploadResult.Stored("remote-1", remoteSize = 18)))
        source.documents[docId] = document()
    }

    private fun queue(vararg destinations: ScriptedDestination): SendQueue = sendQueueOf(
        queue = UploadQueueRepository(dao, TestDispatchers(eager = true)),
        destinations = if (destinations.isEmpty()) setOf(folder) else destinations.toSet(),
        source = source,
        settings = settings,
        scheduler = scheduler,
    )

    // --- requesting a send ----------------------------------------------------------------

    @Test
    fun `a request for a destination this build does not have is refused`() = runBlocking {
        assertEquals(SendRequest.NoDestination, queue().request(docId, "nowhere"))
        assertTrue(scheduler.scheduled.isEmpty())
    }

    @Test
    fun `a request for a document that is gone is refused`() = runBlocking {
        assertEquals(SendRequest.NoDocument, queue().request(DocumentId("missing"), DestinationIds.FOLDER))
    }

    @Test
    fun `a new request is queued and a worker is replaced onto it`() = runBlocking {
        val result = queue().request(docId, DestinationIds.FOLDER)
        assertTrue(result is SendRequest.Queued && result.started)
        assertEquals(listOf(true), scheduler.scheduled.map { it.second })
        assertEquals(UploadJobState.QUEUED, (result as SendRequest.Queued).job.state)
    }

    @Test
    fun `asking again while queued does not make a second row`() = runBlocking {
        val queue = queue()
        queue.request(docId, DestinationIds.FOLDER)
        queue.request(docId, DestinationIds.FOLDER)
        assertEquals(1, dao.all().size)
    }

    @Test
    fun `the file name at the destination is the template resolved, made safe, with the format's extension`() = runBlocking {
        queue().request(docId, DestinationIds.FOLDER)
        assertEquals("Invoice March.pdf", dao.all().single().displayName)
    }

    @Test
    fun `a document already sent under this revision is reported as sent and not sent again`() = runBlocking {
        val queue = queue()
        queue.request(docId, DestinationIds.FOLDER)
        queue.run(dao.all().single().id)
        scheduler.scheduled.clear()

        val again = queue.request(docId, DestinationIds.FOLDER)

        assertTrue("expected AlreadySent but was $again", again is SendRequest.AlreadySent)
        assertTrue("no worker may be started for sent content", scheduler.scheduled.isEmpty())
        assertEquals(1, folder.requests.size)
    }

    @Test
    fun `a document changed after it was sent is queued as a new send`() = runBlocking {
        val queue = queue()
        queue.request(docId, DestinationIds.FOLDER)
        queue.run(dao.all().single().id)
        source.documents[docId] = document(updated = 2_000)

        val changed = queue.request(docId, DestinationIds.FOLDER)

        assertTrue(changed is SendRequest.Queued && changed.started)
        assertEquals(UploadJobState.QUEUED.name, dao.all().single().state)
    }

    @Test
    fun `a changed page count is a new revision too`() = runBlocking {
        val queue = queue()
        queue.request(docId, DestinationIds.FOLDER)
        queue.run(dao.all().single().id)
        source.pages = 5
        val changed = queue.request(docId, DestinationIds.FOLDER)
        assertTrue(changed is SendRequest.Queued && changed.started)
    }

    // --- what a worker does ---------------------------------------------------------------

    @Test
    fun `a stored result marks the send sent with its remote id, and the hash of the file is what the destination was given`() = runBlocking {
        val queue = queue()
        queue.request(docId, DestinationIds.FOLDER)
        val step = queue.run(dao.all().single().id)

        assertEquals(SendStep.DONE, step)
        val row = dao.all().single()
        assertEquals(UploadJobState.SENT.name, row.state)
        assertEquals("remote-1", row.remoteId)
        val request = folder.requests.single()
        assertEquals(request.file.inputStream().sha256Hex(), request.contentHash)
        assertEquals("Invoice March.pdf", request.displayName)
        assertEquals("application/pdf", request.mimeType)
    }

    @Test
    fun `the export is built in the format the settings choose`() = runBlocking {
        settings.update { it.copy(sendFormat = "zip") }
        queue().request(docId, DestinationIds.FOLDER)
        queue().run(dao.all().single().id)
        assertEquals(ExportFormat.ZIP, source.exports.single().format)
    }

    @Test
    fun `a transient failure is recorded as waiting and asks for a retry`() = runBlocking {
        folder = ScriptedDestination(id = DestinationIds.FOLDER, results = mutableListOf(UploadResult.Retry("folder_write_failed")))
        val queue = queue()
        queue.request(docId, DestinationIds.FOLDER)

        val step = queue.run(dao.all().single().id)

        assertEquals(SendStep.RETRY, step)
        val row = dao.all().single()
        assertEquals(UploadJobState.WAITING.name, row.state)
        assertEquals("folder_write_failed", row.reasonKey)
        assertNull(row.nextAttemptAt)
    }

    @Test
    fun `a retry the service asked for records when it may run next`() = runBlocking {
        folder = ScriptedDestination(id = DestinationIds.FOLDER, results = mutableListOf(UploadResult.Retry("rate", afterMillis = 60_000)))
        val queue = queue()
        queue.request(docId, DestinationIds.FOLDER)
        val before = System.currentTimeMillis()
        queue.run(dao.all().single().id)
        val at = dao.all().single().nextAttemptAt!!
        assertTrue(at >= before + 60_000)
    }

    @Test
    fun `a send that keeps failing is stopped after the attempt limit, not retried for ever`() = runBlocking {
        folder = ScriptedDestination(id = DestinationIds.FOLDER, results = mutableListOf(UploadResult.Retry("folder_write_failed")))
        val queue = queue()
        queue.request(docId, DestinationIds.FOLDER)
        val id = dao.all().single().id

        var last: SendStep? = null
        repeat(SendQueue.MAX_ATTEMPTS) { last = queue.run(id) }

        assertEquals(SendStep.DONE, last)
        val row = dao.all().single()
        assertEquals(UploadJobState.FAILED.name, row.state)
        assertEquals(SendQueue.REASON_GAVE_UP, row.reasonKey)
    }

    @Test
    fun `a failure the destination calls permanent is recorded and not retried`() = runBlocking {
        folder = ScriptedDestination(id = DestinationIds.FOLDER, results = mutableListOf(UploadResult.Failed("folder_permission_lost")))
        val queue = queue()
        queue.request(docId, DestinationIds.FOLDER)
        assertEquals(SendStep.DONE, queue.run(dao.all().single().id))
        val row = dao.all().single()
        assertEquals(UploadJobState.FAILED.name, row.state)
        assertEquals("folder_permission_lost", row.reasonKey)
    }

    @Test
    fun `a destination that needs a sign-in parks the send until the person signs in`() = runBlocking {
        folder = ScriptedDestination(id = DestinationIds.FOLDER, results = mutableListOf(UploadResult.NeedsSignIn))
        val queue = queue()
        queue.request(docId, DestinationIds.FOLDER)
        assertEquals(SendStep.DONE, queue.run(dao.all().single().id))
        assertEquals(UploadJobState.NEEDS_SIGN_IN.name, dao.all().single().state)
    }

    @Test
    fun `a destination that is not connected is not uploaded to at all`() = runBlocking {
        val cloud = ScriptedDestination(id = "drive", connectionState = DestinationConnection.NotConnected)
        val queue = queue(cloud)
        queue.request(docId, "drive")
        assertEquals(SendStep.DONE, queue.run(dao.all().single().id))
        assertTrue("no upload without a connection", cloud.requests.isEmpty())
        assertEquals(UploadJobState.NEEDS_SIGN_IN.name, dao.all().single().state)
        assertEquals(SendQueue.REASON_SIGN_IN, dao.all().single().reasonKey)
    }

    @Test
    fun `a partial transfer keeps its session, and the next attempt is given it back`() = runBlocking {
        val drive = ScriptedDestination(
            id = "drive",
            results = mutableListOf(
                UploadResult.Partial("https://upload.example/session/1", sentBytes = 8_388_608),
                UploadResult.Stored("file-9", remoteSize = 18),
            ),
        )
        val queue = queue(drive)
        queue.request(docId, "drive")
        val id = dao.all().single().id

        assertEquals(SendStep.RETRY, queue.run(id))
        assertEquals("https://upload.example/session/1", dao.all().single().resumeToken)
        assertEquals(8_388_608L, dao.all().single().bytesDone)

        assertEquals(SendStep.DONE, queue.run(id))
        assertNull(drive.requests[0].resumeToken)
        assertEquals("https://upload.example/session/1", drive.requests[1].resumeToken)
        assertEquals(UploadJobState.SENT.name, dao.all().single().state)
    }

    @Test
    fun `an export that fails is recorded as failed with its reason`() = runBlocking {
        source.exportFails = true
        val queue = queue()
        queue.request(docId, DestinationIds.FOLDER)
        assertEquals(SendStep.DONE, queue.run(dao.all().single().id))
        val row = dao.all().single()
        assertEquals(UploadJobState.FAILED.name, row.state)
        assertEquals(SendQueue.REASON_EXPORT_FAILED, row.reasonKey)
        assertTrue(folder.requests.isEmpty())
    }

    @Test
    fun `a destination removed from this build fails its sends with a reason, not silently`() = runBlocking {
        val queue = queue()
        queue.request(docId, DestinationIds.FOLDER)
        val gone = sendQueueOf(
            queue = UploadQueueRepository(dao, TestDispatchers(eager = true)),
            destinations = emptySet(),
            source = source,
            settings = settings,
            scheduler = scheduler,
        )
        assertEquals(SendStep.DONE, gone.run(dao.all().single().id))
        assertEquals(SendQueue.REASON_DESTINATION_GONE, dao.all().single().reasonKey)
    }

    @Test
    fun `a worker run for a send that already reached its destination uploads nothing`() = runBlocking {
        val queue = queue()
        queue.request(docId, DestinationIds.FOLDER)
        val id = dao.all().single().id
        queue.run(id)
        queue.run(id)
        assertEquals("the second run must not send again", 1, folder.requests.size)
    }

    @Test
    fun `inbox mode removes the local copy only after the folder holds the same number of bytes`() = runBlocking {
        val queue = queue()
        queue.request(docId, DestinationIds.FOLDER, inboxRemove = true)
        queue.run(dao.all().single().id)
        assertEquals(listOf(docId), source.trashed)
    }

    @Test
    fun `inbox mode does not remove a local copy the folder did not confirm in full`() = runBlocking {
        val mismatched = ScriptedDestination(id = DestinationIds.FOLDER, results = mutableListOf(UploadResult.Stored("r", remoteSize = 1)))
        val queue = sendQueueOf(
            queue = UploadQueueRepository(dao, TestDispatchers(eager = true)),
            destinations = setOf(mismatched),
            source = source,
            settings = settings,
            scheduler = scheduler,
        )
        queue.request(docId, DestinationIds.FOLDER, inboxRemove = true)
        queue.run(dao.all().single().id)
        assertTrue(source.trashed.isEmpty())
        assertEquals(UploadJobState.SENT.name, dao.all().single().state)
    }

    @Test
    fun `without inbox mode the local copy is kept`() = runBlocking {
        val queue = queue()
        queue.request(docId, DestinationIds.FOLDER, inboxRemove = false)
        queue.run(dao.all().single().id)
        assertTrue(source.trashed.isEmpty())
    }

    @Test
    fun `inbox mode is for the folder only, so a cloud send never trashes a document`() = runBlocking {
        val cloud = ScriptedDestination(id = "drive", results = mutableListOf(UploadResult.Stored("r", remoteSize = 18)))
        val queue = queue(cloud)
        queue.request(docId, "drive", inboxRemove = true)
        queue.run(dao.all().single().id)
        assertTrue(source.trashed.isEmpty())
    }

    // --- cancelling and resuming ----------------------------------------------------------

    @Test
    fun `cancel stops the worker and marks the send cancelled`() = runBlocking {
        val queue = queue()
        queue.request(docId, DestinationIds.FOLDER)
        val id = dao.all().single().id
        val cancelled = queue.cancel(id)
        assertEquals(UploadJobState.CANCELLED, cancelled!!.state)
        assertEquals(listOf(id), scheduler.cancelled)
    }

    @Test
    fun `retry starts a failed send again under its own destination`() = runBlocking {
        folder = ScriptedDestination(id = DestinationIds.FOLDER, results = mutableListOf(UploadResult.Failed("folder_permission_lost")))
        val queue = queue()
        queue.request(docId, DestinationIds.FOLDER)
        val id = dao.all().single().id
        queue.run(id)
        scheduler.scheduled.clear()

        val retried = queue.retry(id)

        assertTrue(retried is SendRequest.Queued && retried.started)
        assertEquals(UploadJobState.QUEUED.name, dao.all().single().state)
    }

    @Test
    fun `after a restart every unfinished send is scheduled without replacing running work, and sign-in waits are left alone`() = runBlocking {
        val queue = queue()
        queue.request(docId, DestinationIds.FOLDER)
        source.documents[DocumentId("doc-2")] = document(id = "doc-2")
        queue.request(DocumentId("doc-2"), DestinationIds.FOLDER)
        dao.all().first().let { row -> dao.update(row.copy(state = UploadJobState.SENT.name)) }
        scheduler.scheduled.clear()

        queue.resumeUnfinished()

        assertEquals(1, scheduler.scheduled.size)
        assertFalse("running work must not be replaced", scheduler.scheduled.single().second)
    }

    // --- the rules the queue derives from settings and documents --------------------------

    @Test
    fun `an unknown send format falls back to PDF, which every destination takes`() {
        assertEquals(ExportFormat.PDF, SendQueue.sendFormat(SendToSettings(sendFormat = "not-a-format")))
        assertEquals(ExportFormat.ZIP, SendQueue.sendFormat(SendToSettings(sendFormat = "zip")))
    }

    @Test
    fun `the revision is the same for the same inputs and changes with each input`() {
        val base = document()
        val first = SendQueue.revisionOf(base, 2, ExportFormat.PDF, null)
        assertEquals(first, SendQueue.revisionOf(base, 2, ExportFormat.PDF, null))
        assertFalse(first == SendQueue.revisionOf(document(updated = 2_000), 2, ExportFormat.PDF, null))
        assertFalse(first == SendQueue.revisionOf(base, 3, ExportFormat.PDF, null))
        assertFalse(first == SendQueue.revisionOf(base, 2, ExportFormat.ZIP, null))
        assertFalse(first == SendQueue.revisionOf(base, 2, ExportFormat.PDF, "{date}"))
    }

    @Test
    fun `the file name is the template resolved and made safe`() {
        val named = SendQueue.displayNameOf(document(title = "A/B: report"), 1, ExportFormat.PDF, null)
        assertEquals("A B report.pdf", named)
    }
}
