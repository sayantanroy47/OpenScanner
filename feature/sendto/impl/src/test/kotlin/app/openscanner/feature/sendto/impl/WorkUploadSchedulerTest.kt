// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import app.openscanner.core.data.send.UploadJob
import app.openscanner.core.database.UploadJobState
import app.openscanner.feature.sendto.api.DestinationIds
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The WorkManager side of the queue (FR-SND-007, NFR-REL-003): one unique work per send, kept or replaced as asked, and stopped
 * for one send without touching the others.
 */
@RunWith(RobolectricTestRunner::class)
class WorkUploadSchedulerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var scheduler: WorkUploadScheduler

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        scheduler = WorkUploadScheduler(context, settingsStore(), profileStore())
    }

    // A cloud send, because it carries network constraints. WorkManager's test helper runs unconstrained work at once (and this
    // worker cannot be built in a test), so only a constrained send stays queued, as these tests expect. A folder send would not.
    private fun job(id: Long) = UploadJob(
        id = id,
        documentId = "doc-$id",
        destinationId = DestinationIds.DRIVE,
        contentHash = "h",
        displayName = "Invoice.pdf",
        state = UploadJobState.QUEUED,
        inboxRemove = false,
        attempts = 0,
        remoteId = null,
        remoteSize = null,
        resumeToken = null,
        bytesDone = 0L,
        bytesTotal = 0L,
        reasonKey = null,
        nextAttemptAt = null,
        createdAt = 0L,
        updatedAt = 0L,
    )

    private fun infos(id: Long): List<WorkInfo> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWork(UploadWorker.uniqueName(id)).get()

    @Test
    fun `a send is queued as one unique work item, waiting to run`() = runBlocking {
        scheduler.schedule(job(1L), replace = true)
        val work = infos(1L)
        assertEquals(1, work.size)
        assertEquals(WorkInfo.State.ENQUEUED, work.single().state)
    }

    @Test
    fun `asking again without replacing keeps the work already queued`() = runBlocking {
        scheduler.schedule(job(2L), replace = true)
        val first = infos(2L).single().id
        scheduler.schedule(job(2L), replace = false)
        assertEquals(first, infos(2L).single().id)
    }

    @Test
    fun `asking again with replace starts the work afresh`() = runBlocking {
        scheduler.schedule(job(3L), replace = true)
        val first = infos(3L).single().id
        scheduler.schedule(job(3L), replace = true)
        assertNotEquals(first, infos(3L).single().id)
    }

    @Test
    fun `cancelling one send stops only its work`() = runBlocking {
        scheduler.schedule(job(4L), replace = true)
        scheduler.schedule(job(5L), replace = true)
        scheduler.cancel(4L)
        assertEquals(WorkInfo.State.CANCELLED, infos(4L).single().state)
        assertEquals(WorkInfo.State.ENQUEUED, infos(5L).single().state)
    }

    @Test
    fun `each send has a unique work name of its own`() {
        assertNotEquals(UploadWorker.uniqueName(1L), UploadWorker.uniqueName(2L))
    }
}
