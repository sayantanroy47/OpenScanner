// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.versions

import android.annotation.SuppressLint
import android.content.Context
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import app.openscanner.core.data.versions.DocumentVersions
import app.openscanner.core.data.versions.RetentionPolicy
import app.openscanner.core.data.versions.StoredVersion
import app.openscanner.core.data.versions.VersionFiles
import app.openscanner.core.data.versions.VersionRecord
import app.openscanner.core.data.versions.VersionStore
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The daily version sweep (FR-LIB-012): how it is scheduled, and what a run does to the versions the policy no longer keeps.
 *
 * The store and the files are in-memory fakes at the seams [DocumentVersions] already has, so the sweep itself is the real code.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
class VersionSweepWorkerTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val now = TimeUnit.DAYS.toMillis(200)
    private val store = MemoryVersionStore()
    private val files = RecordingVersionFiles()
    private val versions = DocumentVersions(store, files, now = { now })

    private fun run(retention: suspend () -> RetentionPolicy, attempt: Int = 0): ListenableWorker.Result {
        val factory = object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                workerParameters: WorkerParameters,
            ): ListenableWorker = VersionSweepWorker(appContext, workerParameters, versions, retention)
        }
        val worker = TestListenableWorkerBuilder.from(context, VersionSweepWorker::class.java)
            .setWorkerFactory(factory)
            .setRunAttemptCount(attempt)
            .build()
        return worker.startWork().get()
    }

    /** Four versions of one document, one a day: the oldest is three days before [now], the newest is [now]. */
    private fun seedFourVersions(documentId: String = "doc") = runBlocking {
        (1..4).forEach { day ->
            store.insert(
                VersionRecord(
                    id = "$documentId-v$day",
                    documentId = documentId,
                    tool = "edit-pages",
                    createdAt = now - TimeUnit.DAYS.toMillis((4 - day).toLong()),
                    sizeBytes = 100L,
                ),
                path = "/versions/$documentId-v$day.pdf",
            )
        }
    }

    private fun idsOf(documentId: String): List<String> = runBlocking { store.list(documentId).map { it.id } }

    // WorkSpec is internal to WorkManager; the test reads the request's own schedule and constraints, which is what it checks.
    @SuppressLint("RestrictedApi")
    @Test
    fun `the daily request runs once a day, when the battery is not low, and not only when the phone is idle`() {
        val request = VersionSweepWorker.periodicRequest()

        assertThat(request.workSpec.intervalDuration).isEqualTo(TimeUnit.DAYS.toMillis(1))
        assertThat(request.workSpec.constraints.requiresDeviceIdle()).isFalse()
        assertThat(request.workSpec.constraints.requiresBatteryNotLow()).isTrue()
    }

    // WorkSpec is internal to WorkManager; the test reads the request's worker class name, which is what it checks.
    @SuppressLint("RestrictedApi")
    @Test
    fun `the request names this worker, so the registry builds the sweep and not some other job`() {
        val request = VersionSweepWorker.periodicRequest()

        assertThat(request.workSpec.workerClassName).isEqualTo(VersionSweepWorker::class.java.name)
    }

    @Test
    fun `a sweep removes the versions the policy no longer keeps and succeeds`() {
        seedFourVersions()

        val result = run(retention = { RetentionPolicy(keepLast = 2) })

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        assertThat(idsOf("doc")).containsExactly("doc-v3", "doc-v4").inOrder()
        assertThat(files.removed).containsExactly("/versions/doc-v1.pdf", "/versions/doc-v2.pdf").inOrder()
    }

    @Test
    fun `a sweep with nothing to remove succeeds and touches no file`() {
        seedFourVersions()

        val result = run(retention = { RetentionPolicy(keepLast = 50) })

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        assertThat(idsOf("doc")).hasSize(4)
        assertThat(files.removed).isEmpty()
    }

    @Test
    fun `an age limit removes an old version even when the count would keep it`() {
        runBlocking {
            store.insert(
                VersionRecord("fresh", "doc", "edit-pages", now - TimeUnit.DAYS.toMillis(2), 10L),
                path = "/versions/fresh.pdf",
            )
            store.insert(
                VersionRecord("stale", "doc", "edit-pages", now - TimeUnit.DAYS.toMillis(45), 10L),
                path = "/versions/stale.pdf",
            )
        }

        val result = run(retention = { RetentionPolicy(keepLast = 50, maxAgeDays = 30) })

        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        assertThat(idsOf("doc")).containsExactly("fresh")
    }

    @Test
    fun `a sweep that fails is retried while attempts remain`() {
        seedFourVersions()

        val result = run(retention = { throw IllegalStateException("store locked") }, attempt = 0)

        assertThat(result).isEqualTo(ListenableWorker.Result.retry())
        assertThat(idsOf("doc")).hasSize(4)
    }

    @Test
    fun `a sweep that keeps failing gives up on the third attempt rather than retrying forever`() {
        seedFourVersions()

        val result = run(retention = { throw IllegalStateException("store locked") }, attempt = 3)

        assertThat(result).isEqualTo(ListenableWorker.Result.failure())
    }

    /** In-memory version rows: the seam [DocumentVersions] reads and writes through. */
    private class MemoryVersionStore : VersionStore {
        private val rows = linkedMapOf<String, StoredVersion>()

        override suspend fun list(documentId: String): List<VersionRecord> =
            rows.values.map { it.record }.filter { it.documentId == documentId }

        override suspend fun get(versionId: String): StoredVersion? = rows[versionId]

        override suspend fun insert(version: VersionRecord, path: String) {
            rows[version.id] = StoredVersion(version, path)
        }

        override suspend fun delete(versionId: String) {
            rows.remove(versionId)
        }

        override suspend fun documentIds(): List<String> = rows.values.map { it.record.documentId }.distinct()
    }

    /** Records the version files a sweep removes. A sweep writes no file, so the other operations are never reached. */
    private class RecordingVersionFiles : VersionFiles {
        val removed = mutableListOf<String>()

        override suspend fun remove(path: String) {
            removed += path
        }

        override fun versionFile(documentId: String, versionId: String, kind: String): File = unused()
        override fun currentFile(documentId: String): File? = unused()
        override fun workFile(documentId: String): File = unused()
        override suspend fun copy(documentId: String, target: File): Boolean = unused()
        override suspend fun adopt(documentId: String, source: File, pageCount: Int): Boolean = unused()
        override suspend fun currentManifest(documentId: String): String? = unused()
        override suspend fun applyManifest(documentId: String, manifest: String): Boolean = unused()
        override suspend fun writeText(target: File, text: String): Boolean = unused()
        override suspend fun readText(file: File): String? = unused()

        private fun unused(): Nothing = error("the version sweep does not use this file operation")
    }
}
