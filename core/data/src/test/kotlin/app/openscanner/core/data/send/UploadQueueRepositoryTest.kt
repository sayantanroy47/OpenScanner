// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.send

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.database.UploadJobDao
import app.openscanner.core.database.UploadJobEntity
import app.openscanner.core.database.UploadJobState
import app.openscanner.core.testing.TestDispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** An in-memory [UploadJobDao] with the same unique rule the table has: one row per document and destination. */
private class FakeUploadJobDao : UploadJobDao {
    private val rows = linkedMapOf<Long, UploadJobEntity>()
    private val changes = MutableStateFlow(0)
    private var nextId = 1L

    override suspend fun insertIfAbsent(job: UploadJobEntity): Long {
        if (rows.values.any { it.documentId == job.documentId && it.destinationId == job.destinationId }) return -1L
        val id = nextId++
        rows[id] = job.copy(id = id)
        changes.value++
        return id
    }

    override suspend fun find(documentId: String, destinationId: String): UploadJobEntity? =
        rows.values.firstOrNull { it.documentId == documentId && it.destinationId == destinationId }

    override suspend fun byId(id: Long): UploadJobEntity? = rows[id]

    override suspend fun all(): List<UploadJobEntity> = rows.values.sortedByDescending { it.updatedAt }

    override fun observeAll(): Flow<List<UploadJobEntity>> = changes.map { all() }

    override suspend fun unfinished(): List<UploadJobEntity> =
        rows.values.filter { UploadJobState.valueOf(it.state).isTerminal.not() }

    override suspend fun forDocument(documentId: String): List<UploadJobEntity> =
        rows.values.filter { it.documentId == documentId }

    override suspend fun update(job: UploadJobEntity) {
        rows[job.id] = job
        changes.value++
    }

    override suspend fun claim(id: Long, contentHash: String, now: Long): Int {
        val row = rows[id] ?: return 0
        if (row.contentHash != contentHash || row.state == "SENT" || row.state == "CANCELLED") return 0
        rows[id] = row.copy(state = "RUNNING", attempts = row.attempts + 1, nextAttemptAt = null, updatedAt = now)
        changes.value++
        return 1
    }

    override suspend fun updateUnlessCancelled(
        id: Long,
        contentHash: String,
        displayName: String,
        state: String,
        inboxRemove: Boolean,
        attempts: Int,
        remoteId: String?,
        remoteSize: Long?,
        resumeToken: String?,
        bytesDone: Long,
        bytesTotal: Long,
        reasonKey: String?,
        nextAttemptAt: Long?,
        updatedAt: Long,
    ): Int {
        val row = rows[id] ?: return 0
        if (row.contentHash != contentHash || (row.state == "CANCELLED" && state != "SENT")) return 0
        rows[id] = row.copy(
            displayName = displayName, state = state, inboxRemove = inboxRemove, attempts = attempts, remoteId = remoteId,
            remoteSize = remoteSize, resumeToken = resumeToken, bytesDone = bytesDone, bytesTotal = bytesTotal,
            reasonKey = reasonKey, nextAttemptAt = nextAttemptAt, updatedAt = updatedAt,
        )
        changes.value++
        return 1
    }

    override suspend fun cancel(id: Long, now: Long): Int {
        val row = rows[id] ?: return 0
        if (UploadJobState.valueOf(row.state).isTerminal) return 0
        rows[id] = row.copy(state = "CANCELLED", nextAttemptAt = null, updatedAt = now)
        changes.value++
        return 1
    }

    override suspend fun pruneFinished(before: Long): Int {
        val doomed = rows.values.filter { UploadJobState.valueOf(it.state).isTerminal && it.updatedAt < before }
        doomed.forEach { rows.remove(it.id) }
        if (doomed.isNotEmpty()) changes.value++
        return doomed.size
    }
}

class UploadQueueRepositoryTest {
    private lateinit var dao: FakeUploadJobDao
    private var now = 1_000L
    private lateinit var repository: UploadQueueRepository

    private val dispatchers: AppDispatchers = TestDispatchers(eager = true)

    @Before
    fun setUp() {
        dao = FakeUploadJobDao()
        repository = UploadQueueRepository(dao, dispatchers, clock = { now })
    }

    private suspend fun enqueue(revision: String = "rev-1", doc: String = "doc-1", dest: String = "folder") =
        repository.enqueue(doc, dest, revision, "Invoice.pdf")

    @Test
    fun `a new send is queued and asks for a worker`() = runBlocking {
        val result = enqueue()
        assertTrue(result.needsWork)
        assertEquals(UploadJobState.QUEUED, result.job.state)
        assertEquals("Invoice.pdf", result.job.displayName)
        assertEquals(0, result.job.attempts)
    }

    @Test
    fun `one row per document and destination, so a second request joins the first`() = runBlocking {
        val first = enqueue()
        val second = enqueue()
        assertEquals(first.job.id, second.job.id)
        assertEquals(1, dao.all().size)
    }

    @Test
    fun `different destinations for one document are separate sends`() = runBlocking {
        enqueue(dest = "folder")
        enqueue(dest = "drive")
        assertEquals(2, dao.all().size)
    }

    @Test
    fun `content already sent under the same revision is not sent again`() = runBlocking {
        val job = enqueue().job
        repository.claim(job.id, "rev-1")
        repository.update(job.id, "rev-1") { it.copy(state = UploadJobState.SENT, remoteId = "remote-1") }

        val again = enqueue()
        assertFalse("a sent revision must not ask for a worker", again.needsWork)
        assertEquals(UploadJobState.SENT, again.job.state)
        assertEquals("remote-1", again.job.remoteId)
    }

    @Test
    fun `a changed document after it was sent is a new send, and the old remote id is not reused`() = runBlocking {
        val job = enqueue().job
        repository.claim(job.id, "rev-1")
        repository.update(job.id, "rev-1") { it.copy(state = UploadJobState.SENT, remoteId = "remote-1", remoteSize = 10) }

        val changed = enqueue(revision = "rev-2")
        assertTrue(changed.needsWork)
        assertEquals(UploadJobState.QUEUED, changed.job.state)
        assertEquals("rev-2", changed.job.contentHash)
        assertNull(changed.job.remoteId)
        assertNull(changed.job.remoteSize)
    }

    @Test
    fun `a re-queue is refused for a row that moved after it was read, and the row is left as it is`() = runBlocking {
        val job = enqueue().job
        repository.cancel(job.id)

        // An enqueue that read the row before the cancel must not write its re-queue over the cancelled row (A14b-013).
        val refused = dao.resetIf(job.id, "rev-1", UploadJobState.QUEUED.name, "rev-2", "Invoice.pdf", false, now)

        assertFalse(refused)
        assertEquals(UploadJobState.CANCELLED.name, dao.byId(job.id)!!.state)
        assertEquals("rev-1", dao.byId(job.id)!!.contentHash)
    }

    @Test
    fun `a re-queue for new content starts from the row as it is now`() = runBlocking {
        val job = enqueue().job
        repository.cancel(job.id)

        val again = enqueue(revision = "rev-2")

        assertTrue(again.needsWork)
        assertEquals(UploadJobState.QUEUED, again.job.state)
        assertEquals("rev-2", again.job.contentHash)
        assertEquals(job.id, again.job.id)
    }

    @Test
    fun `a failed send starts again when the person asks`() = runBlocking {
        val job = enqueue().job
        repository.claim(job.id, "rev-1")
        repository.update(job.id, "rev-1") { it.copy(state = UploadJobState.FAILED, reasonKey = "folder_write_failed") }

        val retried = enqueue()
        assertTrue(retried.needsWork)
        assertEquals(UploadJobState.QUEUED, retried.job.state)
        assertNull(retried.job.reasonKey)
        assertEquals(0, retried.job.attempts)
    }

    @Test
    fun `a send already running is joined without a second worker`() = runBlocking {
        val job = enqueue().job
        repository.claim(job.id, "rev-1")
        val joined = enqueue()
        assertFalse(joined.needsWork)
        assertEquals(UploadJobState.RUNNING, joined.job.state)
    }

    @Test
    fun `claim counts the attempt and marks the row running`() = runBlocking {
        val job = enqueue().job
        val claimed = repository.claim(job.id, "rev-1")
        assertNotNull(claimed)
        assertEquals(UploadJobState.RUNNING, claimed!!.state)
        assertEquals(1, claimed.attempts)
    }

    @Test
    fun `a stale worker for old content cannot claim the row`() = runBlocking {
        val job = enqueue().job
        enqueue(revision = "rev-2")
        assertNull(repository.claim(job.id, "rev-1"))
    }

    @Test
    fun `a sent or cancelled row cannot be claimed again`() = runBlocking {
        val job = enqueue().job
        repository.update(job.id, "rev-1") { it.copy(state = UploadJobState.SENT) }
        assertNull(repository.claim(job.id, "rev-1"))

        val other = enqueue(doc = "doc-2").job
        repository.cancel(other.id)
        assertNull(repository.claim(other.id, "rev-1"))
    }

    @Test
    fun `an update from a worker for old content is dropped`() = runBlocking {
        val job = enqueue().job
        enqueue(revision = "rev-2")
        val result = repository.update(job.id, "rev-1") { it.copy(state = UploadJobState.SENT) }
        assertNull(result)
        assertEquals(UploadJobState.QUEUED, repository.byId(job.id)!!.state)
    }

    @Test
    fun `cancel stops a send that has not finished`() = runBlocking {
        val job = enqueue().job
        val cancelled = repository.cancel(job.id)
        assertEquals(UploadJobState.CANCELLED, cancelled!!.state)
    }

    @Test
    fun `cancel leaves a send that already reached its destination as it is`() = runBlocking {
        val job = enqueue().job
        repository.update(job.id, "rev-1") { it.copy(state = UploadJobState.SENT, remoteId = "r") }
        val result = repository.cancel(job.id)
        assertEquals(UploadJobState.SENT, result!!.state)
        assertEquals("r", result.remoteId)
    }

    @Test
    fun `unfinished lists what a restart must start again, and not what is finished`() = runBlocking {
        val waiting = enqueue(doc = "a").job
        val sent = enqueue(doc = "b").job
        val failed = enqueue(doc = "c").job
        repository.update(sent.id, "rev-1") { it.copy(state = UploadJobState.SENT) }
        repository.update(failed.id, "rev-1") { it.copy(state = UploadJobState.FAILED) }

        val unfinished = repository.unfinished()
        assertEquals(listOf(waiting.id), unfinished.map { it.id })
    }

    @Test
    fun `progress is the fraction sent, and unknown while the size is not known`() = runBlocking {
        val job = enqueue().job
        assertNull(repository.byId(job.id)!!.progress)
        repository.update(job.id, "rev-1") { it.copy(bytesDone = 25, bytesTotal = 100) }
        assertEquals(0.25f, repository.byId(job.id)!!.progress!!, 0.0001f)
    }

    @Test
    fun `the inbox flag is kept on the row, so a restart still knows to remove the local copy`() = runBlocking {
        repository.enqueue("doc-1", "folder", "rev-1", "Invoice.pdf", inboxRemove = true)
        assertTrue(repository.find("doc-1", "folder")!!.inboxRemove)
    }

    @Test
    fun `finished rows older than the cut-off are pruned, and recent ones kept`() = runBlocking {
        now = 100
        val old = enqueue(doc = "old").job
        repository.update(old.id, "rev-1") { it.copy(state = UploadJobState.SENT) }
        now = 900
        val recent = enqueue(doc = "recent").job
        repository.update(recent.id, "rev-1") { it.copy(state = UploadJobState.SENT) }
        now = 1_000
        val pruned = repository.pruneFinished(olderThanMillis = 500)
        assertEquals(1, pruned)
        assertNull(repository.byId(old.id))
        assertNotNull(repository.byId(recent.id))
    }

    @Test
    fun `a worker's result after a cancel does not bring the send back`() = runBlocking {
        val job = enqueue().job
        repository.claim(job.id, "rev-1")
        repository.cancel(job.id)
        val written = repository.update(job.id, "rev-1") { it.copy(state = UploadJobState.WAITING) }
        assertNull(written)
        assertEquals(UploadJobState.CANCELLED, repository.byId(job.id)!!.state)
    }

    @Test
    fun `runTest is available for the queue's suspending calls`() = runTest {
        assertEquals("folder", enqueue().job.destinationId)
    }
}
