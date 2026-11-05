// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.core.domain.export.ExportArtifact
import app.openscanner.core.domain.export.ExportFormat
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream

/** Saving into the person's folder writes every file; printing streams the file (M1 1.11-10, 1.11-11). */
class SaveAndPrintTest {
    @get:Rule
    val temp = TemporaryFolder()

    /** A folder on disk standing in for a document provider; it renames a taken name the way a provider does. */
    private class DiskSink(private val folder: File) : FolderSink {
        val created = mutableListOf<Pair<String, String>>()

        override fun create(name: String, mimeType: String): OutputStream? {
            created += name to mimeType
            var target = File(folder, name)
            var n = 1
            while (target.exists()) {
                target =
                    File(folder, "${name.substringBeforeLast('.')} (${n++}).${name.substringAfterLast('.')}")
            }
            return target.outputStream()
        }
    }

    private fun artifact(path: File, format: ExportFormat, name: String) =
        ExportArtifact(path.path, format, format.mimeType, path.length(), name)

    @Test
    fun a_single_file_is_saved_under_its_display_name() {
        val export = temp.newFile("abc123.pdf").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val target = temp.newFolder("saved")
        val sink = DiskSink(target)

        val count = FolderSaver.save(artifact(export, ExportFormat.PDF, "Invoice March.pdf"), sink)

        assertThat(count).isEqualTo(1)
        assertThat(File(target, "Invoice March.pdf").readBytes().toList()).isEqualTo(listOf<Byte>(1, 2, 3))
        assertThat(sink.created.single().second).isEqualTo("application/pdf")
    }

    @Test
    fun every_page_of_a_jpg_export_is_saved_not_just_the_first() {
        val export = temp.newFolder("pages")
        File(export, "trip_001.jpg").writeBytes(byteArrayOf(1))
        File(export, "trip_002.jpg").writeBytes(byteArrayOf(2))
        File(export, "trip_003.jpg").writeBytes(byteArrayOf(3))
        val target = temp.newFolder("saved")
        val sink = DiskSink(target)

        val count = FolderSaver.save(artifact(export, ExportFormat.JPG, "trip"), sink)

        assertThat(count).isEqualTo(3)
        assertThat(target.list()!!.sorted()).containsExactly("trip_001.jpg", "trip_002.jpg", "trip_003.jpg").inOrder()
        assertThat(sink.created.map { it.second }.distinct()).containsExactly("image/jpeg")
    }

    @Test
    fun saving_twice_does_not_overwrite() {
        val export = temp.newFile("x.pdf").apply { writeBytes(byteArrayOf(9)) }
        val target = temp.newFolder("saved")

        FolderSaver.save(artifact(export, ExportFormat.PDF, "Scan.pdf"), DiskSink(target))
        FolderSaver.save(artifact(export, ExportFormat.PDF, "Scan.pdf"), DiskSink(target))

        assertThat(target.list()!!.sorted()).containsExactly("Scan (1).pdf", "Scan.pdf").inOrder()
    }

    @Test
    fun a_folder_that_will_not_give_an_output_is_a_failure_not_a_crash() {
        val export = temp.newFile("x.pdf").apply { writeBytes(byteArrayOf(9)) }
        val sink = object : FolderSink {
            override fun create(name: String, mimeType: String): OutputStream? = null
        }

        assertThat(FolderSaver.save(artifact(export, ExportFormat.PDF, "Scan.pdf"), sink)).isNull()
    }

    @Test
    fun a_file_that_could_not_be_given_its_name_is_a_failed_save_not_a_saved_one() {
        val export = temp.newFile("x.pdf").apply { writeBytes(byteArrayOf(9)) }
        val target = temp.newFolder("saved")
        // The sink writes every file, but the provider refuses the final name: the save must say so, and leave nothing behind.
        val sink = object : FolderSink {
            val written = mutableListOf<File>()

            override fun create(name: String, mimeType: String): OutputStream? {
                val file = File(target, ".$name.partial")
                written += file
                return file.outputStream()
            }

            override fun commit(): Boolean = false

            override fun discardCreated() {
                written.forEach { it.delete() }
            }
        }

        assertThat(FolderSaver.save(artifact(export, ExportFormat.PDF, "Scan.pdf"), sink)).isNull()
        assertThat(target.list().orEmpty()).isEmpty()
    }

    @Test
    fun an_empty_export_directory_is_a_failure() {
        val export = temp.newFolder("empty")

        val sink = DiskSink(temp.newFolder("saved"))

        assertThat(FolderSaver.save(artifact(export, ExportFormat.JPG, "none"), sink)).isNull()
    }

    @Test
    fun printing_copies_the_whole_file_in_blocks() {
        val bytes = ByteArray(300_000) { (it % 251).toByte() }
        val out = ByteArrayOutputStream()

        val finished = PdfPrintCopy.copy(ByteArrayInputStream(bytes), out) { false }

        assertThat(finished).isTrue()
        assertThat(out.toByteArray()).isEqualTo(bytes)
    }

    @Test
    fun a_cancel_stops_the_copy_where_it_is() {
        val bytes = ByteArray(300_000)
        val out = ByteArrayOutputStream()
        var blocks = 0

        val finished = PdfPrintCopy.copy(ByteArrayInputStream(bytes), out) { blocks++ >= 2 }

        assertThat(finished).isFalse()
        assertThat(out.size()).isEqualTo(2 * 64 * 1024)
    }
}
