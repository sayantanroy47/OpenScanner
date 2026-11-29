// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.content.Context
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import app.openscanner.core.data.send.UploadQueueRepository
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.UploadDestination
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class UploadWorkTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var dao: FakeUploadJobDao
    private lateinit var source: FakeSendSource
    private lateinit var settings: TypedSettingsStore<SendToSettings>
    private val docId = DocumentId("doc-1")

    @Before
    fun setUp() {
        dao = FakeUploadJobDao()
        source = FakeSendSource(temp.newFolder("exports"))
        settings = settingsStore(FOLDER_CHOSEN)
        source.documents[docId] = document()
    }

    private fun sendQueue(destination: UploadDestination): SendQueue = sendQueueOf(
        queue = UploadQueueRepository(dao, TestDispatchers(eager = true)),
        destinations = setOf(destination),
        source = source,
        settings = settings,
        scheduler = RecordingScheduler(),
    )

    private fun worker(jobId: Long?, queue: SendQueue): ListenableWorker {
        val data = if (jobId == null) workDataOf() else workDataOf(UploadWorker.KEY_JOB_ID to jobId)
        return TestListenableWorkerBuilder<UploadWorker>(context)
            .setInputData(data)
            .setWorkerFactory(
                object : WorkerFactory() {
                    override fun createWorker(
                        appContext: Context,
                        workerClassName: String,
                        workerParameters: WorkerParameters,
                    ): ListenableWorker = UploadWorker(appContext, workerParameters, queue, UploadNotifications(appContext))
                },
            )
            .build()
    }

    private fun resultOf(worker: ListenableWorker): ListenableWorker.Result = worker.startWork().get()

    @Test
    fun `a worker with no job is a failure, since there is nothing to send`() {
        val queue = sendQueue(ScriptedDestination(id = DestinationIds.FOLDER))
        assertEquals(ListenableWorker.Result.failure(), resultOf(worker(null, queue)))
    }

    @Test
    fun `a send that reaches its destination finishes as a success`() = runBlocking {
        val folder = ScriptedDestination(id = DestinationIds.FOLDER, results = mutableListOf(UploadResult.Stored("r", 18L)))
        val queue = sendQueue(folder)
        queue.request(docId, DestinationIds.FOLDER)
        val id = dao.all().single().id

        assertEquals(ListenableWorker.Result.success(), resultOf(worker(id, queue)))
    }

    @Test
    fun `a transient failure asks WorkManager to retry, under its backoff`() = runBlocking {
        val folder = ScriptedDestination(id = DestinationIds.FOLDER, results = mutableListOf(UploadResult.Retry("folder_write_failed")))
        val queue = sendQueue(folder)
        queue.request(docId, DestinationIds.FOLDER)
        val id = dao.all().single().id

        assertEquals(ListenableWorker.Result.retry(), resultOf(worker(id, queue)))
    }

    @Test
    fun `an unexpected exception is a retry, so the row keeps its status and the backoff applies`() = runBlocking {
        val exploding = object : UploadDestination {
            override val id: String = DestinationIds.FOLDER
            override val order: Int = 1
            override val icon: ImageVector = OsIcons.Share
            override fun label(context: Context): String = id
            override suspend fun upload(request: UploadRequest): UploadResult =
                throw IllegalStateException("the provider crashed")
        }
        val queue = sendQueue(exploding)
        queue.request(docId, DestinationIds.FOLDER)
        val id = dao.all().single().id

        assertEquals(ListenableWorker.Result.retry(), resultOf(worker(id, queue)))
    }

    @Test
    fun `a cancelled job's worker finishes as a success and sends nothing`() = runBlocking {
        val folder = ScriptedDestination(id = DestinationIds.FOLDER)
        val queue = sendQueue(folder)
        queue.request(docId, DestinationIds.FOLDER)
        val id = dao.all().single().id
        queue.cancel(id)

        assertEquals(ListenableWorker.Result.success(), resultOf(worker(id, queue)))
        assertTrue(folder.requests.isEmpty())
    }

    // --- the constraints a send waits for ---------------------------------------------------

    @Test
    fun `a folder on the phone needs no network and no charger, so it is sent at once`() {
        val constraints = UploadConstraints.forDestination(DestinationIds.FOLDER, SendToSettings(wifiOnly = true, chargingOnly = true))
        assertEquals(NetworkType.NOT_REQUIRED, constraints.requiredNetworkType)
        assertFalse(constraints.requiresCharging())
    }

    @Test
    fun `a cloud destination waits for an unmetered connection when Wi-Fi only is on`() {
        val constraints = UploadConstraints.forDestination("drive", SendToSettings(wifiOnly = true))
        assertEquals(NetworkType.UNMETERED, constraints.requiredNetworkType)
    }

    @Test
    fun `a cloud destination uses any connection when Wi-Fi only is off`() {
        val constraints = UploadConstraints.forDestination("drive", SendToSettings(wifiOnly = false))
        assertEquals(NetworkType.CONNECTED, constraints.requiredNetworkType)
    }

    @Test
    fun `a cloud destination waits for a charger when that is asked for`() {
        assertTrue(UploadConstraints.forDestination("drive", SendToSettings(chargingOnly = true)).requiresCharging())
        assertFalse(UploadConstraints.forDestination("drive", SendToSettings(chargingOnly = false)).requiresCharging())
    }

    @Test
    fun `each job has its own unique work name, so a job never has two workers`() {
        assertEquals("upload-job-7", UploadWorker.uniqueName(7))
        assertTrue(UploadWorker.uniqueName(7) != UploadWorker.uniqueName(8))
    }
}
