// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf.viewer

import app.openscanner.engine.pdf.viewer.PdfSource
import app.openscanner.engine.pdf.viewer.TileRequest
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.Collections
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The document's form methods, against fakes of the native calls (M4 4.1): fields are read page by page; a value is written as UTF-8 on
 * the document's own thread; a change drops the page's display list; reset clears every list; flattening writes to the path given; and
 * a save goes through the same incremental call the annotations use.
 */
class MuPdfFormDocumentTest {
    private lateinit var executor: ExecutorService
    private lateinit var file: File

    @Before
    fun setUp() {
        executor = Executors.newSingleThreadExecutor()
        file = File("form.pdf")
    }

    @After
    fun tearDown() {
        executor.shutdownNow()
    }

    /** The reader's calls: two pages; every display list recorded and dropped is kept, so a test can see what a change dropped. */
    private class FakeReader : PdfNative {
        val threads: MutableSet<String> = Collections.synchronizedSet(HashSet())
        val dropped = mutableListOf<Long>()
        /** The page each display list was recorded for, so a test can tell which page a drop belonged to. */
        val pageOfList = HashMap<Long, Int>()
        private var nextList = 700L

        override fun open(path: String): Long = 1L

        override fun openDescriptor(fd: Int): Long = 1L

        override fun authenticate(handle: Long, password: String): Boolean = true

        override fun isOpen(handle: Long): Boolean = true

        override fun lastError(handle: Long): String = "unknown error"

        override fun close(handle: Long) = Unit

        override fun pageCount(handle: Long): Int = 2

        override fun pageSize(handle: Long, index: Int): FloatArray = floatArrayOf(612f, 792f)

        override fun needsPassword(handle: Long): Boolean = false

        override fun pageLabel(handle: Long, index: Int): String = ""

        override fun outline(handle: Long): Array<Any?> = arrayOf()

        override fun links(handle: Long, index: Int): Array<Any?> = arrayOf()

        override fun displayList(handle: Long, index: Int): Long {
            threads += Thread.currentThread().name
            val list = nextList++
            pageOfList[list] = index
            return list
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

    /** The annotation calls the form document also uses for its save: only the save is exercised here. */
    private class FakeAnnots(private val dirty: Boolean = true) : PdfAnnotNative {
        val savedTo = mutableListOf<String>()

        override fun annotations(handle: Long, index: Int): Array<Any?> = arrayOf()

        override fun create(handle: Long, index: Int, type: Int): Int = 0

        override fun apply(handle: Long, index: Int, write: NativeAnnotationWrite): Boolean = false

        override fun remove(handle: Long, index: Int, id: Int): Boolean = false

        override fun saveIncremental(handle: Long, path: String): Boolean {
            savedTo += path
            return true
        }

        override fun hasUnsavedChanges(handle: Long): Boolean = dirty

        override fun textQuads(handle: Long, index: Int): Array<Any?> = arrayOf(IntArray(0), FloatArray(0))
    }

    /** The form calls: a page of widgets, every call recorded with the thread it ran on. */
    private class FakeForms : PdfFormNative {
        val threads: MutableSet<String> = Collections.synchronizedSet(HashSet())
        val calls = mutableListOf<String>()
        val pages = HashMap<Int, Array<Any?>>()
        val flattened = mutableListOf<String>()
        var refuseWrites = false

        override fun widgets(handle: Long, index: Int): Array<Any?> {
            threads += Thread.currentThread().name
            return pages[index] ?: arrayOf()
        }

        override fun setText(handle: Long, index: Int, id: Int, text: ByteArray): Boolean {
            threads += Thread.currentThread().name
            calls += "text:$index:$id:${text.toString(Charsets.UTF_8)}"
            return !refuseWrites
        }

        override fun setChoice(handle: Long, index: Int, id: Int, values: Array<ByteArray>): Boolean {
            threads += Thread.currentThread().name
            calls += "choice:$index:$id:${values.joinToString("|") { it.toString(Charsets.UTF_8) }}"
            return !refuseWrites
        }

        override fun setChecked(handle: Long, index: Int, id: Int, checked: Boolean): Boolean {
            threads += Thread.currentThread().name
            calls += "checked:$index:$id:$checked"
            return !refuseWrites
        }

        override fun calculationOrder(handle: Long): Array<Any?> = arrayOf("Total".toByteArray(Charsets.UTF_8))

        override fun reset(handle: Long): Boolean {
            threads += Thread.currentThread().name
            calls += "reset"
            return true
        }

        override fun flattenTo(handle: Long, path: String): Boolean {
            threads += Thread.currentThread().name
            flattened += path
            return true
        }
    }

    /** Records the display list of [page] by drawing a tile of it, as the viewer does. */
    private suspend fun MuPdfDocument.record(page: Int) {
        renderTile(TileRequest(page = page, scale = 1f, left = 0, top = 0, width = 8, height = 8))
    }

    private fun open(reader: FakeReader, annots: FakeAnnots, forms: FakeForms): MuPdfDocument = runBlocking {
        MuPdfDocument.open(
            native = reader,
            source = PdfSource.FilePath(file),
            password = null,
            actor = executor.asCoroutineDispatcher(),
            annots = annots,
            forms = forms,
        )
    }

    /** A text widget as the native side reports it. */
    private fun textRow(id: Int, name: String, value: String): Array<Any?> {
        val c = PdfFormCodec
        val row = arrayOfNulls<Any?>(c.STRIDE)
        row[c.ID] = id
        row[c.TYPE] = 7
        row[c.RECT] = floatArrayOf(10f, 20f, 110f, 40f)
        row[c.NAME] = name.toByteArray(Charsets.UTF_8)
        row[c.VALUE] = value.toByteArray(Charsets.UTF_8)
        row[c.OPTIONS] = arrayOf<Any?>()
        row[c.EXPORTS] = arrayOf<Any?>()
        row[c.SELECTED] = arrayOf<Any?>()
        row[c.FLAGS] = 0
        row[c.MAX_LEN] = 0
        row[c.TOOLTIP] = ByteArray(0)
        row[c.SCRIPTS] = arrayOfNulls<ByteArray>(4)
        row[c.CHECKED] = false
        row[c.ON_STATE] = ByteArray(0)
        row[c.SIGNED] = false
        row[c.HAS_APPEARANCE] = true
        return row.map { it as Any? }.toTypedArray()
    }

    @Test
    fun `the fields of a page are read from the native side, in its order`() = runBlocking {
        val forms = FakeForms()
        forms.pages[1] = textRow(12, "Given", "Ada") + textRow(13, "Family", "")
        val document = open(FakeReader(), FakeAnnots(), forms)
        val fields = document.fields(1)
        assertThat(fields.map { it.name }).containsExactly("Given", "Family").inOrder()
        assertThat(fields.map { it.page }).containsExactly(1, 1).inOrder()
        assertThat(document.fields(0)).isEmpty()
    }

    @Test
    fun `a text value is written as UTF-8 on the document's thread`() = runBlocking {
        val forms = FakeForms()
        val document = open(FakeReader(), FakeAnnots(), forms)
        val written = document.setText(page = 0, id = 12, text = "Zoë")
        assertThat(written).isTrue()
        assertThat(forms.calls).containsExactly("text:0:12:Zoë")
        assertThat(forms.threads).hasSize(1)
    }

    @Test
    fun `a refused text write reports false and drops nothing`() = runBlocking {
        val reader = FakeReader()
        val forms = FakeForms()
        forms.refuseWrites = true
        val document = open(reader, FakeAnnots(), forms)
        assertThat(document.setText(page = 0, id = 12, text = "x")).isFalse()
        assertThat(reader.dropped).isEmpty()
    }

    @Test
    fun `a choice is written with each of its values`() = runBlocking {
        val forms = FakeForms()
        val document = open(FakeReader(), FakeAnnots(), forms)
        assertThat(document.setChoice(page = 1, id = 4, values = listOf("Blue", "Red"))).isTrue()
        assertThat(forms.calls).containsExactly("choice:1:4:Blue|Red")
    }

    @Test
    fun `a check box is ticked and cleared through the native side`() = runBlocking {
        val forms = FakeForms()
        val document = open(FakeReader(), FakeAnnots(), forms)
        assertThat(document.setChecked(page = 0, id = 7, checked = true)).isTrue()
        assertThat(document.setChecked(page = 0, id = 7, checked = false)).isTrue()
        assertThat(forms.calls).containsExactly("checked:0:7:true", "checked:0:7:false").inOrder()
    }

    @Test
    fun `a page whose widgets change drops its display list, and no other`() = runBlocking {
        val reader = FakeReader()
        val document = open(reader, FakeAnnots(), FakeForms())
        document.record(0)
        document.record(1)
        document.setText(page = 0, id = 12, text = "x")
        assertThat(reader.dropped.map { reader.pageOfList[it] }).containsExactly(0)
    }

    @Test
    fun `a check box change drops its page's display list too`() = runBlocking {
        val reader = FakeReader()
        val document = open(reader, FakeAnnots(), FakeForms())
        document.record(1)
        document.setChecked(page = 1, id = 7, checked = true)
        assertThat(reader.dropped.map { reader.pageOfList[it] }).containsExactly(1)
    }

    @Test
    fun `a refused check box change drops nothing`() = runBlocking {
        val reader = FakeReader()
        val forms = FakeForms()
        forms.refuseWrites = true
        val document = open(reader, FakeAnnots(), forms)
        document.record(0)
        assertThat(document.setChecked(page = 0, id = 7, checked = true)).isFalse()
        assertThat(reader.dropped).isEmpty()
    }

    @Test
    fun `reset clears the form and drops every display list`() = runBlocking {
        val reader = FakeReader()
        val forms = FakeForms()
        val document = open(reader, FakeAnnots(), forms)
        document.record(0)
        document.record(1)
        assertThat(document.reset()).isTrue()
        assertThat(forms.calls).containsExactly("reset")
        assertThat(reader.dropped).hasSize(2)
    }

    @Test
    fun `flattening writes to the destination's path and drops every display list`() = runBlocking {
        val reader = FakeReader()
        val forms = FakeForms()
        val document = open(reader, FakeAnnots(), forms)
        document.record(0)
        val destination = File("flat.pdf")
        assertThat(document.flattenInto(destination)).isTrue()
        assertThat(forms.flattened).containsExactly(destination.absolutePath)
        assertThat(reader.dropped).hasSize(1)
    }

    @Test
    fun `a save writes incrementally into the file the document was opened from`() = runBlocking {
        val annots = FakeAnnots(dirty = true)
        val document = open(FakeReader(), annots, FakeForms())
        assertThat(document.save()).isTrue()
        assertThat(annots.savedTo).containsExactly(file.absolutePath)
    }

    @Test
    fun `a save with nothing to write reports false and writes nothing`() = runBlocking {
        val annots = FakeAnnots(dirty = false)
        val document = open(FakeReader(), annots, FakeForms())
        assertThat(document.save()).isFalse()
        assertThat(annots.savedTo).isEmpty()
    }

    @Test
    fun `a page outside the document is refused before the native side is asked`() {
        val forms = FakeForms()
        val document = open(FakeReader(), FakeAnnots(), forms)
        val refused = runCatching { runBlocking { document.fields(5) } }
        assertThat(refused.isFailure).isTrue()
        assertThat(forms.threads).isEmpty()
    }
}
