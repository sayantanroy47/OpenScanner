// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf.workbench

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import kotlin.math.ceil

/**
 * Builds the content stream of a page the workbench draws (FR-PDF-013, 014, 006). The stream names only resources the writer adds
 * itself: [FONT_NAME] for the Helvetica font the stamps use, `OsGS<n>` for an opacity, and `OsX<n>` for a placed page or image. The text
 * is written as octal-escaped Windows-1252 bytes, so the stream is plain ASCII and every character the font has can be drawn.
 */
class ContentStream {
    private val out = StringBuilder()

    /** Draws the placed resource [name] (a source page or an image) under [matrix], at opacity [alpha] when given. */
    fun place(name: String, matrix: Affine, alpha: Int? = null): ContentStream = apply {
        out.append("q ")
        if (alpha != null) out.append("/").append(graphicsState(alpha)).append(" gs ")
        out.append(matrix.toCm()).append(" cm /").append(name).append(" Do Q\n")
    }

    /** Draws an image with the unit square mapped to [box], which is how an image XObject is placed. */
    fun image(name: String, box: Box): ContentStream = place(
        name,
        Affine(a = box.width, b = 0f, c = 0f, d = box.height, e = box.x0, f = box.y0),
    )

    /**
     * Draws [text] in Helvetica at [fontSize] with its baseline origin at the origin of [transform], at opacity [alpha] when given
     * (0 to 1). The text is not measured here; the caller places it with [TextMetrics].
     */
    fun text(
        text: String,
        fontSize: Float,
        transform: Affine,
        alpha: Int? = null,
        font: StampFont = StampFont.HELVETICA,
    ): ContentStream = apply {
        require(isEncodable(text)) { "a stamp can only use Windows-1252 characters" }
        out.append("q ").append(transform.toCm()).append(" cm\n")
        if (alpha != null) out.append("/").append(graphicsState(alpha)).append(" gs\n")
        out.append("BT /").append(font.resourceName).append(' ').append(Numbers.format(fontSize)).append(" Tf 0 0 Td (")
        out.append(escape(text)).append(") Tj ET Q\n")
    }

    /** The stream as bytes: plain ASCII. */
    fun toBytes(): ByteArray = out.toString().toByteArray(Charsets.US_ASCII)

    /** The stream as text, for tests and for reading back what was drawn. */
    override fun toString(): String = out.toString()

    companion object {
        /** The resource name of the Helvetica font every workbench page carries. */
        const val FONT_NAME = "OsF1"

        /** The name of the graphics state for opacity number [index]. */
        fun graphicsState(index: Int): String = "OsGS$index"

        /** The name of the XObject for piece [index] of a composition. */
        fun xobject(index: Int): String = "OsX$index"

        private val WIN_ANSI = charset("windows-1252")

        /** Whether every character of [text] has a Windows-1252 code, which is what the standard Helvetica encoding can draw. */
        fun isEncodable(text: String): Boolean = WIN_ANSI.newEncoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .canEncode(text)

        /**
         * The text as a PDF literal string body: Windows-1252 bytes, with parentheses, backslashes and bytes outside printable ASCII
         * written as escapes. Used for every stamp so the stream never holds a raw byte the content parser would misread.
         */
        fun escape(text: String): String {
            val encoded: ByteBuffer = WIN_ANSI.encode(text)
            val out = StringBuilder(encoded.remaining())
            while (encoded.hasRemaining()) {
                val value = encoded.get().toInt() and 0xFF
                when {
                    value == '('.code || value == ')'.code || value == '\\'.code -> out.append('\\').append(value.toChar())
                    value in PRINTABLE_FROM..PRINTABLE_TO -> out.append(value.toChar())
                    else -> out.append('\\').append(octal(value))
                }
            }
            return out.toString()
        }

        private fun octal(value: Int): String = Integer.toOctalString(value).padStart(3, '0')

        private const val PRINTABLE_FROM = 0x20
        private const val PRINTABLE_TO = 0x7E
    }
}

/** The placement of a watermark (FR-PDF-013): one centred mark, or a grid of marks that covers the page. */
object WatermarkLayout {
    /**
     * The centres of a tiled watermark of [markWidth] by [markHeight] points on a page [pageWidth] by [pageHeight], with [gap] points
     * between neighbouring marks. The grid is centred on the page, so the marks are even at its edges.
     */
    fun tiles(pageWidth: Float, pageHeight: Float, markWidth: Float, markHeight: Float, gap: Float): List<Pair<Float, Float>> {
        require(markWidth > 0f && markHeight > 0f) { "a watermark mark has an area" }
        val stepX = markWidth + gap
        val stepY = markHeight + gap
        val columns = ceil(pageWidth / stepX).toInt().coerceAtLeast(1)
        val rows = ceil(pageHeight / stepY).toInt().coerceAtLeast(1)
        val left = (pageWidth - columns * stepX + gap) / 2f + markWidth / 2f
        val bottom = (pageHeight - rows * stepY + gap) / 2f + markHeight / 2f
        return buildList {
            for (row in 0 until rows) {
                for (column in 0 until columns) {
                    add(Pair(left + column * stepX, bottom + row * stepY))
                }
            }
        }
    }

    /** The centre of a single watermark on a page. */
    fun centre(pageWidth: Float, pageHeight: Float): Pair<Float, Float> = Pair(pageWidth / 2f, pageHeight / 2f)

    /**
     * The transform that draws a [markWidth] by [markHeight] mark centred on ([cx], [cy]) and turned [degrees] counter-clockwise about
     * its centre. The mark's own origin is its lower-left corner, so it is moved to the centre before it is turned.
     */
    fun about(cx: Float, cy: Float, degrees: Float, markWidth: Float, markHeight: Float): Affine =
        Affine.translate(-markWidth / 2f, -markHeight / 2f)
            .then(Affine.rotate(degrees))
            .then(Affine.translate(cx, cy))
}
