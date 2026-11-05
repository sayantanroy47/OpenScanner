// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** A file is written whole or not at all, and a failed write leaves neither a partial file nor a scratch file (A14-012). */
class AtomicFileTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun a_written_file_holds_the_bytes_given_and_nothing_else_is_left_beside_it() = runTest {
        val target = File(temp.newFolder(), "trip.txt")

        AtomicFile.writeBytes(target, "hello".toByteArray())

        assertThat(target.readText()).isEqualTo("hello")
        assertThat(target.parentFile!!.list()!!.toList()).containsExactly("trip.txt")
    }

    @Test
    fun a_write_that_fails_part_way_keeps_the_old_file_and_removes_its_scratch_file() = runTest {
        val folder = temp.newFolder()
        val target = File(folder, "trip.txt").apply { writeText("old") }

        val failure = runCatching {
            AtomicFile.write(target) { scratch ->
                scratch.writeText("partial")
                throw IOException("the disk is full")
            }
        }.exceptionOrNull()

        assertThat(failure).isInstanceOf(IOException::class.java)
        assertThat(target.readText()).isEqualTo("old")
        assertThat(folder.list()!!.toList()).containsExactly("trip.txt")
    }

    @Test
    fun a_write_over_an_existing_file_replaces_it_whole() = runTest {
        val target = File(temp.newFolder(), "trip.txt").apply { writeText("a much longer earlier version") }

        AtomicFile.write(target) { scratch -> scratch.writeText("new") }

        assertThat(target.readText()).isEqualTo("new")
    }
}
