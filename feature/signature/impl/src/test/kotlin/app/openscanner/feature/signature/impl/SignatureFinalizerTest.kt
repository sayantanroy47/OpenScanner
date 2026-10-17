// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.impl

import app.openscanner.core.data.signature.SignaturePlacementRecord
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.PdfImageOverlay
import app.openscanner.engine.pdf.PdfOverlayWriter
import app.openscanner.engine.pdf.PdfWriteException
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.File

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
    ) : DocumentFiles {
        val snapshots = mutableListOf<String>()

        override suspend fun pdfFile(documentId: DocumentId): File? = file

        override suspend fun snapshot(documentId: DocumentId, reason: String): Boolean {
            snapshots += reason
            return snapshotOk
        }
    }

    private class FakeWriter(var failure: Throwable? = null) : PdfOverlayWriter {
        val calls = mutableListOf<Pair<File, List<PdfImageOverlay>>>()

        override suspend fun apply(source: File, overlays: List<PdfImageOverlay>) {
            calls += source to overlays
            failure?.let { throw it }
        }
    }

    private fun row(id: String, asset: String = "a1", page: Int = 0) = SignaturePlacementRecord(
        id = id,
        documentId = doc.value,
        pageIndex = page,
        centreX = 300f,
        centreY = 400f,
        widthPt = 100f,
        heightPt = 50f,
        rotationDegrees = 0f,
        assetId = asset,
    )

    @Test
    fun nothing_placed_means_nothing_is_written_and_no_version_is_kept() = runTest {
        val placements = FakePlacements()
        val files = FakeFiles()
        val writer = FakeWriter()
        val outcome = SignatureFinalizer(placements, files, writer).finalize(doc)
        assertThat(outcome).isEqualTo(FinalizeOutcome.NothingPlaced)
        assertThat(writer.calls).isEmpty()
        assertThat(files.snapshots).isEmpty()
    }

    @Test
    fun a_document_without_a_file_is_reported_and_left_alone() = runTest {
        val placements = FakePlacements(rows = listOf(row("p1")), pictures = mutableMapOf("a1" to byteArrayOf(1)))
        val files = FakeFiles(file = null)
        val writer = FakeWriter()
        val outcome = SignatureFinalizer(placements, files, writer).finalize(doc)
        assertThat(outcome).isEqualTo(FinalizeOutcome.DocumentMissing)
        assertThat(writer.calls).isEmpty()
        assertThat(placements.cleared).isEqualTo(0)
    }

    @Test
    fun a_version_is_kept_before_the_file_changes() = runTest {
        val placements = FakePlacements(rows = listOf(row("p1")), pictures = mutableMapOf("a1" to byteArrayOf(1)))
        val files = FakeFiles()
        val writer = FakeWriter()
        val outcome = SignatureFinalizer(placements, files, writer).finalize(doc)
        assertThat(outcome).isEqualTo(FinalizeOutcome.Written(1))
        assertThat(files.snapshots).containsExactly(SignatureFinalizer.SNAPSHOT_REASON)
        assertThat(writer.calls).hasSize(1)
    }

    @Test
    fun a_failed_version_stops_the_write_and_keeps_the_placements() = runTest {
        val placements = FakePlacements(rows = listOf(row("p1")), pictures = mutableMapOf("a1" to byteArrayOf(1)))
        val files = FakeFiles(snapshotOk = false)
        val writer = FakeWriter()
        val outcome = SignatureFinalizer(placements, files, writer).finalize(doc)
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
        val outcome = SignatureFinalizer(placements, files, writer).finalize(doc)
        assertThat(outcome).isEqualTo(FinalizeOutcome.Written(2))
        val (source, overlays) = writer.calls.single()
        assertThat(source).isEqualTo(file)
        assertThat(overlays.map { it.pageIndex }).containsExactly(0, 3).inOrder()
        assertThat(overlays.map { it.png.size }).containsExactly(1, 2).inOrder()
        assertThat(placements.pictureReads).containsExactly("a1", "a2").inOrder()
    }

    @Test
    fun each_picture_is_read_once_even_when_it_is_placed_twice() = runTest {
        val placements = FakePlacements(
            rows = listOf(row("p1", asset = "a1", page = 0), row("p2", asset = "a1", page = 1)),
            pictures = mutableMapOf("a1" to byteArrayOf(1)),
        )
        SignatureFinalizer(placements, FakeFiles(), FakeWriter()).finalize(doc)
        assertThat(placements.pictureReads).containsExactly("a1")
    }

    @Test
    fun a_removed_picture_fails_before_anything_is_touched() = runTest {
        val placements = FakePlacements(rows = listOf(row("p1", asset = "gone")))
        val files = FakeFiles()
        val writer = FakeWriter()
        val outcome = SignatureFinalizer(placements, files, writer).finalize(doc)
        assertThat(outcome).isInstanceOf(FinalizeOutcome.Failed::class.java)
        assertThat(files.snapshots).isEmpty()
        assertThat(writer.calls).isEmpty()
        assertThat(placements.cleared).isEqualTo(0)
    }

    @Test
    fun a_write_that_fails_keeps_the_placements_for_another_try() = runTest {
        val placements = FakePlacements(rows = listOf(row("p1")), pictures = mutableMapOf("a1" to byteArrayOf(1)))
        val writer = FakeWriter(failure = PdfWriteException("disk full"))
        val outcome = SignatureFinalizer(placements, FakeFiles(), writer).finalize(doc)
        assertThat(outcome).isEqualTo(FinalizeOutcome.Failed("disk full"))
        assertThat(placements.cleared).isEqualTo(0)
        assertThat(placements.rows).hasSize(1)
    }

    @Test
    fun a_successful_write_clears_the_pending_placements() = runTest {
        val placements = FakePlacements(rows = listOf(row("p1"), row("p2")), pictures = mutableMapOf("a1" to byteArrayOf(1)))
        val outcome = SignatureFinalizer(placements, FakeFiles(), FakeWriter()).finalize(doc)
        assertThat(outcome).isEqualTo(FinalizeOutcome.Written(2))
        assertThat(placements.cleared).isEqualTo(1)
        assertThat(placements.rows).isEmpty()
    }
}
