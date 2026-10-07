// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import app.openscanner.core.common.AppDispatchers
import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfWord
import app.openscanner.engine.pdf.PdfWriteResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The PDF writer's contract (ARD 10).
 *
 * The three promises in the interface are all checkable from the bytes themselves, which is what
 * makes them worth testing here rather than on a device:
 *
 * - the JPEG goes in unchanged, so a page cannot lose quality through a re-encode;
 * - the same input produces the same bytes, which is what export caching rests on;
 * - the container is structurally valid: header, page tree, one page object per input page, an xref
 *   table and a trailer whose `/Root` names the catalog.
 *
 * The interop corpus (`qpdf --check`, pdf.js, Acrobat) is a CI step, not a unit test: it needs the
 * tooling installed. This covers what can be checked in-process.
 */
class HandwrittenPdfExporterTest {
    @get:Rule
    val temp = TemporaryFolder()

    private class TestDispatchers : AppDispatchers {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
        override fun limited(name: String, parallelism: Int): CoroutineDispatcher = Dispatchers.Unconfined
    }

    private fun exporter() = HandwrittenPdfExporter(TestDispatchers())

    /** A minimal but real JPEG: SOI, a comment segment, EOI. Enough to be pass-through data. */
    private fun jpeg(marker: Byte = 0x01): ByteArray = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), // SOI
        0xFF.toByte(), 0xFE.toByte(), 0x00, 0x04, marker, marker, // COM segment
        0xFF.toByte(), 0xD9.toByte(), // EOI
    )

    private fun page(marker: Byte = 0x01) = PdfPageImage(
        jpeg = jpeg(marker),
        widthPx = 2480,
        heightPx = 3508,
        widthPt = 595.276f,
        heightPt = 841.890f,
    )

    @Test
    fun `writes a structurally valid single page PDF`() = runTest {
        val target = File(temp.newFolder(), "scan.pdf")

        val result = exporter().write(target.absolutePath, "Scan", listOf(page()))

        assertThat(result).isInstanceOf(PdfWriteResult.Written::class.java)
        val bytes = target.readBytes()
        val text = String(bytes, Charsets.ISO_8859_1)
        assertThat(text).startsWith("%PDF-1.7")
        assertThat(text).contains("/Type /Catalog /Pages 2 0 R")
        assertThat(text).contains("/Type /Pages /Count 1")
        assertThat(text).contains("/Type /Page /Parent 2 0 R")
        assertThat(text).contains("/Filter /DCTDecode")
        assertThat(text).contains("/MediaBox [0 0 595.276 841.890]")
        assertThat(text).contains("xref")
        assertThat(text).contains("trailer")
        assertThat(text).contains("/Root 1 0 R")
        assertThat(text).contains("%%EOF")
        // The trailer names the information dictionary, and it carries no timestamp.
        assertThat(text).contains("/Producer (OpenScanner)")
        assertThat(text).doesNotContain("/CreationDate")
    }

    @Test
    fun `embeds each page's JPEG bytes unchanged`() = runTest {
        val target = File(temp.newFolder(), "passthrough.pdf")
        val source = jpeg(0x42)

        exporter().write(target.absolutePath, "Scan", listOf(page(0x42)))

        // The exact byte sequence appears in the output: no recompression, no generation loss.
        assertThat(indexOfSubsequence(target.readBytes(), source)).isAtLeast(0)
    }

    @Test
    fun `is deterministic for identical input`() = runTest {
        val folder = temp.newFolder()
        val first = File(folder, "a.pdf")
        val second = File(folder, "b.pdf")

        exporter().write(first.absolutePath, "Scan", listOf(page(), page(0x02)))
        exporter().write(second.absolutePath, "Scan", listOf(page(), page(0x02)))

        assertThat(first.readBytes()).isEqualTo(second.readBytes())
    }

    @Test
    fun `writes one page object per input page and counts them`() = runTest {
        val target = File(temp.newFolder(), "three.pdf")

        exporter().write(
            target.absolutePath,
            "Three",
            listOf(page(0x01), page(0x02), page(0x03)),
        )

        val text = String(target.readBytes(), Charsets.ISO_8859_1)
        assertThat(text).contains("/Count 3")
        assertThat(Regex("/Type /Page /Parent").findAll(text).count()).isEqualTo(3)
        assertThat(Regex("/Filter /DCTDecode").findAll(text).count()).isEqualTo(3)
    }

    @Test
    fun `an invisible text layer carries the words`() = runTest {
        val target = File(temp.newFolder(), "text.pdf")
        val words = listOf(
            PdfWord("Invoice", left = 0.1f, top = 0.1f, right = 0.3f, bottom = 0.12f),
            PdfWord("Total", left = 0.1f, top = 0.2f, right = 0.25f, bottom = 0.22f),
        )

        exporter().write(target.absolutePath, "Scan", listOf(page()), listOf(words))

        val text = String(target.readBytes(), Charsets.ISO_8859_1)
        // Render mode 3 is what makes the layer invisible but selectable (FR-OCR-004).
        assertThat(text).contains("3 Tr")
        assertThat(text).contains("(Invoice) Tj")
        assertThat(text).contains("(Total) Tj")
        assertThat(text).contains("/ToUnicode 5 0 R")
        assertThat(text).contains("begincmap")
    }

    @Test
    fun `escaping keeps the content stream well formed`() = runTest {
        val target = File(temp.newFolder(), "escape.pdf")
        val words = listOf(
            PdfWord("a(b)c\\d", left = 0.1f, top = 0.1f, right = 0.5f, bottom = 0.2f),
        )

        exporter().write(target.absolutePath, "Scan (1)", listOf(page()), listOf(words))

        val text = String(target.readBytes(), Charsets.ISO_8859_1)
        assertThat(text).contains("(a\\(b\\)c\\\\d) Tj")
        assertThat(text).contains("/Title (Scan \\(1\\))")
    }

    @Test
    fun `an empty page list fails instead of writing an invalid file`() = runTest {
        val target = File(temp.newFolder(), "empty.pdf")

        val result = exporter().write(target.absolutePath, "Scan", emptyList())

        assertThat(result).isInstanceOf(PdfWriteResult.Failed::class.java)
        assertThat((result as PdfWriteResult.Failed).reasonKey).isEqualTo("export_no_pages")
        assertThat(target.exists()).isFalse()
    }

    @Test
    fun `the written file replaces an existing one atomically`() = runTest {
        val folder = temp.newFolder()
        val target = File(folder, "replace.pdf")
        target.writeBytes(byteArrayOf(1, 2, 3))

        exporter().write(target.absolutePath, "Scan", listOf(page()))

        assertThat(String(target.readBytes(), Charsets.ISO_8859_1)).startsWith("%PDF-1.7")
        // No temporary file is left beside the result.
        assertThat(folder.listFiles()?.map { it.name }).containsExactly("replace.pdf")
    }
}
/** The first position at which [needle] appears in [haystack], or -1. */
private fun indexOfSubsequence(haystack: ByteArray, needle: ByteArray): Int {
    if (needle.isEmpty() || needle.size > haystack.size) return -1
    outer@ for (start in 0..(haystack.size - needle.size)) {
        for (offset in needle.indices) {
            if (haystack[start + offset] != needle[offset]) continue@outer
        }
        return start
    }
    return -1
}
