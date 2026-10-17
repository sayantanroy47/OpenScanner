// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.export

import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrWord
import kotlin.math.roundToInt

/**
 * One page to export: its recognition result, and the pixel size its boxes are measured in (the size of the image the
 * text was read from). [imageName] is the file the picture was saved as, when there is one; the sidecar names it.
 */
data class OcrExportPage(
    val result: OcrPageResult,
    val widthPx: Int,
    val heightPx: Int,
    val imageName: String = "",
)

/**
 * The hOCR export (M3 5.2, FR-OCR-015): a sidecar XHTML document with one `ocr_page` per page, each block a `ocr_carea`,
 * each paragraph a `ocr_par`, each line an `ocr_line` and each word an `ocrx_word` whose `title` carries its pixel box and
 * its confidence as `x_wconf`, the form hOCR 1.2 defines and the tools that read it expect.
 *
 * Words without a usable box are left out: a word with no place on the page cannot be a span with a box. Text is escaped,
 * so a quote or an ampersand in a recognised word cannot end an attribute or a tag.
 */
object HocrWriter {
    fun write(pages: List<OcrExportPage>, title: String = "OCR Results", system: String = "OpenScanner"): String {
        val out = StringBuilder(4096)
        // No DOCTYPE: an external DTD reference would make every reader fetch it, and the namespace is all a reader needs.
        out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        out.append("<html xmlns=\"http://www.w3.org/1999/xhtml\" xml:lang=\"en\" lang=\"en\">\n<head>\n")
        out.append("<title>").append(escape(title)).append("</title>\n")
        out.append("<meta http-equiv=\"Content-Type\" content=\"text/html;charset=utf-8\" />\n")
        out.append("<meta name='ocr-system' content='").append(escape(system)).append("' />\n")
        out.append("<meta name='ocr-capabilities' content='ocr_page ocr_carea ocr_par ocr_line ocrx_word' />\n")
        out.append("</head>\n<body>\n")
        pages.forEachIndexed { pageNumber, page -> writePage(out, page, pageNumber + 1) }
        out.append("</body>\n</html>\n")
        return out.toString()
    }

    private fun writePage(out: StringBuilder, page: OcrExportPage, number: Int) {
        val lang = escape(page.result.languageTag.ifBlank { "en" })
        out.append("<div class='ocr_page' id='page_").append(number)
            .append("' title='bbox 0 0 ").append(page.widthPx).append(' ').append(page.heightPx).append("'>\n")
        var blockNumber = 0
        for (block in page.result.lines.groupConsecutiveBy { it.blockIndex }) {
            val usable = block.flatMap { line -> line.words.filter { it.hasUsableBox } }
            if (usable.isEmpty()) continue
            blockNumber++
            val blockBox = boxOf(usable, page)
            out.append("<div class='ocr_carea' id='block_").append(number).append('_').append(blockNumber)
                .append("' title='").append(blockBox).append("'>\n")
            out.append("<p class='ocr_par' id='par_").append(number).append('_').append(blockNumber)
                .append("' lang='").append(lang).append("' title='").append(blockBox).append("'>\n")
            block.forEachIndexed { lineIndex, line -> writeLine(out, line, page, number, blockNumber, lineIndex + 1) }
            out.append("</p>\n</div>\n")
        }
        out.append("</div>\n")
    }

    private fun writeLine(out: StringBuilder, line: OcrLine, page: OcrExportPage, number: Int, block: Int, index: Int) {
        val words = line.words.filter { it.hasUsableBox }
        if (words.isEmpty()) return
        out.append("<span class='ocr_line' id='line_").append(number).append('_').append(block).append('_').append(index)
            .append("' title='").append(boxOf(words, page)).append("; baseline 0 0'>")
        words.forEachIndexed { wordIndex, word ->
            if (wordIndex > 0) out.append(' ')
            val confidence = (word.confidence.coerceIn(0f, 1f) * 100).roundToInt()
            out.append("<span class='ocrx_word' id='word_").append(number).append('_').append(block).append('_')
                .append(index).append('_').append(wordIndex + 1)
                .append("' title='").append(boxOf(listOf(word), page)).append("; x_wconf ").append(confidence)
                .append("'>").append(escape(word.text)).append("</span>")
        }
        out.append("</span>\n")
    }

    private fun boxOf(words: List<OcrWord>, page: OcrExportPage): String {
        val boxes = words.map { it.bounds }
        val left = boxes.minOf { it[0] }
        val top = boxes.minOf { it[1] }
        val right = boxes.maxOf { it[2] }
        val bottom = boxes.maxOf { it[3] }
        return "bbox ${px(left, page.widthPx)} ${px(top, page.heightPx)} ${px(right, page.widthPx)} ${px(bottom, page.heightPx)}"
    }
}

/**
 * The ALTO XML export (M3 5.2, FR-OCR-015), version 4 of the Library of Congress schema: a `Description`, empty `Styles`, and
 * a `Layout` of `Page`s, each with a `PrintSpace` holding the page's `TextBlock`s, `TextLine`s and `String`s. A `String`
 * has its recognised text as `CONTENT` and its confidence as `WC`; a space between two words is an `SP`.
 *
 * Positions are whole pixels of the image the text was read from, as the schema's `nonNegativeInteger` positions require.
 */
object AltoWriter {
    const val NAMESPACE: String = "http://www.loc.gov/standards/alto/ns-v4#"

    fun write(pages: List<OcrExportPage>, softwareVersion: String = "", software: String = "OpenScanner"): String {
        val out = StringBuilder(4096)
        out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        out.append("<alto xmlns=\"").append(NAMESPACE).append("\" ")
        out.append("xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" ")
        out.append("xsi:schemaLocation=\"").append(NAMESPACE).append(" http://www.loc.gov/alto/v4/alto-4-0.xsd\">\n")
        out.append("<Description>\n<MeasurementUnit>pixel</MeasurementUnit>\n")
        pages.firstOrNull { it.imageName.isNotBlank() }?.let {
            out.append("<sourceImageInformation><fileName>").append(escape(it.imageName)).append("</fileName></sourceImageInformation>\n")
        }
        out.append("<OCRProcessing ID=\"OCR_1\"><ocrProcessingStep><processingSoftware>")
        out.append("<softwareName>").append(escape(software)).append("</softwareName>")
        out.append("<softwareVersion>").append(escape(softwareVersion)).append("</softwareVersion>")
        out.append("</processingSoftware></ocrProcessingStep></OCRProcessing>\n")
        out.append("</Description>\n<Styles/>\n<Layout>\n")
        pages.forEachIndexed { index, page -> writePage(out, page, index + 1) }
        out.append("</Layout>\n</alto>\n")
        return out.toString()
    }

    private fun writePage(out: StringBuilder, page: OcrExportPage, number: Int) {
        out.append("<Page ID=\"P").append(number).append("\" PHYSICAL_IMG_NR=\"").append(number)
            .append("\" WIDTH=\"").append(page.widthPx).append("\" HEIGHT=\"").append(page.heightPx)
            .append("\" PROCESSING=\"OCR_1\">\n")
        out.append("<PrintSpace HPOS=\"0\" VPOS=\"0\" WIDTH=\"").append(page.widthPx)
            .append("\" HEIGHT=\"").append(page.heightPx).append("\">\n")
        var blockNumber = 0
        for (block in page.result.lines.groupConsecutiveBy { it.blockIndex }) {
            val lines = block.map { line -> line.words.filter { it.hasUsableBox } }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) continue
            blockNumber++
            val blockWords = lines.flatten()
            out.append("<TextBlock ID=\"B").append(number).append('_').append(blockNumber).append('"')
            out.append(geometry(blockWords, page)).append(">\n")
            lines.forEachIndexed { lineIndex, words ->
                out.append("<TextLine ID=\"L").append(number).append('_').append(blockNumber).append('_')
                    .append(lineIndex + 1).append('"').append(geometry(words, page)).append(">\n")
                words.forEachIndexed { wordIndex, word ->
                    if (wordIndex > 0) out.append("<SP/>\n")
                    out.append("<String ID=\"W").append(number).append('_').append(blockNumber).append('_')
                        .append(lineIndex + 1).append('_').append(wordIndex + 1).append('"')
                        .append(" CONTENT=\"").append(escape(word.text)).append('"')
                        .append(geometry(listOf(word), page))
                        .append(" WC=\"").append(String.format(java.util.Locale.US, "%.2f", word.confidence.coerceIn(0f, 1f)))
                        .append("\"/>\n")
                }
                out.append("</TextLine>\n")
            }
            out.append("</TextBlock>\n")
        }
        out.append("</PrintSpace>\n</Page>\n")
    }

    /** The HPOS, VPOS, WIDTH and HEIGHT attributes of the box around [words]. */
    private fun geometry(words: List<OcrWord>, page: OcrExportPage): String {
        val boxes = words.map { it.bounds }
        val left = px(boxes.minOf { it[0] }, page.widthPx)
        val top = px(boxes.minOf { it[1] }, page.heightPx)
        val right = px(boxes.maxOf { it[2] }, page.widthPx)
        val bottom = px(boxes.maxOf { it[3] }, page.heightPx)
        return " HPOS=\"$left\" VPOS=\"$top\" WIDTH=\"${(right - left).coerceAtLeast(0)}\" HEIGHT=\"${(bottom - top).coerceAtLeast(0)}\""
    }
}

/** A fraction of a page turned into whole pixels, never negative. */
private fun px(fraction: Float, size: Int): Int = (fraction * size).roundToInt().coerceIn(0, size)

/** Runs of consecutive lines that share a key; order is kept, and a key that comes back later starts a new run. */
private fun <K> List<OcrLine>.groupConsecutiveBy(key: (OcrLine) -> K): List<List<OcrLine>> {
    val runs = ArrayList<MutableList<OcrLine>>()
    var previous: K? = null
    for (line in this) {
        val k = key(line)
        if (runs.isEmpty() || k != previous) runs.add(mutableListOf())
        runs.last().add(line)
        previous = k
    }
    return runs
}

/** XML text and attribute escaping, quotes included, so a recognised word can never end an attribute. */
internal fun escape(text: String): String {
    val out = StringBuilder(text.length)
    for (c in text) {
        when (c) {
            '&' -> out.append("&amp;")
            '<' -> out.append("&lt;")
            '>' -> out.append("&gt;")
            '"' -> out.append("&quot;")
            '\'' -> out.append("&apos;")
            else -> if (c.code < 0x20 && c != '\t' && c != '\n' && c != '\r') out.append(' ') else out.append(c)
        }
    }
    return out.toString()
}
