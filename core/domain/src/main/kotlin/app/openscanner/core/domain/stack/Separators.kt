// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.stack

import app.openscanner.engine.imaging.LumaImage
import java.util.Locale

/**
 * What a captured page says about where documents begin and end (M1 1.16-03).
 *
 * @param separator the page is a separator sheet: it is not kept, and what follows is a new document.
 * @param asn an archive serial number read from an `ASN<digits>` label on the page. On a separator it is for the document
 *   that follows; on any other page it is for the document the page belongs to.
 * @param barcode any other code on the page, as read: the `{barcode}` of a file name.
 * @param barcodeFormat the symbology the reader reported for [barcode] (its `Symbology` name), or null when it did not say (FR-LIB-016).
 */
data class PageReading(
    val separator: Boolean = false,
    val asn: Long? = null,
    val barcode: String? = null,
    val barcodeFormat: String? = null,
)

/** Reads the separator marks, labels and codes out of what a page's barcodes and pixels held. */
object SeparatorReader {
    /** The text of the separator QR code OpenScanner prints. */
    const val SEPARATOR_PAYLOAD = "OS:SEP"

    private val ASN = Regex("""^ASN\s*0*(\d{1,15})$""", RegexOption.IGNORE_CASE)

    /**
     * [texts] are the codes decoded on the page; [patchT] says the page carries the patch-T bars (see [PatchT]).
     *
     * A code is the separator when it is exactly [SEPARATOR_PAYLOAD], or that followed by a colon and anything (so a sheet
     * can say who printed it); it is a label when it reads `ASN` and a number; anything else is a barcode for the file name.
     */
    fun read(texts: List<String>, patchT: Boolean = false, formats: Map<String, String> = emptyMap()): PageReading {
        var separator = patchT
        var asn: Long? = null
        var barcode: String? = null
        for (text in texts) {
            val trimmed = text.trim()
            when {
                trimmed == SEPARATOR_PAYLOAD || trimmed.startsWith("$SEPARATOR_PAYLOAD:") -> separator = true
                ASN.matches(trimmed) -> if (asn == null) asn = ASN.matchEntire(trimmed)!!.groupValues[1].toLong()
                trimmed.isNotEmpty() -> if (barcode == null) barcode = trimmed
            }
        }
        // The format is looked up by the same trimmed text the barcode was kept under.
        val format = barcode?.let { kept -> formats.entries.firstOrNull { it.key.trim() == kept }?.value }
        return PageReading(separator, asn, barcode, format)
    }

    /** The text an ASN label for [number] carries. */
    fun asnLabel(number: Long): String = String.format(Locale.ROOT, "ASN%05d", number)
}

/**
 * Detects the patch-T bars on a separator sheet (M1 1.16-03).
 *
 * zxing-cpp reads codes and has no patch codes, so this is ours - and it is OpenScanner's own pattern, drawn by
 * [SeparatorSheet] and read here: three solid black bars across the middle of the page near its top, each as thick as the
 * gap between them. It is not the Kodak patch code that a copier or a scanner's feeder prints, and sheets printed for
 * another system are not read.
 *
 * The test looks at the central band of the top quarter, row by row. A row is *dark* when nearly all of that band is dark.
 * The rows must make three runs, each of a similar thickness, with similar gaps, with white above and below. That is
 * strict enough that text, a table rule or a photograph's shadow does not pass, and loose enough to survive a photograph
 * taken a little off true.
 */
object PatchT {
    const val BARS = 3

    private const val BAND_FROM = 0.2f
    private const val BAND_TO = 0.8f
    private const val TOP_SHARE = 0.3f
    private const val DARK_LEVEL = 90
    private const val DARK_ROW_SHARE = 0.9f
    private const val RATIO_TOLERANCE = 0.45f

    /** The share of a row that may be dark and still be blank paper: a speck, not print. */
    private const val CLEAR_ROW_SHARE = 0.02f

    /** The rows either side of a bar that may be part of its edge, where a photograph is a little soft. */
    private const val EDGE_ROWS = 2

    fun detect(frame: LumaImage): Boolean {
        if (frame.width < MIN_EDGE || frame.height < MIN_EDGE) return false
        val rows = (frame.height * TOP_SHARE).toInt().coerceAtLeast(1)
        val left = (frame.width * BAND_FROM).toInt()
        val right = (frame.width * BAND_TO).toInt().coerceAtLeast(left + 1)
        val share = FloatArray(rows) { y ->
            var count = 0
            for (x in left until right) if (frame[x, y] < DARK_LEVEL) count++
            count.toFloat() / (right - left)
        }
        val dark = BooleanArray(rows) { share[it] >= DARK_ROW_SHARE }
        val runs = runsOf(dark)
        // Three dark runs, and nothing dark anywhere else in the top of the page.
        if (runs.size != BARS) return false
        val thickness = runs.map { it.last - it.first + 1 }
        val gaps = listOf(runs[1].first - runs[0].last - 1, runs[2].first - runs[1].last - 1)
        val unit = thickness.average()
        if (thickness.any { kotlin.math.abs(it - unit) > unit * RATIO_TOLERANCE }) return false
        if (gaps.any { kotlin.math.abs(it - unit) > unit * RATIO_TOLERANCE * 2 }) return false
        // The paper around the bars is blank: a row that is not part of a bar, or its edge, must be nearly white across the band. A
        // form's section headers look alike in every other respect, but there are lines of print above, between and below them.
        val beside = BooleanArray(rows)
        for (run in runs) {
            for (y in (run.first - EDGE_ROWS)..(run.last + EDGE_ROWS)) if (y in 0 until rows) beside[y] = true
        }
        return (0 until rows).all { beside[it] || share[it] <= CLEAR_ROW_SHARE }
    }

    private fun runsOf(flags: BooleanArray): List<IntRange> {
        val runs = ArrayList<IntRange>()
        var start = -1
        for (i in flags.indices) {
            if (flags[i] && start < 0) start = i
            if (!flags[i] && start >= 0) {
                runs += start until i
                start = -1
            }
        }
        if (start >= 0) runs += start until flags.size
        return runs
    }

    private const val MIN_EDGE = 24
}

/** A group of captured pages that belong to one document. */
data class PageGroup<T>(
    val pages: List<T>,
    val asn: Long?,
    val barcode: String?,
    val barcodeFormat: String? = null,
)

/** Cuts a run of captured pages into documents at the separator sheets (M1 1.16-04). */
object SessionSplit {
    /**
     * [pages] in the order they were captured, each with what it said. Separator pages are consumed: they belong to no
     * group. A label on a separator waits for the group after it; a label on a content page goes to its own group, and
     * the first one wins. An empty group (two separators in a row, or one at the very start or end) is not made.
     */
    fun <T> split(pages: List<Pair<T, PageReading>>): List<PageGroup<T>> {
        val groups = ArrayList<PageGroup<T>>()
        var current = ArrayList<T>()
        var asn: Long? = null
        var barcode: String? = null
        var barcodeFormat: String? = null

        fun close() {
            if (current.isNotEmpty()) groups += PageGroup(current, asn, barcode, barcodeFormat)
            current = ArrayList()
            asn = null
            barcode = null
            barcodeFormat = null
        }

        for ((page, reading) in pages) {
            if (reading.separator) {
                // Two separators in a row: the first one's label still waits for the next document, unless the second has its own.
                val waiting = current.isEmpty()
                val earlierAsn = if (waiting) asn else null
                val earlierBarcode = if (waiting) barcode else null
                val earlierFormat = if (waiting) barcodeFormat else null
                close()
                // What the separator carries is for the document after it.
                asn = reading.asn ?: earlierAsn
                if (reading.barcode != null) {
                    barcode = reading.barcode
                    barcodeFormat = reading.barcodeFormat
                } else {
                    barcode = earlierBarcode
                    barcodeFormat = earlierFormat
                }
            } else {
                current += page
                if (asn == null) asn = reading.asn
                if (barcode == null) {
                    barcode = reading.barcode
                    barcodeFormat = reading.barcodeFormat
                }
            }
        }
        close()
        return groups
    }

    /** True when any page is a separator, so there is something to split at. */
    fun hasSeparator(readings: List<PageReading>): Boolean = readings.any { it.separator }
}

/** Cuts a picture down to the part a page occupies, so a mark that sits at a page's top is looked for there. */
object LumaCrop {
    /**
     * [frame] cut to the box given as fractions of its width and height; the whole frame when the box is empty or
     * covers nearly all of it. Never larger than the frame, and never less than one pixel a side.
     */
    fun toBox(frame: LumaImage, left: Float, top: Float, right: Float, bottom: Float): LumaImage {
        val x0 = (left.coerceIn(0f, 1f) * frame.width).toInt().coerceIn(0, frame.width - 1)
        val y0 = (top.coerceIn(0f, 1f) * frame.height).toInt().coerceIn(0, frame.height - 1)
        val x1 = (right.coerceIn(0f, 1f) * frame.width).toInt().coerceIn(x0 + 1, frame.width)
        val y1 = (bottom.coerceIn(0f, 1f) * frame.height).toInt().coerceIn(y0 + 1, frame.height)
        if (x0 == 0 && y0 == 0 && x1 == frame.width && y1 == frame.height) return frame
        val width = x1 - x0
        val height = y1 - y0
        val out = ByteArray(width * height)
        for (y in 0 until height) {
            System.arraycopy(frame.luminance, (y0 + y) * frame.width + x0, out, y * width, width)
        }
        return LumaImage(width, height, out)
    }
}
