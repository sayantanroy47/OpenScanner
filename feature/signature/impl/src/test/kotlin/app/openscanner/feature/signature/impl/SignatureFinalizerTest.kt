// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.impl

import app.openscanner.core.data.signature.SignaturePlacementRecord
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.PdfImageOverlay
import app.openscanner.engine.pdf.PdfOverlay
import app.openscanner.engine.pdf.PdfOverlayWriter
import app.openscanner.engine.pdf.PdfTextOverlay
import app.openscanner.engine.pdf.PdfWriteException
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.File
import java.io.IOException

class SignatureFinalizerTest {
    private val doc = DocumentId("doc-1")
    private val file = File("doc-1.pdf")

    private class FakePlacements(
        var rows: List<SignaturePlacementRecord> = emptyList(),
        val pictures: MutableMap<String, ByteArray> = mutableMapOf(),
    ) : SignaturePlacementStore {
        var cleared = 0
        val pictureReads = mutableListOf<String>()

        override suspend fun placements(documentId: DocumentId): List<SignaturePlacementRecord> = rows

        override suspend fun picture(assetId: String): ByteArray? {
            pictureReads += assetId
            return pictures[assetId]
        }

        override suspend fun clear(documentId: DocumentId) {
            cleared++
            rows = emptyList()
        }
    }

    private class FakeFiles(
        var file: File? = File("doc-1.pdf"),
        var snapshotOk: Boolean = true,
        var writtenFailure: Throwable? = null,
    ) : DocumentFiles {
        val snapshots = mutableListOf<String>()
        val writtenCovers = mutableListOf<ByteArray?>()
        var writtenCount = 0

        override suspend fun pdfFile(documentId: DocumentId): File? = file

        override suspend fun snapshot(documentId: DocumentId, reason: String): Boolean {
            snapshots += reason
            return snapshotOk
        }

        override suspend fun written(documentId: DocumentId, cover: ByteArray?) {
            writtenCount++
            writtenCovers += cover
            writtenFailure?.let { throw it }
        }
    }

    private class FakeWriter(var failure: Throwable? = null) : PdfOverlayWriter {
        val calls = mutableListOf<Pair<File, List<PdfOverlay>>>()

        override suspend fun apply(source: File, overlays: List<PdfOverlay>) {
            calls += source to overlays
            failure?.let { throw it }
        }
    }

    /** Records each recolour it is asked for and returns the picture with a marker byte, so a test can see the recolour happened. */
    private class FakeRecolourer(var broken: Boolean = false) : PictureRecolourer {
        val requests = mutableListOf<Int>()

        override fun recolour(png: ByteArray, rgb: Int): ByteArray? {
            requests += rgb
            return if (broken) null else byteArrayOf(0x7F) + png
        }
    }

    private class FakeCovers(var cover: ByteArray? = byteArrayOf(9, 9), var failure: Throwable? = null) : PdfCoverRenderer {
        var asked = 0

        override suspend fun firstPage(file: File): ByteArray? {
            asked++
            failure?.let { throw it }
            return cover
        }
    }

    private fun finalizer(
        placements: SignaturePlacementStore,
        files: DocumentFiles,
        writer: PdfOverlayWriter,
        recolourer: PictureRecolourer = FakeRecolourer(),
        covers: PdfCoverRenderer = FakeCovers(),
    ) = SignatureFinalizer(placements, files, writer, recolourer, covers)

    private fun row(
        id: String,
        asset: String? = "a1",
        page: Int = 0,
        colour: Int? = null,
        stamp: String? = null,
    ) = SignaturePlacementRecord(
        id = id,
        documentId = doc.value,
        pageIndex = page,
        centreX = 300f,
        centreY = 400f,
        widthPt = 100f,
        heightPt = 50f,
        rotationDegrees = 0f,
        assetId = asset,
        colourRgb = colour,
        stampText = stamp,
    )

    @Test
    fun nothing_placed_means_nothing_is_written_and_no_version_is_kept() = runTest {
        val placements = FakePlacements()
        val files = FakeFiles()
        val writer = FakeWriter()
        val outcome = finalizer(placements, files, writer).finalize(doc)
        assertThat(outcome).isEqualTo(FinalizeOutcome.NothingPlaced)
        assertThat(writer.calls).isEmpty()
        assertThat(files.snapshots).isEmpty()
    }

    @Test
    fun a_document_without_a_file_is_reported_and_left_alone() = runTest {
        val placements = FakePlacements(rows = listOf(row("p1")), pictures = mutableMapOf("a1" to byteArrayOf(1)))
        val files = FakeFiles(file = null)
        val writer = FakeWriter()
        val outcome = finalizer(placements, files, writer).finalize(doc)
        assertThat(outcome).isEqualTo(FinalizeOutcome.DocumentMissing)
        assertThat(writer.calls).isEmpty()
        assertThat(placements.cleared).isEqualTo(0)
    }

    @Test
    fun a_version_is_kept_before_the_file_changes() = runTest {
        val placements = FakePlacements(rows = listOf(row("p1")), pictures = mutableMapOf("a1" to byteArrayOf(1)))
        val files = FakeFiles()
        val writer = FakeWriter()
        val outcome = finalizer(placements, files, writer).finalize(doc)
        assertThat(outcome).isEqualTo(FinalizeOutcome.Written(1))
        assertThat(files.snapshots).containsExactly(SignatureFinalizer.SNAPSHOT_REASON)
        assertThat(writer.calls).hasSize(1)
    }

    @Test
    fun a_failed_version_stops_the_write_and_keeps_the_placements() = runTest {
        val placements = FakePlacements(rows = listOf(row("p1")), pictures = mutableMapOf("a1" to byteArrayOf(1)))
        val files = FakeFiles(snapshotOk = false)
        val writer = FakeWriter()
        val outcome = finalizer(placements, files, writer).finalize(doc)
        assertThat(outcome).isEqualTo(FinalizeOutcome.SnapshotFailed)
        assertThat(writer.calls).isEmpty()
        assertThat(placements.cleared).isEqualTo(0)
        assertThat(placements.rows).hasSize(1)
    }

    @Test
    fun the_writer_gets_one_overlay_per_placement_with_its_picture() = runTest {
        val placements = FakePlacements(
            rows = listOf(row("p1", asset = "a1", page = 0), row("p2", asset = "a2", page = 3)),
            pictures = mutableMapOf("a1" to byteArrayOf(1), "a2" to byteArrayOf(2, 2)),
        )
        val files = FakeFiles()
        val writer = FakeWriter()
        val outcome = finalizer(placements, files, writer).finalize(doc)
        assertThat(outcome).isEqualTo(FinalizeOutcome.Written(2))
        val (source, overlays) = writer.calls.single()
        assertThat(source).isEqualTo(file)
        assertThat(overlays.map { it.pageIndex }).containsExactly(0, 3).inOrder()
        assertThat(overlays.map { (it as PdfImageOverlay).png.size }).containsExactly(1, 2).inOrder()
        assertThat(placements.pictureReads).containsExactly("a1", "a2").inOrder()
    }

    @Test
    fun each_picture_is_read_once_even_when_it_is_placed_twice() = runTest {
        val placements = FakePlacements(
            rows = listOf(row("p1", asset = "a1", page = 0), row("p2", asset = "a1", page = 1)),
            pictures = mutableMapOf("a1" to byteArrayOf(1)),
        )
        finalizer(placements, FakeFiles(), FakeWriter()).finalize(doc)
        assertThat(placements.pictureReads).containsExactly("a1")
    }

    @Test
    fun a_removed_picture_fails_before_anything_is_touched() = runTest {
        val placements = FakePlacements(rows = listOf(row("p1", asset = "gone")))
        val files = FakeFiles()
        val writer = FakeWriter()
        val outcome = finalizer(placements, files, writer).finalize(doc)
        assertThat(outcome).isInstanceOf(FinalizeOutcome.Failed::class.java)
        assertThat(files.snapshots).isEmpty()
        assertThat(writer.calls).isEmpty()
        assertThat(placements.cleared).isEqualTo(0)
    }

    @Test
    fun a_write_that_fails_keeps_the_placements_for_another_try() = runTest {
        val placements = FakePlacements(rows = listOf(row("p1")), pictures = mutableMapOf("a1" to byteArrayOf(1)))
        val writer = FakeWriter(failure = PdfWriteException("disk full"))
        val outcome = finalizer(placements, FakeFiles(), writer).finalize(doc)
        assertThat(outcome).isEqualTo(FinalizeOutcome.Failed("disk full"))
        assertThat(placements.cleared).isEqualTo(0)
        assertThat(placements.rows).hasSize(1)
    }

    @Test
    fun a_successful_write_clears_the_pending_placements() = runTest {
        val placements = FakePlacements(rows = listOf(row("p1"), row("p2")), pictures = mutableMapOf("a1" to byteArrayOf(1)))
        val outcome = finalizer(placements, FakeFiles(), FakeWriter()).finalize(doc)
        assertThat(outcome).isEqualTo(FinalizeOutcome.Written(2))
        assertThat(placements.cleared).isEqualTo(1)
        assertThat(placements.rows).isEmpty()
    }

    @Test
    fun a_coloured_picture_is_recoloured_before_it_is_written() = runTest {
        val placements = FakePlacements(
            rows = listOf(row("p1", colour = 0x1F4FBF)),
            pictures = mutableMapOf("a1" to byteArrayOf(1, 2)),
        )
        val recolourer = FakeRecolourer()
        val writer = FakeWriter()
        finalizer(placements, FakeFiles(), writer, recolourer = recolourer).finalize(doc)
        assertThat(recolourer.requests).containsExactly(0x1F4FBF)
        val overlay = writer.calls.single().second.single() as PdfImageOverlay
        assertThat(overlay.png.toList()).containsExactly(0x7F.toByte(), 1.toByte(), 2.toByte()).inOrder()
    }

    @Test
    fun a_picture_with_no_chosen_colour_keeps_the_colour_it_was_made_in() = runTest {
        val placements = FakePlacements(rows = listOf(row("p1", colour = null)), pictures = mutableMapOf("a1" to byteArrayOf(5)))
        val recolourer = FakeRecolourer()
        val writer = FakeWriter()
        finalizer(placements, FakeFiles(), writer, recolourer = recolourer).finalize(doc)
        assertThat(recolourer.requests).isEmpty()
        val overlay = writer.calls.single().second.single() as PdfImageOverlay
        assertThat(overlay.png.toList()).containsExactly(5.toByte()).inOrder()
    }

    @Test
    fun a_picture_that_cannot_be_recoloured_fails_and_writes_nothing() = runTest {
        val placements = FakePlacements(rows = listOf(row("p1", colour = 0xB3261E)), pictures = mutableMapOf("a1" to byteArrayOf(1)))
        val files = FakeFiles()
        val writer = FakeWriter()
        val outcome = finalizer(placements, files, writer, recolourer = FakeRecolourer(broken = true)).finalize(doc)
        assertThat(outcome).isInstanceOf(FinalizeOutcome.Failed::class.java)
        assertThat(files.snapshots).isEmpty()
        assertThat(writer.calls).isEmpty()
        assertThat(placements.cleared).isEqualTo(0)
    }

    @Test
    fun a_date_stamp_is_written_as_text_in_its_colour_and_needs_no_picture() = runTest {
        val placements = FakePlacements(rows = listOf(row("s1", asset = null, stamp = "17 Oct 2026", colour = 0xB3261E)))
        val writer = FakeWriter()
        val outcome = finalizer(placements, FakeFiles(), writer).finalize(doc)
        assertThat(outcome).isEqualTo(FinalizeOutcome.Written(1))
        assertThat(placements.pictureReads).isEmpty()
        val overlay = writer.calls.single().second.single()
        assertThat(overlay).isInstanceOf(PdfTextOverlay::class.java)
        val text = overlay as PdfTextOverlay
        assertThat(text.text).isEqualTo("17 Oct 2026")
        assertThat(text.rgb).isEqualTo(0xB3261E)
    }

    @Test
    fun a_stamp_without_a_chosen_colour_is_written_in_black() = runTest {
        val placements = FakePlacements(rows = listOf(row("s1", asset = null, stamp = "2026-10-17")))
        val writer = FakeWriter()
        finalizer(placements, FakeFiles(), writer).finalize(doc)
        assertThat((writer.calls.single().second.single() as PdfTextOverlay).rgb).isEqualTo(0)
    }

    @Test
    fun after_a_write_the_cover_is_renewed_and_the_viewer_is_told() = runTest {
        val placements = FakePlacements(rows = listOf(row("p1")), pictures = mutableMapOf("a1" to byteArrayOf(1)))
        val files = FakeFiles()
        val covers = FakeCovers(cover = byteArrayOf(4, 5))
        finalizer(placements, files, FakeWriter(), covers = covers).finalize(doc)
        assertThat(covers.asked).isEqualTo(1)
        assertThat(files.writtenCount).isEqualTo(1)
        assertThat(files.writtenCovers.single()!!.toList()).containsExactly(4.toByte(), 5.toByte()).inOrder()
    }

    @Test
    fun a_cover_that_cannot_be_drawn_does_not_undo_the_write() = runTest {
        val placements = FakePlacements(rows = listOf(row("p1")), pictures = mutableMapOf("a1" to byteArrayOf(1)))
        val files = FakeFiles()
        val covers = FakeCovers(failure = IllegalStateException("no page"))
        val outcome = finalizer(placements, files, FakeWriter(), covers = covers).finalize(doc)
        assertThat(outcome).isEqualTo(FinalizeOutcome.Written(1))
        assertThat(placements.cleared).isEqualTo(1)
        assertThat(files.writtenCovers.single()).isNull()
    }

    @Test
    fun a_stamp_the_writer_cannot_set_fails_before_anything_is_touched() = runTest {
        // Helvetica in a standard font takes printable ASCII only; a stamp with other text is refused by the overlay itself.
        val placements = FakePlacements(rows = listOf(row("s1", asset = null, stamp = "17 Okt. 2026 ä")))
        val files = FakeFiles()
        val writer = FakeWriter()
        val outcome = finalizer(placements, files, writer).finalize(doc)
        assertThat(outcome).isInstanceOf(FinalizeOutcome.Failed::class.java)
        assertThat(files.snapshots).isEmpty()
        assertThat(writer.calls).isEmpty()
        assertThat(placements.cleared).isEqualTo(0)
    }

    @Test
    fun a_disk_failure_in_the_write_is_a_failure_and_keeps_the_placements() = runTest {
        val placements = FakePlacements(rows = listOf(row("p1")), pictures = mutableMapOf("a1" to byteArrayOf(1)))
        val files = FakeFiles()
        val writer = FakeWriter(failure = IOException("no space left"))
        val outcome = finalizer(placements, files, writer).finalize(doc)
        assertThat(outcome).isEqualTo(FinalizeOutcome.Failed("no space left"))
        assertThat(placements.cleared).isEqualTo(0)
        assertThat(files.writtenCount).isEqualTo(0)
    }

    @Test
    fun a_library_refresh_that_fails_after_the_write_still_reports_the_write() = runTest {
        // The signatures are in the file and the placements are cleared: a failure now must not ask the person to write again.
        val placements = FakePlacements(rows = listOf(row("p1")), pictures = mutableMapOf("a1" to byteArrayOf(1)))
        val files = FakeFiles(writtenFailure = IllegalStateException("database closed"))
        val outcome = finalizer(placements, files, FakeWriter()).finalize(doc)
        assertThat(outcome).isEqualTo(FinalizeOutcome.Written(1))
        assertThat(placements.cleared).isEqualTo(1)
    }

    @Test
    fun a_failed_write_neither_renews_the_cover_nor_tells_the_viewer() = runTest {
        val placements = FakePlacements(rows = listOf(row("p1")), pictures = mutableMapOf("a1" to byteArrayOf(1)))
        val files = FakeFiles()
        val covers = FakeCovers()
        finalizer(placements, files, FakeWriter(failure = PdfWriteException("nope")), covers = covers).finalize(doc)
        assertThat(covers.asked).isEqualTo(0)
        assertThat(files.writtenCount).isEqualTo(0)
    }
}
