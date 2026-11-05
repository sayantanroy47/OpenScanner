// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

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

        assertThat(folder.root.list()?.toList()).containsExactly("doc-1.xfdf")
    }

    @Test
    fun a_version_that_cannot_be_kept_on_one_line_is_refused_and_writes_nothing() {
        val recovery = recovery()

        assertThat(recovery.write("doc-1", "", "text")).isFalse()
        assertThat(recovery.write("doc-1", "a\nb", "text")).isFalse()
        assertThat(folder.root.list()).isEmpty()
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
