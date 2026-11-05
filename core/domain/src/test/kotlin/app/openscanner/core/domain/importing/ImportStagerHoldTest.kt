// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.importing

import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * The share target keeps a staged batch for the import screen when some of it is already in the library (X7-012): the batch reads
 * back whole, an id from an intent cannot reach outside the staging folder, and releasing it lets the folder go with its files.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
class ImportStagerHoldTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun stager(root: File) = ImportStager(
        resolver = RuntimeEnvironment.getApplication().contentResolver,
        root = root,
        dispatchers = TestDispatchers(eager = true),
    )

    /** A batch folder as [ImportStager.stageAll] makes one: its marker and the copies. */
    private fun batchIn(root: File, id: String, vararg names: String): StagedBatch {
        val batch = File(root, id).apply { mkdirs() }
        File(batch, ImportStager.BATCH_MARKER).createNewFile()
        val files = names.mapIndexed { index, name ->
            val file = File(batch, "00$index-$name").apply { writeText(name) }
            StagedFile(file, name, sha256 = "hash$index")
        }
        return StagedBatch(files, unreadable = listOf("lost.pdf"), noSpace = false)
    }

    @Test
    fun a_kept_batch_reads_back_with_its_names_hashes_and_sender() = runTest {
        val root = folder.newFolder("staging")
        val stager = stager(root)
        val batch = batchIn(root, "123", "a.pdf", "b.jpg")

        val id = stager.hold(batch, sourceApp = "Files")!!
        val held = stager.held(id)!!

        assertThat(id).isEqualTo("123")
        assertThat(held.sourceApp).isEqualTo("Files")
        assertThat(held.batch.files.map { it.displayName }).containsExactly("a.pdf", "b.jpg").inOrder()
        assertThat(held.batch.files.map { it.sha256 }).containsExactly("hash0", "hash1").inOrder()
        assertThat(held.batch.files.map { it.file }).isEqualTo(batch.files.map { it.file })
        assertThat(held.batch.unreadable).containsExactly("lost.pdf")
    }

    @Test
    fun an_id_that_is_not_a_batch_folder_finds_nothing() = runTest {
        val root = folder.newFolder("staging")
        val stager = stager(root)
        stager.hold(batchIn(root, "123", "a.pdf"), sourceApp = null)

        assertThat(stager.held("../123")).isNull()
        assertThat(stager.held("")).isNull()
        assertThat(stager.held("999")).isNull()
    }

    @Test
    fun a_released_batch_is_gone_and_its_folder_goes_with_its_last_file() = runTest {
        val root = folder.newFolder("staging")
        val stager = stager(root)
        val batch = batchIn(root, "123", "a.pdf")
        val id = stager.hold(batch, sourceApp = null)!!

        stager.release(id)
        ImportStager.discard(batch.files)

        assertThat(stager.held(id)).isNull()
        assertThat(File(root, id).exists()).isFalse()
    }
}
