// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfWord
import app.openscanner.engine.pdf.PdfWriteResult
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.assertTrue

/**
 * Writes the export corpus for the interop lane (M1 1.11-13).
 *
 * The PDFs are made here, on the device, by the real writer; `tools/interop/run.py` pulls them and gives them to readers
 * that are not ours - pdf.js (text with its positions) and, where installed, `qpdf --check` and `mutool`. The manifest
 * beside them says what each file must contain, so the checker needs no knowledge of how they were made.
 *
 * Nothing is asserted about the readers here: this test only has to produce the files and the manifest.
 */
@RunWith(AndroidJUnit4::class)
class InteropCorpusTest {
    private class Entry(val file: String, val pages: List<Pair<PdfPageImage, List<PdfWord>>>)

    private fun page(): ByteArray {
        val bitmap = createBitmap(600, 800)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint().apply { color = Color.rgb(30, 30, 30) }
        for (line in 0 until 12) canvas.drawRect(60f, 80f + line * 50f, 540f, 90f + line * 50f, paint)
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    }

    private fun jpegPage() = PdfPageImage.Jpeg(page(), 600, 800, widthPt = 300f, heightPt = 400f)

    private fun bilevelPage(): PdfPageImage.Bilevel {
        val width = 1000
        val height = 1400
        val stride = (width + 7) / 8
        val bits = ByteArray(stride * height) { 0xFF.toByte() }
        for (row in 0 until height step 60) {
            for (r in row until minOf(row + 8, height)) {
                for (column in 100 until 900) {
                    val at = r * stride + column / 8
                    bits[at] = (bits[at].toInt() and (0x80 shr (column % 8)).inv()).toByte()
                }
            }
        }
        return PdfPageImage.Bilevel(bits, width, height, widthPt = 500f, heightPt = 700f)
    }

    private val latin = listOf(
        PdfWord("Invoice", 0.10f, 0.08f, 0.32f, 0.11f),
        PdfWord("number", 0.35f, 0.08f, 0.55f, 0.11f),
        PdfWord("4471", 0.58f, 0.08f, 0.72f, 0.11f),
        PdfWord("Total", 0.10f, 0.20f, 0.25f, 0.23f),
        PdfWord("due:", 0.28f, 0.20f, 0.40f, 0.23f),
        PdfWord("€120,00", 0.43f, 0.20f, 0.70f, 0.23f),
    )

    private val scripts = listOf(
        PdfWord("Café", 0.10f, 0.08f, 0.30f, 0.11f),
        PdfWord("Привет", 0.35f, 0.08f, 0.65f, 0.12f),
        PdfWord("日本語", 0.10f, 0.25f, 0.40f, 0.30f),
        PdfWord("مرحبا", 0.50f, 0.25f, 0.80f, 0.29f),
        PdfWord("नमस्ते", 0.10f, 0.40f, 0.45f, 0.44f),
    )

    @Test
    fun writesTheCorpusAndItsManifest() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = File(context.getExternalFilesDir(null), "interop").apply {
            deleteRecursively()
            mkdirs()
        }
        val entries = listOf(
            Entry("latin.pdf", listOf(jpegPage() to latin)),
            Entry("scripts.pdf", listOf(jpegPage() to scripts)),
            Entry("bilevel.pdf", listOf(bilevelPage() to latin)),
            Entry("three-pages.pdf", listOf(jpegPage() to latin, bilevelPage() to emptyList(), jpegPage() to scripts)),
        )
        val exporter = MuPdfExporter(TestDispatchers(eager = true))
        val manifest = StringBuilder("{\n  \"files\": [\n")
        entries.forEachIndexed { index, entry ->
            val target = File(folder, entry.file)
            val images = entry.pages.map { it.first }
            val result =
                runBlocking { exporter.write(target.absolutePath, entry.file, images, entry.pages.map { it.second }) }
            assertTrue(result is PdfWriteResult.Written, "could not write ${entry.file}: $result")
            manifest.append("    {\"file\": \"${entry.file}\", \"pages\": [\n")
            entry.pages.forEachIndexed { p, (image, words) ->
                manifest.append("      {\"widthPt\": ${image.widthPt}, \"heightPt\": ${image.heightPt}, \"words\": [")
                manifest.append(
                    words.joinToString(", ") { w ->
                        "{\"text\": \"${escape(w.text)}\", \"box\": [${w.left}, ${w.top}, ${w.right}, ${w.bottom}]}"
                    },
                )
                manifest.append("]}").append(if (p < entry.pages.lastIndex) ",\n" else "\n")
            }
            manifest.append("    ]}").append(if (index < entries.lastIndex) ",\n" else "\n")
        }
        manifest.append("  ]\n}\n")
        File(folder, "manifest.json").writeText(manifest.toString(), Charsets.UTF_8)
        assertTrue(File(folder, "three-pages.pdf").length() > 0)
        // The test app is uninstalled when the run ends, taking its files with it, so the corpus is copied to where the
        // shell can still read it (`run.py` pulls it from there).
        val shell = InstrumentationRegistry.getInstrumentation().uiAutomation
        // Each command is read to its end before the next starts: a shell command runs asynchronously, and the two could
        // otherwise run in either order.
        shell.executeShellCommand("rm -rf $SHARED").use { drain(it.fileDescriptor) }
        shell.executeShellCommand("cp -r ${folder.absolutePath} $SHARED").use { drain(it.fileDescriptor) }
    }

    private fun drain(descriptor: java.io.FileDescriptor) {
        java.io.FileInputStream(descriptor).use { it.readBytes() }
    }

    private companion object {
        const val SHARED = "/data/local/tmp/os-interop"
    }

    private fun escape(text: String) = text.replace("\\", "\\\\").replace("\"", "\\\"")
}
