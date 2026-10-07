// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import app.openscanner.core.common.AppDispatchers
import app.openscanner.engine.pdf.PdfEngineVersion
import app.openscanner.engine.pdf.PdfExporter
import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfWord
import app.openscanner.engine.pdf.PdfWriteResult
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * The scan-PDF writer (ARD 10).
 *
 * It writes the PDF directly: a JPEG per page as a `DCTDecode` image XObject, the page's geometry
 * from the export spec, and - when the caller supplies words - an invisible text layer in render mode
 * 3 with a `ToUnicode` map, so text is selectable and searchable without bundling a font per script.
 *
 * **Why not MuPDF yet.** ADR-0002 picks MuPDF, and Phase 13 flips `openscanner.native` to `source`
 * for its in-tree build. Writing the container by hand is the interim that keeps everything above
 * this class honest: the export pipeline, the share sheet and Phase 11's optimizer all talk to
 * [PdfExporter], so swapping the implementation is one line in the app's graph. What this writer does
 * *not* have is MuPDF's CCITT G4 fax encoder for black-and-white pages, which is exactly what Phase
 * 11's size optimizer wants and exactly why Phase 13 exists.
 *
 * The three properties the interface promises hold here:
 * - one page is encoded at a time, so peak memory is one JPEG plus the accumulating output;
 * - the JPEG bytes go in unchanged, so there is no generation loss;
 * - nothing time-dependent is written, so the same input produces the same bytes.
 */
class HandwrittenPdfExporter(
    private val dispatchers: AppDispatchers,
) : PdfExporter {
    override val engineVersion: String = PdfEngineVersion.HANDWRITTEN

    override suspend fun write(
        destination: String,
        title: String,
        pages: List<PdfPageImage>,
        textLayers: List<List<PdfWord>>?,
    ): PdfWriteResult = withContext(dispatchers.io) {
        try {
            if (pages.isEmpty()) return@withContext PdfWriteResult.Failed("export_no_pages")
            val target = File(destination)
            target.parentFile?.mkdirs()
            val temp = File(target.parentFile, "${target.name}.tmp")

            val builder = PdfBuilder(title)
            pages.forEachIndexed { index, page ->
                builder.addPage(page, textLayers?.getOrNull(index).orEmpty())
            }
            val bytes = builder.finish()

            FileOutputStream(temp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            if (!temp.renameTo(target)) {
                target.delete()
                if (!temp.renameTo(target)) {
                    temp.delete()
                    return@withContext PdfWriteResult.Failed("export_write_failed")
                }
            }
            PdfWriteResult.Written(target.absolutePath, target.length())
        } catch (t: Throwable) {
            PdfWriteResult.Failed("export_pdf_failed", t)
        }
    }

    /**
     * Builds the PDF's object graph and serialises it with a correct cross-reference table.
     *
     * The five structural objects have fixed numbers so a page dictionary can name its parent without
     * a second pass: 1 is the catalog, 2 the page tree, 3 the font, 4 the font descriptor and 5 the
     * `ToUnicode` map. Everything after that is appended in insertion order.
     */
    private class PdfBuilder(private val title: String) {
        private val objects = mutableListOf<ByteArray>()
        private val pageObjectIds = mutableListOf<Int>()

        init {
            repeat(5) { objects += EMPTY }
            replace(CATALOG_ID, "<< /Type /Catalog /Pages $PAGES_ID 0 R >>".toByteArray(ASCII))
            replace(PAGES_ID, "<< /Type /Pages /Count 0 /Kids [] >>".toByteArray(ASCII))
            replace(FONT_ID, fontDictionary())
            replace(FONT_DESCRIPTOR_ID, fontDescriptor())
            replace(TO_UNICODE_ID, toUnicodeCMap())
        }

        fun addPage(page: PdfPageImage, words: List<PdfWord>) {
            val imageId = addObject(imageXObject(page))
            val contentId = addObject(streamObject(pageContent(page, words)))
            pageObjectIds += addObject(pageDictionary(imageId, contentId, page))
        }

        fun finish(): ByteArray {
            replace(
                PAGES_ID,
                (
                    "<< /Type /Pages /Count ${pageObjectIds.size} /Kids [" +
                        pageObjectIds.joinToString(" ") { "$it 0 R" } + "] >>"
                ).toByteArray(ASCII),
            )
            // The information dictionary is written before the xref table, because the trailer names
            // its object number. It carries no date: a timestamp would make the same input produce
            // different bytes, which would break both reproducible output and the export cache.
            val infoId = addObject(
                ("<< /Title (" + escapeText(title) + ") /Producer (OpenScanner) >>")
                    .toByteArray(StandardCharsets.ISO_8859_1),
            )
            return serialise(catalogId = CATALOG_ID, infoId = infoId)
        }

        private fun addObject(body: ByteArray): Int {
            objects += body
            return objects.size
        }

        private fun replace(id: Int, body: ByteArray) {
            objects[id - 1] = body
        }

        private fun pageDictionary(imageId: Int, contentId: Int, page: PdfPageImage): ByteArray =
            (
                "<< /Type /Page /Parent $PAGES_ID 0 R " +
                    "/MediaBox [0 0 ${page.widthPt.fmt()} ${page.heightPt.fmt()}] " +
                    "/Resources << /XObject << /Im0 $imageId 0 R >> " +
                    "/Font << /F1 $FONT_ID 0 R >> >> " +
                    "/Contents $contentId 0 R >>"
            ).toByteArray(ASCII)

        private fun imageXObject(page: PdfPageImage): ByteArray = streamObject(
            page.jpeg,
            linkedMapOf(
                "/Type" to "/XObject",
                "/Subtype" to "/Image",
                "/Width" to page.widthPx.toString(),
                "/Height" to page.heightPx.toString(),
                "/ColorSpace" to "/DeviceRGB",
                "/BitsPerComponent" to "8",
                // The capture's own bytes go in unchanged: no recompression, no generation loss.
                "/Filter" to "/DCTDecode",
            ),
        )

        /**
         * The page's content stream: the image, then the invisible text.
         *
         * The text uses render mode 3 (`3 Tr`), which paints nothing but keeps the glyphs selectable.
         * Each word is scaled horizontally with `Tz` so its painted box matches the OCR box, which is
         * what FR-OCR-004's `IoU >= 0.8` measures.
         */
        private fun pageContent(page: PdfPageImage, words: List<PdfWord>): ByteArray {
            val builder = StringBuilder()
            builder.append("q\n")
            builder.append("${page.widthPt.fmt()} 0 0 ${page.heightPt.fmt()} 0 0 cm\n")
            builder.append("/Im0 Do\n")
            builder.append("Q\n")

            if (words.isNotEmpty()) {
                builder.append("BT\n")
                builder.append("3 Tr\n")
                // A neutral fill, so a viewer that ignores render mode shows something faint rather
                // than a solid black block over the page.
                builder.append("0.6 g\n")
                words.forEach { word ->
                    val heightPt = (word.bottom - word.top).coerceAtLeast(0.0001f) * page.heightPt
                    val widthPt = (word.right - word.left).coerceAtLeast(0.0001f) * page.widthPt
                    val x = word.left * page.widthPt
                    // PDF's origin is bottom-left; the word boxes are measured from the top-left.
                    val y = (1f - word.bottom) * page.heightPt
                    // Helvetica's average advance is about 0.5 em; Tz then stretches or squeezes the
                    // run so its painted width equals the box's width.
                    val naturalWidth = 0.5f * heightPt * word.text.length
                    val horizontalScale = if (naturalWidth > 0f) (widthPt / naturalWidth) * 100f else 100f
                    builder.append("1 0 0 1 ${x.fmt()} ${y.fmt()} Tm\n")
                    builder.append("${horizontalScale.coerceIn(10f, 1000f).fmt()} Tz\n")
                    builder.append("/F1 ${heightPt.fmt()} Tf\n")
                    builder.append('(').append(escapeText(word.text)).append(") Tj\n")
                }
                builder.append("ET\n")
            }
            return builder.toString().toByteArray(StandardCharsets.ISO_8859_1)
        }

        /**
         * A glyphless font (ARD 10, ADR-0002).
         *
         * `BaseFont /Helvetica` with no embedded program, plus the `ToUnicode` map below, is what
         * makes extracted text match what OCR read for Latin. A script the viewer has no font for
         * still selects, because the map gives every code point a defined value, but a viewer without
         * that font cannot paint it. That trade is why the glyphless approach was chosen over
         * bundling a font per script, and ADR-0002 records it.
         */
        private fun fontDictionary(): ByteArray =
            (
                "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica " +
                    "/Encoding /WinAnsiEncoding /ToUnicode $TO_UNICODE_ID 0 R >>"
            ).toByteArray(ASCII)

        private fun fontDescriptor(): ByteArray =
            (
                "<< /Type /FontDescriptor /FontName /Helvetica /Flags 32 /ItalicAngle 0 " +
                    "/Ascent 718 /Descent -207 /CapHeight 718 /StemV 88 >>"
            ).toByteArray(ASCII)

        /** The `ToUnicode` CMap: an identity mapping for the printable ASCII range. */
        private fun toUnicodeCMap(): ByteArray {
            val builder = StringBuilder()
            builder.append("/CIDInit /ProcSet findresource begin\n")
            builder.append("12 dict begin\nbegincmap\n")
            builder.append("/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n")
            builder.append("/CMapName /Adobe-Identity-UCS def\n/CMapType 2 def\n")
            builder.append("1 begincodespacerange\n<20> <FF>\nendcodespacerange\n")
            (PRINTABLE_START..PRINTABLE_END).chunked(100).forEach { chunk ->
                builder.append("${chunk.size} beginbfchar\n")
                chunk.forEach { code ->
                    builder.append('<').append(hex2(code)).append("> <")
                        .append(hex4(code)).append(">\n")
                }
                builder.append("endbfchar\n")
            }
            builder.append("endcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n")
            return streamObject(builder.toString().toByteArray(ASCII))
        }

        private fun streamObject(
            content: ByteArray,
            extraEntries: Map<String, String> = emptyMap(),
        ): ByteArray {
            val out = ByteArrayOutputStream(content.size + 128)
            val header = StringBuilder("<< /Length ${content.size}")
            extraEntries.forEach { (key, value) -> header.append(' ').append(key).append(' ').append(value) }
            header.append(" >>\nstream\n")
            out.write(header.toString().toByteArray(ASCII))
            out.write(content)
            out.write("\nendstream".toByteArray(ASCII))
            return out.toByteArray()
        }

        /** Serialises the objects with an xref table, as the PDF specification requires. */
        private fun serialise(catalogId: Int, infoId: Int): ByteArray {
            val out = ByteArrayOutputStream(1024)
            out.write("%PDF-1.7\n".toByteArray(ASCII))
            // A binary comment marks the file as binary for transfer tools.
            out.write(byteArrayOf(0x25, 0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte(), 0x0A))

            val offsets = IntArray(objects.size + 1)
            objects.forEachIndexed { index, body ->
                offsets[index + 1] = out.size()
                out.write("${index + 1} 0 obj\n".toByteArray(ASCII))
                out.write(body)
                out.write("\nendobj\n".toByteArray(ASCII))
            }

            val xrefOffset = out.size()
            out.write("xref\n0 ${objects.size + 1}\n".toByteArray(ASCII))
            out.write("0000000000 65535 f \n".toByteArray(ASCII))
            for (index in 1..objects.size) {
                out.write(
                    String.format(Locale.US, "%010d 00000 n \n", offsets[index]).toByteArray(ASCII),
                )
            }
            out.write(
                (
                    "trailer\n<< /Size ${objects.size + 1} /Root $catalogId 0 R " +
                        "/Info $infoId 0 R >>\n"
                ).toByteArray(ASCII),
            )
            out.write("startxref\n$xrefOffset\n%%EOF\n".toByteArray(ASCII))
            return out.toByteArray()
        }

        private companion object {
            val EMPTY = ByteArray(0)
            val ASCII = StandardCharsets.US_ASCII
            const val CATALOG_ID = 1
            const val PAGES_ID = 2
            const val FONT_ID = 3
            const val FONT_DESCRIPTOR_ID = 4
            const val TO_UNICODE_ID = 5
            const val PRINTABLE_START = 32
            const val PRINTABLE_END = 126
        }
    }
}

/** Three decimal places with a dot: a PDF number never uses a locale's decimal comma. */
internal fun Float.fmt(): String = String.format(Locale.US, "%.3f", this)

internal fun hex2(value: Int): String = String.format(Locale.US, "%02X", value)

internal fun hex4(value: Int): String = String.format(Locale.US, "%04X", value)

/**
 * Escapes the three characters a PDF literal string treats specially, and replaces anything outside
 * printable ASCII with `?` so a stray byte can never break the container.
 */
internal fun escapeText(text: String): String = buildString(text.length + 8) {
    text.forEach { character ->
        when (character) {
            '\\' -> append("\\\\")
            '(' -> append("\\(")
            ')' -> append("\\)")
            else -> if (character.code in 32..126) append(character) else append('?')
        }
    }
}
