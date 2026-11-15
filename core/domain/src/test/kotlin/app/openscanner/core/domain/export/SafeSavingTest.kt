// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import kotlin.time.Instant

/** A write that fails part-way leaves no partial export (M1 1.11-08, FR-PDF-008). */
class SafeSavingTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val document = Document(
        id = DocumentId("d1"),
        title = "Trip",
        createdAt = Instant.fromEpochMilliseconds(0),
        updatedAt = Instant.fromEpochMilliseconds(0),
    )

    private fun pages(count: Int) = (0 until count).map { ExportPage(it, byteArrayOf(it.toByte(), 1, 2), 10, 10) }

    private fun exporter(failOn: Int? = null): JpegExporter {
        var written = 0
        return JpegExporter(
            TestDispatchers(eager = true),
            writeFile = { file, bytes ->
                if (written++ == failOn) throw IOException("the process was killed here")
                file.writeBytes(bytes)
            },
        )
    }

    @Test
    fun a_complete_export_is_one_directory_with_every_page_and_nothing_beside_it() = runTest {
        val destination = File(temp.newFolder(), "trip.d")

        val artifact = exporter().export(document, pages(3), ExportSpec(ExportFormat.JPG), destination.path)

        assertThat(destination.list()!!.size).isEqualTo(3)
        assertThat(artifact.sizeBytes).isEqualTo(9)
        assertThat(destination.parentFile!!.list()!!.toList()).containsExactly("trip.d")
    }

    @Test
    fun a_write_killed_midway_leaves_no_directory_and_no_temporary() = runTest {
        val destination = File(temp.newFolder(), "trip.d")

        assertThrows(IOException::class.java) {
            kotlinx.coroutines.runBlocking {
                exporter(failOn = 1).export(document, pages(3), ExportSpec(ExportFormat.JPG), destination.path)
            }
        }

        assertThat(destination.exists()).isFalse()
        assertThat(destination.parentFile!!.list()!!.toList()).isEmpty()
    }

    @Test
    fun a_write_killed_midway_leaves_the_previous_export_untouched() = runTest {
        val destination = File(temp.newFolder(), "trip.d")
        exporter().export(document, pages(2), ExportSpec(ExportFormat.JPG), destination.path)
        val before = destination.list()!!.sorted()

        assertThrows(IOException::class.java) {
            kotlinx.coroutines.runBlocking {
                exporter(failOn = 2).export(document, pages(4), ExportSpec(ExportFormat.JPG), destination.path)
            }
        }

        assertThat(destination.list()!!.sorted()).isEqualTo(before)
        assertThat(destination.parentFile!!.list()!!.toList()).containsExactly("trip.d")
    }

    @Test
    fun a_newer_export_replaces_the_older_one_whole() = runTest {
        val destination = File(temp.newFolder(), "trip.d")
        exporter().export(document, pages(2), ExportSpec(ExportFormat.JPG), destination.path)

        exporter().export(document, pages(4), ExportSpec(ExportFormat.JPG), destination.path)

        assertThat(destination.list()!!.size).isEqualTo(4)
        assertThat(destination.parentFile!!.list()!!.toList()).containsExactly("trip.d")
    }

    @Test
    fun the_sweep_removes_what_a_dead_process_left_and_spares_what_is_being_written() {
        val folder = temp.newFolder()
        val stale = File(folder, "old.d.tmp").apply { mkdirs() }.also { it.setLastModified(1_000L) }
        val staleFile = File(folder, "old.pdf.tmp").apply { writeBytes(byteArrayOf(1)) }
        staleFile.setLastModified(1_000L)
        val inFlight = File(folder, "now.pdf.tmp").apply { writeBytes(byteArrayOf(1)) }
        val kept = File(folder, "done.pdf").apply { writeBytes(byteArrayOf(1)) }.also { it.setLastModified(1_000L) }

        AtomicDirectory.sweep(folder, minimumAgeMs = 60_000L, now = System.currentTimeMillis())

        assertThat(stale.exists()).isFalse()
        assertThat(staleFile.exists()).isFalse()
        assertThat(inFlight.exists()).isTrue()
        assertThat(kept.exists()).isTrue()
    }
}
