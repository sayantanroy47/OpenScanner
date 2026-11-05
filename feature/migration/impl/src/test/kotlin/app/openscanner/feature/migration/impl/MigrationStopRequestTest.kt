// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MigrationStopRequestTest {
    @get:Rule
    val temp = TemporaryFolder()

    /** A job with a manifest on the phone, as a queued or running import has. The store reads only that the file exists here. */
    private fun jobWithManifest(store: MigrationStore, jobId: String) {
        File(store.jobDir(jobId), "manifest.json").apply { parentFile.mkdirs() }.writeText("{}")
    }

    @Test
    fun `a stop asked for a running import is seen by the import until it is cleared`() {
        val store = MigrationStore(temp.root)
        jobWithManifest(store, "job-a")

        store.requestStop("job-a")
        assertThat(store.stopRequested("job-a")).isTrue()

        store.clearStopRequest("job-a")
        assertThat(store.stopRequested("job-a")).isFalse()
    }

    @Test
    fun `a stop for a job with no manifest is not recorded, because the job has finished or gone`() {
        val store = MigrationStore(temp.root)

        store.requestStop("job-gone")

        assertThat(store.stopRequested("job-gone")).isFalse()
        assertThat(store.jobDir("job-gone").exists()).isFalse()
    }

    @Test
    fun `a stop is kept with the job's manifest, so discarding the job removes it too`() {
        val store = MigrationStore(temp.root)
        jobWithManifest(store, "job-b")
        store.requestStop("job-b")

        store.delete("job-b")

        assertThat(store.stopRequested("job-b")).isFalse()
    }
}
