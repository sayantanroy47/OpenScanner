// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.document

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.trash.PageTrash
import app.openscanner.core.data.trash.TrashKindHandler
import app.openscanner.core.domain.photo.GlareFusion
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Ids
import app.openscanner.core.model.PageId
import app.openscanner.core.model.TrashItem
import app.openscanner.core.model.TrashKinds
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.FakeTrashItemDao
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.trashOver
import app.openscanner.engine.imaging.PixelCodec
import app.openscanner.engine.imaging.PixelImage
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.random.Random

/** M1 1.18-02, 1.18-03: pages move between documents, documents merge, pieces stitch, and every one of them undoes. */
class PageMovesTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val dispatchers = TestDispatchers(eager = true)
    private val db = FakeDocumentStore()
    private val repository by lazy {
        DocumentRepository(
            db.documents, db.pages, db.versions, temp.store, dispatchers,
            search = db.search, ocrResults = db.ocrResults,
        )
    }

    /** A codec that round-trips exactly, so a stitched picture can be compared with what went in. */
    private object RawCodec : PixelCodec {
        override fun decode(jpeg: ByteArray): PixelImage? {
            if (jpeg.size < 8) return null
            val buffer = ByteBuffer.wrap(jpeg)
            val w = buffer.int
            val h = buffer.int
            return PixelImage(w, h, jpeg.copyOfRange(8, jpeg.size))
        }

        override fun encode(image: PixelImage, quality: Int): ByteArray =
            ByteBuffer.allocate(8 + image.rgb.size).putInt(image.width).putInt(image.height).put(image.rgb).array()
    }

    private val moves by lazy { PageMoves(repository, codec = RawCodec) }

    private suspend fun documentWith(
        title: String, count: Int,
        picture: (Int) -> ByteArray = {
            byteArrayOf(it.toByte())
        },
    ): Pair<DocumentId, List<PageId>> {
        val document = repository.create(title = title)
        val ids = (0 until count).map { index ->
            val id = Ids.page()
            val original = temp.store.originalFile(document.id, id).apply {
                parentFile?.mkdirs()
                writeBytes(picture(index))
            }
            repository.addPage(
                document.id, original.absolutePath, "h$index", "capture", pageId = id, width = 10, height = 10,
            )
            id
        }
        return document.id to ids
    }

    @Test
    fun pages_move_to_the_end_of_another_document_with_their_files_and_move_back_on_undo() = runTest {
        val (a, pa) = documentWith("A", 4)
        val (b, pb) = documentWith("B", 2)

        val result = moves.move(listOf(pa[1], pa[2]), b).getOrNull()!!

        assertThat(repository.pages(a).map { it.id }).containsExactly(pa[0], pa[3]).inOrder()
        assertThat(repository.pages(b).map { it.id }).containsExactly(pb[0], pb[1], pa[1], pa[2]).inOrder()
        assertThat(File(repository.page(pa[1])!!.originalPath).readBytes()).isEqualTo(byteArrayOf(1))
        assertThat(repository.page(pa[1])!!.originalPath).isEqualTo(temp.store.originalFile(b, pa[1]).absolutePath)

        result.undo()

        assertThat(repository.pages(a).map { it.id }).containsExactly(pa[0], pa[1], pa[2], pa[3]).inOrder()
        assertThat(repository.pages(b).map { it.id }).containsExactly(pb[0], pb[1]).inOrder()
        assertThat(File(repository.page(pa[2])!!.originalPath).readBytes()).isEqualTo(byteArrayOf(2))
    }

    @Test
    fun the_counts_and_sizes_of_both_documents_follow_the_pages() = runTest {
        val (a, pa) = documentWith("A", 3)
        val (b, _) = documentWith("B", 1)

        moves.move(listOf(pa[0]), b)

        assertThat(repository.document(a)!!.pageCount).isEqualTo(2)
        assertThat(repository.document(b)!!.pageCount).isEqualTo(2)
    }

    @Test
    fun a_split_makes_a_new_document_of_the_pages_and_undo_removes_it() = runTest {
        val (a, pa) = documentWith("Long", 5)

        val result = moves.splitOff(listOf(pa[3], pa[4]), "Long (part 2)").getOrNull()!!

        assertThat(repository.pages(a).map { it.id }).containsExactly(pa[0], pa[1], pa[2]).inOrder()
        assertThat(repository.pages(result.document).map { it.id }).containsExactly(pa[3], pa[4]).inOrder()
        assertThat(repository.document(result.document)!!.title).isEqualTo("Long (part 2)")

        result.undo()

        assertThat(repository.pages(a).map { it.id }).containsExactly(pa[0], pa[1], pa[2], pa[3], pa[4]).inOrder()
        assertThat(repository.document(result.document)).isNull()
    }

    @Test
    fun a_merge_moves_every_page_and_trashes_the_emptied_document_and_undo_brings_both_back() = runTest {
        val (a, pa) = documentWith("A", 2)
        val (b, pb) = documentWith("B", 3)

        val result = moves.merge(source = a, target = b).getOrNull()!!

        assertThat(repository.pages(b).map { it.id }).containsExactly(pb[0], pb[1], pb[2], pa[0], pa[1]).inOrder()
        assertThat(repository.document(a)!!.isTrashed).isTrue()

        result.undo()

        assertThat(repository.document(a)!!.isTrashed).isFalse()
        assertThat(repository.pages(a).map { it.id }).containsExactly(pa[0], pa[1]).inOrder()
        assertThat(repository.pages(b).map { it.id }).containsExactly(pb[0], pb[1], pb[2]).inOrder()
    }

    @Test
    fun a_document_cannot_be_merged_into_itself_and_a_page_already_there_is_not_a_move() = runTest {
        val (a, pa) = documentWith("A", 2)

        assertThat(moves.merge(a, a).isSuccess).isFalse()
        assertThat(moves.move(listOf(pa[0]), a).isSuccess).isFalse()
    }

    // ---- stitching ---------------------------------------------------------------------------------------------------

    private fun roll(height: Int, seed: Int): PixelImage {
        val random = Random(seed)
        val image = PixelImage.filled(400, height, 240, 238, 232)
        var y = 10
        while (y < height - 12) {
            var x = 20
            val ink = random.nextInt(20, 70)
            while (x < 360) {
                val word = random.nextInt(12, 60)
                for (dx in 0 until word) {
                    if (x + dx <
                        380
                    )
                        for (dy in 0 until 8) image.set(x + dx, y + dy, ink, ink, ink)
                }
                x += word + random.nextInt(8, 18)
            }
            y += random.nextInt(22, 34)
        }
        return image
    }

    private fun piece(whole: PixelImage, top: Int, rows: Int): ByteArray {
        val out = PixelImage.filled(whole.width, rows, 240, 238, 232)
        for (y in 0 until rows) {
            for (x in 0 until whole.width) {
                out.set(
                    x, y, whole.red(x, top + y),
                    whole.green(
                        x,
                        top + y,
                    ),
                    whole.blue(x, top + y),
                )
            }
        }
        return RawCodec.encode(out, 90)
    }

    @Test
    fun overlapping_pieces_become_one_tall_page_in_the_first_ones_place_and_undo_gives_the_pieces_back() = runTest {
        val whole = roll(1800, seed = 4)
        val tops = listOf(0, 500, 1000)
        val (doc, pages) = documentWith("Roll", 3) { piece(whole, tops[it], 800) }
        val (_, other) = documentWith("Other", 0)
        assertThat(other).isEmpty()
        // A page of the document that is not part of the roll, after it.
        val tail = Ids.page()
        val tailFile = temp.store.originalFile(doc, tail).apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(9))
        }
        repository.addPage(doc, tailFile.absolutePath, "t", "capture", pageId = tail, width = 10, height = 10)

        val attempt = moves.stitch(pages)
        assertThat(attempt.errorOrNull()).isNull()
        val result = attempt.getOrNull()!!

        val after = repository.pages(doc)
        assertThat(after).hasSize(2)
        val bytes = File(after.first().originalPath).readBytes()
        assertThat(bytes.size).isGreaterThan(1000)
        // The pieces were read from renders that already carry their filter, so the joined page is not filtered again.
        assertThat(after.first().recipe.filter.id).isEqualTo(app.openscanner.core.model.FilterIds.ORIGINAL)
        val stitched = RawCodec.decode(bytes)!!
        assertThat(stitched.height).isIn(com.google.common.collect.Range.closed(1796, 1804))
        var error = 0L
        var count = 0
        for (y in 0 until 1790 step 4) {
            for (x in 0 until 400 step 4) {
                error +=
                    abs(stitched.grey(x, y) - whole.grey(x, y))
                count++
            }
        }
        assertThat(error.toDouble() / count).isLessThan(4.0)
        assertThat(after.last().id).isEqualTo(tail)

        result.undo()

        assertThat(repository.pages(doc).map { it.id }).containsExactly(pages[0], pages[1], pages[2], tail).inOrder()
    }

    @Test
    fun pieces_that_do_not_fit_together_leave_the_document_as_it_was() = runTest {
        val a = roll(1000, seed = 21)
        val b = roll(1000, seed = 22)
        val (doc, pages) = documentWith("Unrelated", 2) { if (it == 0) piece(a, 0, 800) else piece(b, 0, 800) }

        val result = moves.stitch(pages)

        assertThat(result.isSuccess).isFalse()
        assertThat(repository.pages(doc).map { it.id }).containsExactly(pages[0], pages[1]).inOrder()
    }

    /** The Trash's handler for pages, as the document feature contributes it in the app. */
    private fun pageHandler(): TrashKindHandler = object : TrashKindHandler {
        private val pages = PageTrash(repository)
        override val kind: String = TrashKinds.PAGE
        override val labelRes: Int = 0

        override suspend fun putBack(item: TrashItem): Boolean = pages.putBack(item)

        override suspend fun deleteForever(item: TrashItem) = pages.deleteForever(item)
    }

    @Test
    fun the_pieces_of_a_stitch_wait_in_trash_with_their_files_and_undo_takes_them_back_from_there() = runTest {
        val whole = roll(1800, seed = 4)
        val tops = listOf(0, 500, 1000)
        val (doc, pages) = documentWith("Roll", 3) { piece(whole, tops[it], 800) }
        val items = FakeTrashItemDao()
        val trash = trashOver(repository, items = items, handlers = setOf(pageHandler()))
        val moving = PageMoves(repository, codec = RawCodec, trash = trash)

        val result = moving.stitch(pages).getOrThrow()

        // The pieces left the document and are in Trash as rows, so their files stay there until the purge.
        assertThat(repository.pages(doc).map { it.id }).doesNotContain(pages[0])
        assertThat(items.snapshot.map { it.ownerRef }).containsExactlyElementsIn(pages.map { it.value })
        // Undo takes the pieces back from Trash, in their order, and removes the joined page.
        result.undo()
        assertThat(repository.pages(doc).map { it.id }).containsExactly(pages[0], pages[1], pages[2]).inOrder()
        assertThat(items.snapshot).isEmpty()
    }

    @Test
    fun a_stitch_needs_two_pages_of_one_document() = runTest {
        val (_, one) = documentWith("A", 2)
        val (_, two) = documentWith("B", 1)

        assertThat(moves.stitch(listOf(one[0])).isSuccess).isFalse()
        assertThat(moves.stitch(listOf(one[0], two[0])).isSuccess).isFalse()
    }

    // ---- glare fusion ------------------------------------------------------------------------------------------------

    private fun scene(): PixelImage {
        val image = PixelImage.filled(280, 220, 0, 0, 0)
        val random = kotlin.random.Random(5)
        for (y in 0 until 220) {
            for (x in 0 until 280) {
                val band = ((x / 35) + (y / 28)) % 3
                val wave =
                    (kotlin.math.sin(x / 6.0) * 16 + kotlin.math.sin(y / 5.0) * 12).toInt() + random.nextInt(-6, 7)
                val rgb = when (band) {
                    0 -> intArrayOf(150, 70, 60)
                    1 -> intArrayOf(60, 120, 90)
                    else -> intArrayOf(70, 80, 160)
                }
                val c = IntArray(3) { (rgb[it] + wave).coerceIn(0, 210) }
                image.set(x, y, c[0], c[1], c[2])
            }
        }
        return image
    }

    /** The scene from (ox, oy), with a white hotspot at [spot]. */
    private fun shotOf(scene: PixelImage, ox: Int, oy: Int, spot: Pair<Int, Int>): ByteArray {
        val out = PixelImage.filled(240, 180, 0, 0, 0)
        for (y in 0 until 180) {
            for (x in 0 until 240) {
                val glare = kotlin.math.hypot((x - spot.first).toDouble(), (y - spot.second).toDouble()) < 32
                if (glare)
                    out.set(x, y, 252, 252, 250)
                else
                    out.set(
                        x, y, scene.red(x + ox, y + oy),
                        scene.green(
                            x + ox,
                            y + oy,
                        ),
                        scene.blue(x + ox, y + oy),
                    )
            }
        }
        return RawCodec.encode(out, 90)
    }

    @Test
    fun shots_with_hotspots_in_different_places_become_one_page_without_them_and_undo_gives_the_shots_back() = runTest {
        val s = scene()
        val spots = listOf(60 to 60, 180 to 120, 120 to 90)
        val offsets = listOf(20 to 20, 24 to 18, 17 to 23)
        val (doc, pages) = documentWith("Print", 3) { shotOf(s, offsets[it].first, offsets[it].second, spots[it]) }

        val attempt = moves.fuseGlare(pages)
        assertThat(attempt.errorOrNull()).isNull()
        val result = attempt.getOrNull()!!

        val after = repository.pages(doc)
        assertThat(after).hasSize(1)
        val fused = RawCodec.decode(File(after.single().originalPath).readBytes())!!
        assertThat(GlareFusion.glareShare(fused)).isLessThan(0.005f)
        assertThat(result.glareReduction!!).isAtLeast(0.8f)

        result.undo()

        assertThat(repository.pages(doc).map { it.id }).containsExactlyElementsIn(pages).inOrder()
    }

    @Test
    fun shots_of_different_pictures_are_not_combined_and_the_document_is_left_alone() = runTest {
        val s = scene()
        val noise = kotlin.random.Random(9)
        val unrelated = PixelImage.filled(240, 180, 0, 0, 0).also {
            for (y in 0 until 180) {
                for (x in 0 until 240) {
                    val v = noise.nextInt(0, 200)
                    it.set(x, y, v, 200 - v, (v * 3) % 200)
                }
            }
        }
        val (doc, pages) = documentWith("Mixed", 2) {
            if (it == 0) shotOf(s, 20, 20, 60 to 60) else RawCodec.encode(unrelated, 90)
        }

        val result = moves.fuseGlare(pages)

        assertThat(result.isSuccess).isFalse()
        assertThat(repository.pages(doc).map { it.id }).containsExactly(pages[0], pages[1]).inOrder()
    }
}
