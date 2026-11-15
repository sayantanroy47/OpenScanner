// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.importing

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataOutputStream
import java.io.File

/** A large import's file list travels in a manifest: the staged files' hashes (A9-D01) go with it, and an older manifest still reads. */
class ImportManifestTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun the_hashes_travel_with_the_file_list() {
        val manifest = folder.newFile("request.manifest")
        val request = ImportRequest(
            files = listOf(
                StagedFile(File(folder.root, "a.pdf"), "a.pdf", sha256 = "aa11"),
                StagedFile(File(folder.root, "b.jpg"), "b.jpg", sha256 = null),
            ),
            unreadable = listOf("gone.pdf"),
        )

        ImportManifest.write(manifest, request)
        val read = ImportManifest.read(manifest)!!

        assertThat(read.names).asList().containsExactly("a.pdf", "b.jpg").inOrder()
        assertThat(read.unreadable).containsExactly("gone.pdf")
        assertThat(read.hashes!!).asList().containsExactly("aa11", "").inOrder()
        // Kept for a run the system stops and runs again (R02-011): the worker deletes it once the import is over.
        assertThat(manifest.exists()).isTrue()
        assertThat(ImportManifest.read(manifest)!!.names).asList().containsExactly("a.pdf", "b.jpg").inOrder()
    }

    @Test
    fun a_manifest_written_before_hashes_reads_with_none() {
        val manifest = folder.newFile("old.manifest")
        DataOutputStream(manifest.outputStream()).use { output ->
            output.writeInt(1)
            output.writeUTF(File(folder.root, "a.pdf").absolutePath)
            output.writeUTF("a.pdf")
            output.writeInt(0)
        }

        val read = ImportManifest.read(manifest)!!

        assertThat(read.names).asList().containsExactly("a.pdf")
        assertThat(read.hashes).isNull()
    }
}
