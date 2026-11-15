// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf.viewer

import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfAnnotationException
import app.openscanner.engine.pdf.annot.PdfPoint
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSource
import app.openscanner.engine.pdf.viewer.TileRequest
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.Collections
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The document's annotation methods, against fakes of the native calls: what is written reaches the native side in order, on the
 * document's own thread; a write that cannot be made leaves the page as it was; a change drops the page's recorded display list;
 * and a save goes back into the file the document was opened from.
 */
class MuPdfAnnotationDocumentTest {
    private lateinit var executor: ExecutorService
    private lateinit var file: File

    @Before
    fun setUp() {
        executor = Executors.newSingleThreadExecutor()
        file = File("contract.pdf")
    }

    @After
    fun tearDown() {
        executor.shutdownNow()
    }

    /** The reader's calls: two pages, a display list recorded per render, and the drops recorded. */
    private class FakeReader(val pages: Int = 2) : PdfNative {
        val threads: MutableSet<Thread> = Collections.synchronizedSet(HashSet())
        val dropped = mutableListOf<Long>()
        var lastErrorText = "unknown error"
        private var nextList = 500L

        override fun open(path: String): Long = 1L

        override fun openDescriptor(fd: Int): Long = 1L

        override fun authenticate(handle: Long, password: String): Boolean = true

        override fun isOpen(handle: Long): Boolean = true

        override fun lastError(handle: Long): String = lastErrorText

        override fun close(handle: Long) = Unit

        override fun pageCount(handle: Long): Int = pages

        override fun pageSize(handle: Long, index: Int): FloatArray = floatArrayOf(612f, 792f)

        override fun needsPassword(handle: Long): Boolean = false

        override fun pageLabel(handle: Long, index: Int): String = ""

        override fun outline(handle: Long): Array<Any?> = arrayOf()

        override fun links(handle: Long, index: Int): Array<Any?> = arrayOf()

        override fun displayList(handle: Long, index: Int): Long {
            threads += Thread.currentThread()
            return nextList++
        }

        override fun dropDisplayList(handle: Long, list: Long) {
            dropped += list
        }

        override fun newCookie(): Long = 9L

        override fun abortCookie(cookie: Long) = Unit

        override fun freeCookie(cookie: Long) = Unit

        override fun renderTile(
            handle: Long,
            list: Long,
            cookie: Long,
            scale: Float,
            tileX: Int,
            tileY: Int,
            width: Int,
            height: Int,
        ): ByteArray = ByteArray(width * height * 4)

        override fun pageText(handle: Long, index: Int): Array<Any?> = arrayOf()
    }

    /**
     * The annotation calls, as an in-memory page store. [refuseCreate], [refuseApply], [refuseFlatten] and [refuseSave] make the
     * native side refuse the step, the way MuPDF does when it cannot make a write. A flatten takes every annotation but links off
     * the pages, as MuPDF's bake does, and keeps them in [flattened].
     */
    private class FakeAnnots : PdfAnnotNative {
        val pages = HashMap<Int, MutableList<NativeAnnotationWrite>>()
        val threads: MutableSet<Thread> = Collections.synchronizedSet(HashSet())
        val savedTo = mutableListOf<String>()
        var nextId = 40
        var refuseCreate = false
        var refuseApply = false
        var refuseSave = false
        var refuseFlatten = false
        var dirty = false
        val flattened = mutableListOf<NativeAnnotationWrite>()

        override fun annotations(handle: Long, index: Int): Array<Any?> {
            threads += Thread.currentThread()
            return pages[index].orEmpty().flatMap { rawOf(it).asList() }.toTypedArray()
        }

        /** When set, the listing without attachment bytes leaves them out, as the native one does. */
        var withoutBytes = false
        val attachmentReads = mutableListOf<Int>()

        override fun annotationsWithoutAttachments(handle: Long, index: Int): Array<Any?> {
            if (!withoutBytes) return annotations(handle, index)
            threads += Thread.currentThread()
            return pages[index].orEmpty().flatMap { write -> rawOf(write).also { it[24] = ByteArray(0) }.asList() }.toTypedArray()
        }

        override fun attachmentOf(handle: Long, index: Int, id: Int): ByteArray? {
            threads += Thread.currentThread()
            attachmentReads += id
            return pages[index]?.firstOrNull { it.id == id }?.review?.attachmentBytes
        }

        override fun create(handle: Long, index: Int, type: Int): Int {
            threads += Thread.currentThread()
            if (refuseCreate) return 0
            val id = nextId++
            pages.getOrPut(index) { mutableListOf() }.add(empty(id, type))
            dirty = true
            return id
        }

        override fun apply(handle: Long, index: Int, write: NativeAnnotationWrite): Boolean {
            threads += Thread.currentThread()
            if (refuseApply) return false
            val list = pages[index] ?: return false
            val at = list.indexOfFirst { it.id == write.id }
            if (at < 0) return false
            list[at] = write
            dirty = true
            return true
        }

        override fun remove(handle: Long, index: Int, id: Int): Boolean {
            threads += Thread.currentThread()
            val removed = pages[index]?.removeAll { it.id == id } ?: false
            if (removed) dirty = true
            return removed
        }

        override fun flatten(handle: Long): Int {
            threads += Thread.currentThread()
            if (refuseFlatten) return -1
            var count = 0
            for (list in pages.values) {
                val baked = list.filter { it.type != AnnotationKind.LINK.pdfType }
                list.removeAll(baked)
                flattened += baked
                count += baked.size
            }
            if (count > 0) dirty = true
            return count
        }

        override fun saveIncremental(handle: Long, path: String): Boolean {
            if (refuseSave) return false
            savedTo += path
            dirty = false
            return true
        }

        override fun hasUnsavedChanges(handle: Long): Boolean = dirty

        override fun textQuads(handle: Long, index: Int): Array<Any?> = arrayOf(IntArray(0), FloatArray(0))

        /** A seeded annotation, as the file held it before the app opened it. */
        fun seed(page: Int, write: NativeAnnotationWrite) {
            pages.getOrPut(page) { mutableListOf() }.add(write)
        }

        fun on(page: Int): List<NativeAnnotationWrite> = pages[page].orEmpty()

        private fun empty(id: Int, type: Int) = NativeAnnotationWrite(
            id = id,
            type = type,
            rect = FloatArray(4),
            color = FloatArray(0),
            opacity = 1f,
            border = 1f,
            interior = FloatArray(0),
            contents = ByteArray(0),
            quads = FloatArray(0),
            points = FloatArray(0),
            strokes = IntArray(0),
            lineEnding = 0,
            fontSize = 12f,
        )

        /** The raw layout the native `annotations` call returns for one annotation: [PdfAnnotationCodec.STRIDE] values. */
        private fun rawOf(write: NativeAnnotationWrite): Array<Any?> {
            val review = write.review
            return arrayOf<Any?>(
                write.id,
                write.type,
                write.rect,
                write.color,
                write.opacity,
                write.contents,
                write.quads,
                write.points,
                write.strokes,
                write.border,
                write.interior,
                write.lineEnding,
                write.fontSize,
                review.lineStart,
                if (review.cloudy) 1 else 0,
                review.callout,
                review.author,
                review.inReplyTo,
                review.state,
                review.linkUri,
                review.linkPage,
                review.stampName,
                review.attachmentName,
                review.attachmentType,
                review.attachmentBytes,
                if (review.dashed) 1 else 0,
            ).also { check(it.size == PdfAnnotationCodec.STRIDE) { "The fake writes the codec's layout" } }
        }
    }

    private fun open(reader: FakeReader, annots: FakeAnnots): MuPdfDocument = runBlocking {
        MuPdfDocument.open(reader, PdfSource.FilePath(file), null, executor.asCoroutineDispatcher(), annots = annots)
    }

    private fun note(page: Int, text: String = "a note") = PdfAnnotation(
        id = 0,
        page = page,
        kind = AnnotationKind.NOTE,
        rect = PdfRect(10f, 10f, 34f, 34f),
        contents = text,
    )

    @Test
    fun a_voice_comment_is_listed_without_its_audio_and_keeps_it_after_removal() = runBlocking<Unit> {
        val reader = FakeReader()
        val annots = FakeAnnots()
        val document = open(reader, annots)
        val voice = PdfAnnotation(
            id = 0,
            page = 0,
            kind = AnnotationKind.FILE_ATTACHMENT,
            rect = PdfRect(10f, 10f, 34f, 34f),
            attachment = app.openscanner.engine.pdf.annot.PdfAttachment("voice.m4a", "audio/mp4", byteArrayOf(4, 5, 6)),
        )
        document.add(voice)
        annots.withoutBytes = true

        val listed = document.annotations(0).single()
        // Listing read no audio (R05-017).
        assertThat(annots.attachmentReads).isEmpty()
        assertThat(listed.attachment?.isLoaded).isFalse()
        assertThat(document.attachmentBytes(listed)?.toList()).containsExactly(4.toByte(), 5.toByte(), 6.toByte()).inOrder()

        // Removed, the annotation the caller holds still has its audio, read from this thread through the actor.
        val again = document.annotations(0).single()
        assertThat(document.remove(0, again.id)).isTrue()
        assertThat(again.attachment?.bytes?.toList()).containsExactly(4.toByte(), 5.toByte(), 6.toByte()).inOrder()
        // Every native call ran on the actor.
        assertThat(annots.threads).hasSize(1)
        document.close()
    }

    @Test
    fun the_annotations_of_a_page_are_read_from_the_native_side() = runBlocking<Unit> {
        val reader = FakeReader()
        val annots = FakeAnnots()
        annots.seed(
            page = 1,
            write = NativeAnnotationWrite(
                id = 12,
                type = AnnotationKind.NOTE.pdfType,
                rect = floatArrayOf(1f, 2f, 3f, 4f),
                color = floatArrayOf(0f, 0f, 1f),
                opacity = 1f,
                border = 1f,
                interior = FloatArray(0),
                contents = "from the file".toByteArray(Charsets.UTF_8),
                quads = FloatArray(0),
                points = FloatArray(0),
                strokes = IntArray(0),
                lineEnding = 0,
                fontSize = 12f,
            ),
        )
        val document = open(reader, annots)
        val list = document.annotations(1)
        assertThat(list).hasSize(1)
        assertThat(list.single().contents).isEqualTo("from the file")
        assertThat(list.single().id).isEqualTo(12)
        assertThat(document.annotations(0)).isEmpty()
    }

    @Test
    fun add_creates_the_annotation_states_it_and_returns_the_id_the_native_side_chose() = runBlocking<Unit> {
        val annots = FakeAnnots()
        val document = open(FakeReader(), annots)
        val written = document.add(note(0, "hello"))
        assertThat(written.id).isEqualTo(40)
        assertThat(annots.on(0).single().contents.toString(Charsets.UTF_8)).isEqualTo("hello")
    }

    @Test
    fun an_add_that_cannot_be_stated_is_taken_away_again_and_throws() {
        val annots = FakeAnnots()
        annots.refuseApply = true
        val document = open(FakeReader(), annots)
        assertThrows(PdfAnnotationException::class.java) {
            runBlocking { document.add(note(0)) }
        }
        assertThat(annots.on(0)).isEmpty()
    }

    @Test
    fun an_add_the_native_side_will_not_create_throws_with_its_message() {
        val reader = FakeReader().apply { lastErrorText = "this annotation type is not created by the app" }
        val annots = FakeAnnots()
        annots.refuseCreate = true
        val document = open(reader, annots)
        val thrown = assertThrows(PdfAnnotationException::class.java) {
            runBlocking { document.add(note(0)) }
        }
        assertThat(thrown).hasMessageThat().isEqualTo("this annotation type is not created by the app")
    }

    @Test
    fun update_states_an_annotation_that_is_there_and_refuses_one_that_is_not() = runBlocking<Unit> {
        val annots = FakeAnnots()
        val document = open(FakeReader(), annots)
        val written = document.add(note(0, "first"))
        assertThat(document.update(written.copy(contents = "second"))).isTrue()
        assertThat(annots.on(0).single().contents.toString(Charsets.UTF_8)).isEqualTo("second")
        assertThat(document.update(written.copy(id = 999))).isFalse()
    }

    @Test
    fun remove_takes_the_annotation_off_the_page_and_says_when_there_was_none() = runBlocking<Unit> {
        val annots = FakeAnnots()
        val document = open(FakeReader(), annots)
        val written = document.add(note(0))
        assertThat(document.remove(0, written.id)).isTrue()
        assertThat(annots.on(0)).isEmpty()
        assertThat(document.remove(0, written.id)).isFalse()
    }


    @Test
    fun a_change_drops_the_display_list_recorded_for_its_page_and_not_the_others() = runBlocking<Unit> {
        val reader = FakeReader()
        val document = open(reader, FakeAnnots())
        document.renderTile(TileRequest(page = 0, scale = 1f, left = 0, top = 0, width = 10, height = 10))
        document.renderTile(TileRequest(page = 1, scale = 1f, left = 0, top = 0, width = 10, height = 10))
        document.add(note(0))
        assertThat(reader.dropped).containsExactly(500L)
        document.add(note(1))
        assertThat(reader.dropped).containsExactly(500L, 501L)
    }

    @Test
    fun a_refused_update_still_drops_the_display_list_of_its_page() = runBlocking<Unit> {
        // The native write states the geometry before the review part can be refused (A7b-X02), so the page may have changed
        // even though the update reports a refusal: its recorded display list must go.
        val reader = FakeReader()
        val annots = FakeAnnots()
        val document = open(reader, annots)
        val written = document.add(note(0, "first"))
        document.renderTile(TileRequest(page = 0, scale = 1f, left = 0, top = 0, width = 10, height = 10))
        annots.refuseApply = true
        assertThat(document.update(written.copy(contents = "second"))).isFalse()
        assertThat(reader.dropped).containsExactly(500L)
    }

    @Test
    fun a_save_writes_into_the_file_the_document_was_opened_from() = runBlocking<Unit> {
        val annots = FakeAnnots()
        val document = open(FakeReader(), annots)
        document.add(note(0))
        assertThat(document.hasUnsavedChanges()).isTrue()
        assertThat(document.save()).isTrue()
        assertThat(annots.savedTo).containsExactly(file.absolutePath)
        assertThat(document.hasUnsavedChanges()).isFalse()
    }

    @Test
    fun a_save_with_nothing_changed_writes_nothing() = runBlocking<Unit> {
        val annots = FakeAnnots()
        val document = open(FakeReader(), annots)
        assertThat(document.save()).isFalse()
        assertThat(annots.savedTo).isEmpty()
    }

    @Test
    fun a_save_the_native_side_refuses_throws_with_its_message() {
        val reader = FakeReader().apply { lastErrorText = "read only file" }
        val annots = FakeAnnots()
        val document = open(reader, annots)
        runBlocking { document.add(note(0)) }
        annots.refuseSave = true
        val thrown = assertThrows(PdfAnnotationException::class.java) {
            runBlocking { document.save() }
        }
        assertThat(thrown).hasMessageThat().isEqualTo("read only file")
    }

    @Test
    fun the_text_of_a_page_comes_back_as_quads() = runBlocking<Unit> {
        val document = open(FakeReader(), FakeAnnots())
        val text = document.textQuads(0)
        assertThat(text.size).isEqualTo(0)
    }

    @Test
    fun a_page_that_is_not_in_the_document_is_refused_for_annotations() {
        val document = open(FakeReader(pages = 2), FakeAnnots())
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { document.annotations(5) }
        }
    }

    @Test
    fun every_annotation_call_runs_on_the_documents_own_thread() = runBlocking<Unit> {
        val reader = FakeReader()
        val annots = FakeAnnots()
        val document = open(reader, annots)
        val written = document.add(note(0))
        document.update(written.copy(contents = "x"))
        document.annotations(0)
        document.remove(0, written.id)
        document.save()
        assertThat(annots.threads).hasSize(1)
        assertThat(annots.threads.single()).isNotEqualTo(Thread.currentThread())
    }

    private fun dashedRectangle(page: Int) = PdfAnnotation(
        id = 0,
        page = page,
        kind = AnnotationKind.RECTANGLE,
        rect = PdfRect(10f, 10f, 90f, 60f),
        dashed = true,
    )

    private fun link(page: Int) = PdfAnnotation(
        id = 0,
        page = page,
        kind = AnnotationKind.LINK,
        rect = PdfRect(10f, 100f, 90f, 120f),
        linkUri = "https://openscanner.app",
    )

    @Test
    fun a_dashed_border_reaches_the_native_side_and_comes_back_dashed() = runBlocking<Unit> {
        val annots = FakeAnnots()
        val document = open(FakeReader(), annots)
        val written = document.add(dashedRectangle(0))
        assertThat(annots.on(0).single().review.dashed).isTrue()
        assertThat(document.annotations(0).single().dashed).isTrue()
        assertThat(document.update(written.copy(dashed = false))).isTrue()
        assertThat(annots.on(0).single().review.dashed).isFalse()
        assertThat(document.annotations(0).single().dashed).isFalse()
    }

    @Test
    fun flatten_takes_every_annotation_but_links_off_every_page_and_says_it_did() = runBlocking<Unit> {
        val annots = FakeAnnots()
        val document = open(FakeReader(), annots)
        document.add(note(0))
        document.add(dashedRectangle(1))
        document.add(link(0))
        assertThat(document.flatten()).isTrue()
        assertThat(annots.flattened.map { it.type })
            .containsExactly(AnnotationKind.NOTE.pdfType, AnnotationKind.RECTANGLE.pdfType)
        assertThat(document.annotations(0).map { it.kind }).containsExactly(AnnotationKind.LINK)
        assertThat(document.annotations(1)).isEmpty()
        assertThat(document.hasUnsavedChanges()).isTrue()
    }

    @Test
    fun flatten_with_nothing_to_flatten_says_so_and_leaves_the_links() = runBlocking<Unit> {
        val annots = FakeAnnots()
        val document = open(FakeReader(), annots)
        assertThat(document.flatten()).isFalse()
        document.add(link(0))
        assertThat(document.flatten()).isFalse()
        assertThat(document.annotations(0)).hasSize(1)
    }

    @Test
    fun flatten_drops_the_display_list_of_every_page() = runBlocking<Unit> {
        val reader = FakeReader()
        val document = open(reader, FakeAnnots())
        document.add(note(1))
        document.renderTile(TileRequest(page = 0, scale = 1f, left = 0, top = 0, width = 10, height = 10))
        document.renderTile(TileRequest(page = 1, scale = 1f, left = 0, top = 0, width = 10, height = 10))
        assertThat(reader.dropped).isEmpty()
        document.flatten()
        assertThat(reader.dropped).containsExactly(500L, 501L)
    }

    @Test
    fun a_flatten_the_native_side_refuses_throws_with_its_message_and_still_drops_the_lists() {
        val reader = FakeReader().apply { lastErrorText = "1 of 2 annotations could not be flattened" }
        val annots = FakeAnnots()
        val document = open(reader, annots)
        runBlocking {
            document.add(note(0))
            document.renderTile(TileRequest(page = 0, scale = 1f, left = 0, top = 0, width = 10, height = 10))
        }
        annots.refuseFlatten = true
        val thrown = assertThrows(PdfAnnotationException::class.java) {
            runBlocking { document.flatten() }
        }
        assertThat(thrown).hasMessageThat().isEqualTo("1 of 2 annotations could not be flattened")
        assertThat(reader.dropped).containsExactly(500L)
    }

    @Test
    fun flatten_runs_on_the_documents_own_thread() = runBlocking<Unit> {
        val annots = FakeAnnots()
        val document = open(FakeReader(), annots)
        document.add(note(0))
        document.flatten()
        assertThat(annots.threads).hasSize(1)
        assertThat(annots.threads.single()).isNotEqualTo(Thread.currentThread())
    }

    @Test
    fun a_point_on_the_page_is_kept_exactly_as_it_was_given() = runBlocking<Unit> {
        val annots = FakeAnnots()
        val document = open(FakeReader(), annots)
        val shape = PdfAnnotation(
            id = 0,
            page = 0,
            kind = AnnotationKind.LINE,
            rect = PdfRect(0f, 0f, 9f, 9f),
            vertices = listOf(PdfPoint(0.5f, 0.25f), PdfPoint(8.75f, 9f)),
        )
        document.add(shape)
        assertThat(annots.on(0).single().points.toList()).containsExactly(0.5f, 0.25f, 8.75f, 9f).inOrder()
    }
}
