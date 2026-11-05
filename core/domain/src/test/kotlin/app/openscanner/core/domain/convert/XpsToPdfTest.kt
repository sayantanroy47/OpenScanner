// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.pdf.PdfConversionResult
import app.openscanner.engine.pdf.PdfDocumentConverter
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.assertFailsWith

/**
 * The XPS conversion (FR-CNV-011): the format the engine is asked for follows the file's own extension, the engine's result is
 * what the caller gets, and a document the engine cannot read is reported as unreadable. The engine is a fake that records its calls.
 */
class XpsToPdfTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val dispatchers = TestDispatchers(eager = true)

    private class RecordingConverter(private val result: PdfConversionResult) : PdfDocumentConverter {
        val calls = mutableListOf<List<String>>()

        override suspend fun convert(source: String, format: String, destination: String, title: String): PdfConversionResult {
            calls += listOf(source, format, destination, title)
            return result
        }
    }

    @Test
    fun `an XPS file is read with the XPS format and its page count comes back`() = runTest {
        val converter = RecordingConverter(PdfConversionResult.Converted("/out/a.pdf", 3))
        val source = File(temp.root, "report.xps").apply { writeBytes(byteArrayOf(0x50, 0x4B)) }
        val destination = File(temp.root, "out/report.pdf")

        val made = XpsToPdf(converter, dispatchers).convert(source, "report", destination)

        assertThat(made.path).isEqualTo("/out/a.pdf")
        assertThat(made.pageCount).isEqualTo(3)
        assertThat(converter.calls).containsExactly(
            listOf(source.absolutePath, ".xps", destination.absolutePath, "report"),
        )
    }

    @Test
    fun `a conversion the engine fails leaves no file at the destination`() = runTest {
        val partial = object : PdfDocumentConverter {
            override suspend fun convert(source: String, format: String, destination: String, title: String): PdfConversionResult {
                File(destination).writeBytes(byteArrayOf(1, 2, 3))
                return PdfConversionResult.Failed("broken")
            }
        }
        val source = File(temp.root, "broken.xps").apply { writeBytes(byteArrayOf(0x50, 0x4B)) }
        val destination = File(temp.root, "out/broken.pdf")

        assertFailsWith<ConversionException> { XpsToPdf(partial, dispatchers).convert(source, "broken", destination) }

        assertThat(destination.exists()).isFalse()
    }

    @Test
    fun `an OXPS file is read with the OXPS format`() = runTest {
        val converter = RecordingConverter(PdfConversionResult.Converted("/out/b.pdf", 1))
        val source = File(temp.root, "scan.oxps").apply { writeBytes(byteArrayOf(0x50, 0x4B)) }

        XpsToPdf(converter, dispatchers).convert(source, "scan", File(temp.root, "scan.pdf"))

        assertThat(converter.calls.single()[1]).isEqualTo(".oxps")
    }

    @Test
    fun `the extension is matched in any case`() = runTest {
        val converter = RecordingConverter(PdfConversionResult.Converted("/out/c.pdf", 1))
        val source = File(temp.root, "SCAN.OXPS")

        XpsToPdf(converter, dispatchers).convert(source, "scan", File(temp.root, "scan.pdf"))

        assertThat(converter.calls.single()[1]).isEqualTo(".oxps")
    }

    @Test
    fun `a file with no XPS extension is still read as XPS`() = runTest {
        val converter = RecordingConverter(PdfConversionResult.Converted("/out/d.pdf", 2))
        val source = File(temp.root, "content.bin")

        XpsToPdf(converter, dispatchers).convert(source, "content", File(temp.root, "content.pdf"))

        assertThat(converter.calls.single()[1]).isEqualTo(".xps")
    }

    @Test
    fun `the folder of the destination is made when it is missing`() = runTest {
        val converter = RecordingConverter(PdfConversionResult.Converted("/out/e.pdf", 1))
        val destination = File(temp.root, "deep/er/out.pdf")

        XpsToPdf(converter, dispatchers).convert(File(temp.root, "a.xps"), "a", destination)

        assertThat(destination.parentFile!!.isDirectory).isTrue()
    }

    @Test
    fun `a document the engine cannot read is reported as unreadable`() = runTest {
        val converter = RecordingConverter(PdfConversionResult.Failed("the document has no pages"))

        val failure = assertFailsWith<ConversionException> {
            XpsToPdf(converter, dispatchers).convert(File(temp.root, "bad.xps"), "bad", File(temp.root, "bad.pdf"))
        }

        assertThat(failure.failure).isEqualTo(ConversionFailure.UNREADABLE_FILE)
    }

    @Test
    fun `the engine is called once per conversion`() = runTest {
        val converter = RecordingConverter(PdfConversionResult.Converted("/out/f.pdf", 4))
        val xps = XpsToPdf(converter, dispatchers)

        xps.convert(File(temp.root, "one.xps"), "one", File(temp.root, "one.pdf"))
        xps.convert(File(temp.root, "two.xps"), "two", File(temp.root, "two.pdf"))

        assertThat(converter.calls).hasSize(2)
    }
}
