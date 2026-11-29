// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import app.openscanner.engine.pdf.RgbPage
import app.openscanner.engine.pdf.RgbPageRenderer
import java.io.ByteArrayOutputStream

/**
 * The page's pixels as a PNG (FR-CNV-013). PNG is lossless, so the bytes decode to exactly the colours the renderer drew.
 * Shared by the archival export and the PDF-to-pictures PNG output, which both must keep the page as it was drawn.
 */
internal fun RgbPage.pngBytes(): ByteArray = encodedBytes(Bitmap.CompressFormat.PNG, PNG_QUALITY)

/**
 * The page's pixels encoded once in [format] at [quality] (A5-011). A JPEG or WebP is encoded from the pixels the renderer drew, not from
 * a JPEG that was drawn and decoded first, so the page loses one generation of compression rather than two. [quality] is ignored by PNG.
 */
internal fun RgbPage.encodedBytes(format: Bitmap.CompressFormat, quality: Int): ByteArray {
    val bitmap = createBitmap(width, height, Bitmap.Config.ARGB_8888)
    try {
        // A row at a time: each row is converted into one reusable buffer and written into the bitmap, so no second full-size
        // array of colours is held beside the bitmap, which is what a page of 6000 pixels a side would otherwise double.
        val row = IntArray(width)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val at = (y * width + x) * RgbPage.CHANNELS
                val red = rgb[at].toInt() and BYTE
                val green = rgb[at + 1].toInt() and BYTE
                val blue = rgb[at + 2].toInt() and BYTE
                row[x] = (OPAQUE shl SHIFT_ALPHA) or (red shl SHIFT_RED) or (green shl SHIFT_GREEN) or blue
            }
            bitmap.setPixels(row, 0, width, 0, y, width, 1)
        }
        return ByteArrayOutputStream().use { out ->
            if (!bitmap.compress(format, quality, out)) {
                throw ConversionException(ConversionFailure.RENDER_FAILED)
            }
            out.toByteArray()
        }
    } finally {
        bitmap.recycle()
    }
}

private const val BYTE = 0xFF
private const val OPAQUE = 0xFF
private const val SHIFT_ALPHA = 24
private const val SHIFT_RED = 16
private const val SHIFT_GREEN = 8
private const val PNG_QUALITY = 100

/**
 * [encoded] with the resolution it was drawn at written into it, so a page saved at 300 DPI prints at its own size rather than at the
 * viewer's guess (72 or 96 DPI makes an A4 page several times too large). A PNG gets a `pHYs` chunk after its header, in pixels per
 * metre; a JPEG's JFIF header has its density set in dots per inch. Anything else, or a file already marked, is returned as it was.
 */
internal fun withResolution(encoded: ByteArray, dpi: Int): ByteArray = when {
    dpi <= 0 -> encoded
    isPng(encoded) -> pngWithResolution(encoded, dpi)
    isJfif(encoded) -> jpegWithResolution(encoded, dpi)
    else -> encoded
}

/**
 * The resolution page [index] was really drawn at, when [drawn] was asked for at [dpi] and no larger than [maxLongEdgePx]. A page too
 * large for the cap (an A2 drawing at 300 DPI is 7016 px) is drawn smaller, and tagging it with the asked-for DPI would print it short
 * of its size. The page's size is then measured with a small draw at [PROBE_DPI]; any other page is [dpi].
 */
internal suspend fun drawnDpi(pages: RgbPageRenderer, index: Int, dpi: Int, maxLongEdgePx: Int, drawn: RgbPage): Int {
    val long = maxOf(drawn.width, drawn.height)
    if (maxLongEdgePx <= 0 || long < maxLongEdgePx - CAP_SLACK_PX) return dpi
    val probe = pages.renderRgb(index, PROBE_DPI, 0) ?: return dpi
    val inches = maxOf(probe.width, probe.height) / PROBE_DPI.toFloat()
    if (inches <= 0f) return dpi
    return Math.round(long / inches).coerceIn(1, dpi)
}

/** The resolution the size of a page is measured at: small enough to draw a poster in a moment, fine enough to be within 1 %. */
private const val PROBE_DPI = 12

/** How far below the cap a drawn long edge may be and still have been cut to it (the renderer rounds). */
private const val CAP_SLACK_PX = 2

private fun isPng(bytes: ByteArray): Boolean =
    bytes.size > PNG_IHDR_END && PNG_SIGNATURE.indices.all { bytes[it] == PNG_SIGNATURE[it] } &&
        String(bytes, PNG_SIGNATURE.size + 4, 4, Charsets.US_ASCII) == "IHDR"

/** A JPEG that starts with a JFIF APP0 segment, whose density fields sit at fixed offsets. */
private fun isJfif(bytes: ByteArray): Boolean =
    bytes.size > JFIF_Y_DENSITY + 1 &&
        bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte() && bytes[3] == 0xE0.toByte() &&
        String(bytes, JFIF_IDENTIFIER, 5, Charsets.US_ASCII) == "JFIF\u0000"

private fun pngWithResolution(png: ByteArray, dpi: Int): ByteArray {
    // A file that already says its resolution keeps it. The chunk can only be before the first IDAT.
    val head = String(png, 0, minOf(png.size, PNG_SCAN_LIMIT), Charsets.ISO_8859_1)
    val data = head.indexOf("IDAT")
    val marked = head.indexOf("pHYs")
    if (marked >= 0 && (data < 0 || marked < data)) return png
    val pixelsPerMetre = Math.round(dpi / METRES_PER_INCH).toInt()
    val body = java.io.ByteArrayOutputStream(PHYS_DATA_BYTES + 4).apply {
        write("pHYs".toByteArray(Charsets.US_ASCII))
        writeInt(pixelsPerMetre)
        writeInt(pixelsPerMetre)
        write(1) // the unit is the metre
    }.toByteArray()
    val crc = java.util.zip.CRC32().apply { update(body) }.value.toInt()
    val chunk = java.io.ByteArrayOutputStream(body.size + 8).apply {
        writeInt(PHYS_DATA_BYTES)
        write(body)
        writeInt(crc)
    }.toByteArray()
    return png.copyOfRange(0, PNG_IHDR_END) + chunk + png.copyOfRange(PNG_IHDR_END, png.size)
}

private fun jpegWithResolution(jpeg: ByteArray, dpi: Int): ByteArray {
    if (jpeg[JFIF_UNITS].toInt() != 0) return jpeg
    val density = dpi.coerceAtMost(MAX_JFIF_DENSITY)
    return jpeg.copyOf().also {
        it[JFIF_UNITS] = 1 // dots per inch
        it[JFIF_X_DENSITY] = (density shr 8).toByte()
        it[JFIF_X_DENSITY + 1] = density.toByte()
        it[JFIF_Y_DENSITY] = (density shr 8).toByte()
        it[JFIF_Y_DENSITY + 1] = density.toByte()
    }
}

private fun java.io.ByteArrayOutputStream.writeInt(value: Int) {
    write(value ushr 24)
    write(value ushr 16)
    write(value ushr 8)
    write(value)
}

private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

/** The signature (8 bytes) and the IHDR chunk (4 length, 4 type, 13 data, 4 CRC): where a new chunk can go. */
private const val PNG_IHDR_END = 33
private const val PNG_SCAN_LIMIT = 4096
private const val PHYS_DATA_BYTES = 9
private const val METRES_PER_INCH = 0.0254

/** FF D8, then FF E0, its length, "JFIF\0", the version, then the units and the two densities. */
private const val JFIF_IDENTIFIER = 6
private const val JFIF_UNITS = 13
private const val JFIF_X_DENSITY = 14
private const val JFIF_Y_DENSITY = 16
private const val MAX_JFIF_DENSITY = 0xFFFF
