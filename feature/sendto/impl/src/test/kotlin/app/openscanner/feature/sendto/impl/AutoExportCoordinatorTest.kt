// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.core.data.send.UploadQueueRepository
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.ProcessingState
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.UploadResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The watcher that sends each finished document (FR-SND-003): what counts as finished, what is left alone, and what the settings
 * decide. The library is a fake flow the test writes into, so each step is a change a person would make.
 *
 * Time is advanced with [runCurrent], not `advanceUntilIdle`: the watcher is a background coroutine, and `advanceUntilIdle`
 * returns without running background work, so the watcher would never see a change.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AutoExportCoordinatorTest {
    /** The library, as a flow the test controls. */
    private class FakeLibrary : LiveDocuments {
        val documents = MutableStateFlow<List<Document>>(emptyList())

        override fun observeLive(): Flow<List<Document>> = documents
    }

    private lateinit var library: FakeLibrary
    private lateinit var dao: FakeUploadJobDao
    private lateinit var source: FakeSendSource
    private lateinit var scheduler: RecordingScheduler
    private lateinit var settings: TypedSettingsStore<SendToSettings>

    @Before
    fun setUp() {
        library = FakeLibrary()
        dao = FakeUploadJobDao()
        source = FakeSendSource(java.nio.file.Files.createTempDirectory("auto-export").toFile())
        scheduler = RecordingScheduler()
        settings = settingsStore(SendToSettings(autoExport = true, defaultFolderUri = "content://tree/receipts"))
    }

    private fun coordinator(): AutoExportCoordinator = AutoExportCoordinator(
        documents = library,
        settings = settings,
        sendQueue = sendQueueOf(
            queue = UploadQueueRepository(dao, TestDispatchers(eager = true)),
            destinations = setOf(ScriptedDestination(id = DestinationIds.FOLDER, results = mutableListOf(UploadResult.Stored("r", 18L)))),
            source = source,
            settings = settings,
            scheduler = scheduler,
        ),
    )

    /** A finished document, registered with the source so the queue can build its export. */
    private fun finished(id: String, updated: Long = 1_000L): Document {
        val doc = document(id = id, updated = updated).copy(processingState = ProcessingState.DONE)
        source.documents[DocumentId(id)] = doc
        return doc
    }

    @Test
    fun `documents already finished when watching began are not sent`() = runTest {
        library.documents.value = listOf(finished("a"))
        coordinator().start(backgroundScope)
        runCurrent()
        assertTrue(scheduler.scheduled.isEmpty())
    }

    @Test
    fun `a document finished after watching began is sent to the folder`() = runTest {
        library.documents.value = listOf(finished("a"))
        coordinator().start(backgroundScope)
        runCurrent()

        library.documents.value = listOf(finished("a"), finished("b"))
        runCurrent()

        assertEquals(1, scheduler.scheduled.size)
        assertEquals("b", scheduler.scheduled.single().first.documentId)
    }

    @Test
    fun `a document marked sensitive is never sent to the folder by itself`() = runTest {
        library.documents.value = listOf(finished("a"))
        coordinator().start(backgroundScope)
        runCurrent()

        library.documents.value = listOf(finished("a"), finished("s").copy(sensitive = true))
        runCurrent()

        assertTrue(scheduler.scheduled.isEmpty())
    }

    @Test
    fun `a document is sent once it is finished, not while it is still processing`() = runTest {
        library.documents.value = listOf(finished("a"))
        coordinator().start(backgroundScope)
        runCurrent()

        val processing = document(id = "c").copy(processingState = ProcessingState.PROCESSING)
        library.documents.value = listOf(finished("a"), processing)
        runCurrent()
        assertTrue(scheduler.scheduled.isEmpty())

        library.documents.value = listOf(finished("a"), finished("c"))
        runCurrent()
        assertEquals(1, scheduler.scheduled.size)
    }

    @Test
    fun `a document that is emitted again unchanged is not sent again`() = runTest {
        library.documents.value = listOf(finished("a"))
        coordinator().start(backgroundScope)
        runCurrent()
        library.documents.value = listOf(finished("a"), finished("b"))
        runCurrent()
        library.documents.value = listOf(finished("a"), finished("b"))
        runCurrent()
        assertEquals(1, scheduler.scheduled.size)
    }

    @Test
    fun `a document that is edited and finished again is sent again as a new version`() = runTest {
        library.documents.value = listOf(finished("a"))
        coordinator().start(backgroundScope)
        runCurrent()
        library.documents.value = listOf(finished("a"), finished("b", updated = 1_000L))
        runCurrent()
        library.documents.value = listOf(finished("a"), finished("b", updated = 2_000L))
        runCurrent()
        assertEquals(2, scheduler.scheduled.size)
        assertTrue(scheduler.scheduled[0].first.contentHash != scheduler.scheduled[1].first.contentHash)
    }

    @Test
    fun `nothing is sent while auto-export is off`() = runTest {
        settings.update { it.copy(autoExport = false) }
        library.documents.value = listOf(finished("a"))
        coordinator().start(backgroundScope)
        runCurrent()
        library.documents.value = listOf(finished("a"), finished("b"))
        runCurrent()
        assertTrue(scheduler.scheduled.isEmpty())
    }

    @Test
    fun `nothing is sent until a folder is chosen`() = runTest {
        settings.update { it.copy(defaultFolderUri = null) }
        library.documents.value = listOf(finished("a"))
        coordinator().start(backgroundScope)
        runCurrent()
        library.documents.value = listOf(finished("a"), finished("b"))
        runCurrent()
        assertTrue(scheduler.scheduled.isEmpty())
    }

    @Test
    fun `move after sending is passed on, so the verified document moves to its folder`() = runTest {
        settings.update { it.copy(inboxMode = true) }
        library.documents.value = listOf(finished("a"))
        coordinator().start(backgroundScope)
        runCurrent()
        library.documents.value = listOf(finished("a"), finished("b"))
        runCurrent()
        assertTrue(scheduler.scheduled.single().first.inboxRemove)
    }
}
