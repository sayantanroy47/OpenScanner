// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MigrationStoreSweepTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val now = System.currentTimeMillis()
    private val longAgo = now - 2 * MigrationStore.STALE_MILLIS

    @Test
    fun `an abandoned scan that nothing touched for an hour is swept`() {
        val job = File(temp.root, "job-abandoned").apply { mkdirs() }
        File(job, "source/docs").mkdirs()
        job.walkTopDown().forEach { it.setLastModified(longAgo) }

        MigrationStore(temp.root).sweepStale(now)

        assertThat(job.exists()).isFalse()
    }

    @Test
    fun `a scan still being extracted is kept when its folder is old but its files were written lately`() {
        val job = File(temp.root, "job-extracting").apply { mkdirs() }
        val docs = File(job, "source/docs").apply { mkdirs() }
        File(docs, "scan.pdf").writeText("still arriving")
        // The folders keep their old times, as they do when only files inside them are written.
        job.setLastModified(longAgo)
        File(job, "source").setLastModified(longAgo)
        docs.setLastModified(longAgo)

        MigrationStore(temp.root).sweepStale(now)

        assertThat(job.exists()).isTrue()
        assertThat(File(docs, "scan.pdf").exists()).isTrue()
    }

    @Test
    fun `a job with a manifest is never swept, however old`() {
        val job = File(temp.root, "job-queued").apply { mkdirs() }
        File(job, "manifest.json").writeText("{}")
        job.walkTopDown().forEach { it.setLastModified(longAgo) }

        MigrationStore(temp.root).sweepStale(now)

        assertThat(job.exists()).isTrue()
    }
}
