// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfAttachment
import app.openscanner.engine.pdf.annot.PdfImage
import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream

class AnnotationRecoveryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun recovery() = FileAnnotationRecovery(folder.root)

    @Test
    fun a_kept_copy_reads_back_as_it_was_written_for_the_same_file_version() {
        val recovery = recovery()

        assertThat(recovery.write("doc-1", "1024-100", "<xfdf>one</xfdf>")).isTrue()

        assertThat(recovery.has("doc-1", "1024-100")).isTrue()
        assertThat(recovery.read("doc-1", "1024-100")).isEqualTo("<xfdf>one</xfdf>")
    }

    @Test
    fun a_copy_made_against_another_version_of_the_file_is_not_read_back() {
        val recovery = recovery()
        recovery.write("doc-1", "1024-100", "<xfdf>one</xfdf>")

        assertThat(recovery.has("doc-1", "2048-300")).isFalse()
        assertThat(recovery.read("doc-1", "2048-300")).isNull()
    }

    @Test
    fun the_xfdf_keeps_its_line_breaks() {
        val recovery = recovery()

        recovery.write("doc-1", "v", "line one\nline two\n")

        assertThat(recovery.read("doc-1", "v")).isEqualTo("line one\nline two\n")
    }

    @Test
    fun a_second_write_replaces_the_first_copy() {
        val recovery = recovery()
        recovery.write("doc-1", "v1", "first")

        recovery.write("doc-1", "v2", "second")

        assertThat(recovery.read("doc-1", "v2")).isEqualTo("second")
        assertThat(recovery.read("doc-1", "v1")).isNull()
    }

    @Test
    fun a_write_leaves_only_the_copy_and_no_part_file() {
        recovery().write("doc-1", "v", "text")

        assertThat(folder.root.list()?.toList()).containsExactly("doc-1.kept")
    }

    @Test
    fun the_picture_and_the_recording_kept_with_the_xfdf_come_back_for_the_same_version() {
        val recovery = recovery()
        val parts = KeptParts(
            images = mapOf(3 to PdfImage(byteArrayOf(1, 2, 3), 1.5f)),
            attachments = mapOf(4 to PdfAttachment("voice.m4a", "audio/mp4", byteArrayOf(9, 8, 7))),
        )

        assertThat(recovery.write("doc-1", "v", "<xfdf/>", parts)).isTrue()

        assertThat(recovery.read("doc-1", "v")).isEqualTo("<xfdf/>")
        val back = recovery.readParts("doc-1", "v")
        assertThat(back.images.getValue(3).jpeg).isEqualTo(byteArrayOf(1, 2, 3))
        assertThat(back.images.getValue(3).aspect).isEqualTo(1.5f)
        assertThat(back.attachments.getValue(4).name).isEqualTo("voice.m4a")
        assertThat(back.attachments.getValue(4).mimeType).isEqualTo("audio/mp4")
        assertThat(back.attachments.getValue(4).bytes).isEqualTo(byteArrayOf(9, 8, 7))
    }

    @Test
    fun the_parts_of_another_version_of_the_file_are_not_read_back() {
        val recovery = recovery()
        recovery.write("doc-1", "v1", "<xfdf/>", KeptParts(images = mapOf(3 to PdfImage(byteArrayOf(1), 1f))))

        assertThat(recovery.readParts("doc-1", "v2").images).isEmpty()
    }

    @Test
    fun a_copy_written_without_parts_has_none_and_replaces_one_that_had_them() {
        val recovery = recovery()
        recovery.write("doc-1", "v", "one", KeptParts(images = mapOf(3 to PdfImage(byteArrayOf(1), 1f))))

        recovery.write("doc-1", "v", "two")

        assertThat(recovery.readParts("doc-1", "v").images).isEmpty()
        assertThat(recovery.read("doc-1", "v")).isEqualTo("two")
    }

    @Test
    fun a_part_is_put_back_on_the_annotation_with_its_object_number_and_nothing_else() {
        val picture = PdfImage(byteArrayOf(5), 2f)
        val parts = KeptParts(images = mapOf(7 to picture))
        val stamp = PdfAnnotation(id = 7, page = 0, kind = AnnotationKind.STAMP, rect = PdfRect(0f, 0f, 10f, 10f))
        val other = PdfAnnotation(id = 8, page = 0, kind = AnnotationKind.STAMP, rect = PdfRect(0f, 0f, 10f, 10f))

        val restored = parts.applyTo(listOf(stamp, other))

        assertThat(restored[0].image).isEqualTo(picture)
        assertThat(restored[1].image).isNull()
    }

    @Test
    fun kept_parts_of_annotations_without_an_object_number_are_not_kept() {
        val unnumbered =
            PdfAnnotation(
                id = 0,
                page = 0,
                kind = AnnotationKind.STAMP,
                rect = PdfRect(0f, 0f, 1f, 1f),
                image = PdfImage(byteArrayOf(1), 1f),
            )

        assertThat(KeptParts.of(listOf(unnumbered)).images).isEmpty()
    }

    @Test
    fun a_damaged_copy_is_not_read_back() {
        val recovery = recovery()
        recovery.write("doc-1", "v", "<xfdf/>", KeptParts(images = mapOf(3 to PdfImage(byteArrayOf(1), 1f))))
        val file = File(folder.root, "doc-1.kept")
        file.writeBytes(file.readBytes().copyOf(file.length().toInt() - 2))

        assertThat(recovery.readParts("doc-1", "v").images).isEmpty()
        assertThat(recovery.read("doc-1", "v")).isNull()
    }

    @Test
    fun a_version_that_cannot_be_kept_on_one_line_is_refused_and_writes_nothing() {
        val recovery = recovery()

        assertThat(recovery.write("doc-1", "", "text")).isFalse()
        assertThat(recovery.write("doc-1", "a\nb", "text")).isFalse()
        assertThat(folder.root.list()).isEmpty()
    }

    @Test
    fun a_recording_whose_bytes_cannot_be_read_is_not_kept_and_the_copy_is_still_written() {
        val recovery = recovery()
        val unreadable = PdfAttachment.deferred("voice.m4a", "audio/mp4") { null }
        val parts = KeptParts(
            images = mapOf(3 to PdfImage(byteArrayOf(1), 1f)),
            attachments = mapOf(4 to unreadable),
        )

        assertThat(recovery.write("doc-1", "v", "<xfdf/>", parts)).isTrue()

        assertThat(recovery.read("doc-1", "v")).isEqualTo("<xfdf/>")
        val back = recovery.readParts("doc-1", "v")
        assertThat(back.images.getValue(3).jpeg).isEqualTo(byteArrayOf(1))
        assertThat(back.attachments).isEmpty()
    }

    @Test
    fun a_deferred_recording_is_kept_with_the_bytes_its_accessor_reads() {
        val recovery = recovery()
        var reads = 0
        val deferred = PdfAttachment.deferred("voice.m4a", "audio/mp4") {
            reads++
            byteArrayOf(4, 5, 6)
        }

        assertThat(recovery.write("doc-1", "v", "<xfdf/>", KeptParts(attachments = mapOf(4 to deferred)))).isTrue()

        assertThat(reads).isEqualTo(1)
        assertThat(recovery.readParts("doc-1", "v").attachments.getValue(4).bytes).isEqualTo(byteArrayOf(4, 5, 6))
    }

    @Test
    fun a_kept_recording_with_no_bytes_is_skipped_when_the_copy_is_read_back() {
        val recovery = recovery()
        // A copy with one recording of zero bytes, as an older write could leave it: the copy still reads, without that recording.
        DataOutputStream(BufferedOutputStream(FileOutputStream(File(folder.root, "doc-1.kept")))).use { out ->
            out.writeUTF("v")
            out.writeInt("<xfdf/>".toByteArray(Charsets.UTF_8).size)
            out.write("<xfdf/>".toByteArray(Charsets.UTF_8))
            out.writeInt(0)
            out.writeInt(1)
            out.writeInt(4)
            out.writeUTF("voice.m4a")
            out.writeUTF("audio/mp4")
            out.writeInt(0)
        }

        assertThat(recovery.read("doc-1", "v")).isEqualTo("<xfdf/>")
        assertThat(recovery.readParts("doc-1", "v").attachments).isEmpty()
    }

    @Test
    fun delete_forgets_the_copy() {
        val recovery = recovery()
        recovery.write("doc-1", "v", "text")

        recovery.delete("doc-1")

        assertThat(recovery.has("doc-1", "v")).isFalse()
        assertThat(recovery.read("doc-1", "v")).isNull()
    }

    @Test
    fun a_document_with_no_copy_has_nothing_to_restore() {
        val recovery = recovery()

        assertThat(recovery.has("never-saved", "v")).isFalse()
        assertThat(recovery.read("never-saved", "v")).isNull()
    }

    @Test
    fun an_id_that_is_not_a_plain_file_name_is_refused_and_writes_nothing() {
        val recovery = recovery()

        assertThat(recovery.write("../outside", "v", "text")).isFalse()
        assertThat(recovery.write("", "v", "text")).isFalse()
        assertThat(recovery.has("../outside", "v")).isFalse()
        assertThat(folder.root.list()).isEmpty()
    }

    @Test
    fun the_file_version_changes_when_the_file_is_written_again() {
        val file: File = folder.newFile("document.pdf")
        file.writeBytes(ByteArray(100))
        val before = fileVersionOf(file)

        file.writeBytes(ByteArray(120))

        assertThat(fileVersionOf(file)).isNotEqualTo(before)
    }
}
