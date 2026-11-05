// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.drag

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream

/** The provider's address format and the copy it streams (FR-UX-014): what parses, what is refused, and what the bytes are. */
class DocumentDragProviderTest {
    @Test
    fun `a document address is doc, the document id, then the token`() {
        val path = DragOutPaths.pathOf(DragItem.Document("doc-1"), "tok")

        assertThat(path).containsExactly("doc", "doc-1", "tok").inOrder()
        assertThat(DragOutPaths.parse(path)).isEqualTo(DragOutPaths.Parsed(DragItem.Document("doc-1"), "tok"))
    }

    @Test
    fun `a page address is page, the document id, the page id, then the token`() {
        val path = DragOutPaths.pathOf(DragItem.Page("doc-1", "page-2"), "tok")

        assertThat(path).containsExactly("page", "doc-1", "page-2", "tok").inOrder()
        assertThat(DragOutPaths.parse(path)).isEqualTo(DragOutPaths.Parsed(DragItem.Page("doc-1", "page-2"), "tok"))
    }

    @Test
    fun `an address of the wrong shape is not one of ours`() {
        assertThat(DragOutPaths.parse(listOf("doc", "doc-1"))).isNull()
        assertThat(DragOutPaths.parse(listOf("doc", "doc-1", "tok", "extra"))).isNull()
        assertThat(DragOutPaths.parse(listOf("page", "doc-1", "tok"))).isNull()
        assertThat(DragOutPaths.parse(listOf("files", "doc-1", "tok"))).isNull()
        assertThat(DragOutPaths.parse(emptyList())).isNull()
    }

    @Test
    fun `an address with an empty id or an empty token is refused`() {
        assertThat(DragOutPaths.parse(listOf("doc", "", "tok"))).isNull()
        assertThat(DragOutPaths.parse(listOf("doc", "doc-1", " "))).isNull()
        assertThat(DragOutPaths.parse(listOf("page", "doc-1", "", "tok"))).isNull()
    }

    @Test
    fun `the authority suffix is the one the manifest declares`() {
        assertThat(DocumentDragProvider.AUTHORITY_SUFFIX).isEqualTo(".dragout")
    }

    @Test
    fun `the copy streams the file's bytes unchanged, and leaves the stream open`() {
        val source = File.createTempFile("drag", ".pdf").apply { writeBytes(byteArrayOf(0, 1, 2, 3, 127, -1)) }
        val sink = ByteArrayOutputStream()

        copyInto(source, sink)

        assertThat(sink.toByteArray()).isEqualTo(byteArrayOf(0, 1, 2, 3, 127, -1))
        source.delete()
    }

    @Test
    fun `copying a file that is gone fails rather than writing nothing`() {
        val missing = File("definitely-missing-drag-source.pdf")

        val failure = runCatching { copyInto(missing, ByteArrayOutputStream()) }.exceptionOrNull()

        assertThat(failure).isNotNull()
    }

    @Test
    fun `a whole copy closes the stream and reports no failure`() {
        val source = File.createTempFile("drag", ".pdf").apply { writeBytes(byteArrayOf(9, 8, 7)) }
        val closed = object : ByteArrayOutputStream() {
            var isClosed = false

            override fun close() {
                isClosed = true
                super.close()
            }
        }
        var reported: String? = null

        copyOrFail(source, closed) { reported = it }

        assertThat(reported).isNull()
        assertThat(closed.isClosed).isTrue()
        assertThat(closed.toByteArray()).isEqualTo(byteArrayOf(9, 8, 7))
        source.delete()
    }

    @Test
    fun `a copy that dies on an error reports that error instead of closing as whole`() {
        val source = File.createTempFile("drag", ".pdf").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val dying = object : OutputStream() {
            override fun write(b: Int) {
                throw OutOfMemoryError("drag copy ran out of memory")
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                throw OutOfMemoryError("drag copy ran out of memory")
            }
        }
        var reported: String? = null

        copyOrFail(source, dying) { reported = it }

        assertThat(reported).isEqualTo("drag copy ran out of memory")
        source.delete()
    }

    @Test
    fun `a copy of a missing file reports the failure with a reason`() {
        var reported: String? = null

        copyOrFail(File("definitely-missing-drag-source.pdf"), ByteArrayOutputStream()) { reported = it }

        assertThat(reported).isNotEmpty()
    }
}
