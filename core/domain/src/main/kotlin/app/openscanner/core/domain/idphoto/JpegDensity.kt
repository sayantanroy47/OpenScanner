// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.idphoto

/**
 * Writes the print resolution into a JPEG's JFIF header (M1 1.20-02, FR-EDT-020).
 *
 * A photograph or a print sheet is sent to a print shop or a printer as a file, and the file's own resolution decides its printed size.
 * The encoder writes JFIF density 1:1 with the units byte at 0 ("aspect ratio only"), and many print drivers and photo programs then read
 * the picture at 72 dpi, so a 35 x 45 mm copy prints several times too large. Setting the units to dots per inch and the density to the
 * preset's dpi makes the file print at its true size everywhere.
 *
 * A JPEG with no JFIF segment gets one, placed straight after the start-of-image marker as the JFIF standard asks. Bytes that are not a
 * JPEG are returned unchanged.
 */
object JpegDensity {
    private const val MARKER_PREFIX = 0xFF
    private const val SOI = 0xD8
    private const val APP0 = 0xE0
    private const val SOI_LENGTH = 2
    private const val JFIF_SEGMENT_LENGTH = 16
    private const val JFIF_UNITS = 13
    private const val JFIF_X_DENSITY = 14
    private const val JFIF_Y_DENSITY = 16
    private const val UNITS_DOTS_PER_INCH = 1
    private const val MAX_DENSITY = 0xFFFF
    private val JFIF_ID = "JFIF".toByteArray(Charsets.US_ASCII)

    /** [jpeg] with its resolution set to [dpi] dots per inch on both axes. */
    fun withDpi(jpeg: ByteArray, dpi: Int): ByteArray {
        if (jpeg.size < SOI_LENGTH || jpeg[0].toInt() and 0xFF != MARKER_PREFIX || jpeg[1].toInt() and 0xFF != SOI) return jpeg
        val density = dpi.coerceIn(1, MAX_DENSITY)
        return if (hasJfifHeader(jpeg)) {
            jpeg.copyOf().also { out ->
                out[JFIF_UNITS] = UNITS_DOTS_PER_INCH.toByte()
                putShort(out, JFIF_X_DENSITY, density)
                putShort(out, JFIF_Y_DENSITY, density)
            }
        } else {
            val segment = jfifSegment(density)
            jpeg.copyOfRange(0, SOI_LENGTH) + segment + jpeg.copyOfRange(SOI_LENGTH, jpeg.size)
        }
    }

    /** True when the first segment after the start-of-image marker is a JFIF header. */
    private fun hasJfifHeader(jpeg: ByteArray): Boolean {
        // Long enough to hold both densities, the last bytes [withDpi] writes: a cut-off header is not one to write into.
        if (jpeg.size < JFIF_Y_DENSITY + 2) return false
        if (jpeg[2].toInt() and 0xFF != MARKER_PREFIX || jpeg[3].toInt() and 0xFF != APP0) return false
        // The identifier is "JFIF" and a zero byte, at offsets 6 to 10.
        return JFIF_ID.indices.all { jpeg[6 + it] == JFIF_ID[it] } && jpeg[10].toInt() == 0
    }

    /**
     * A JFIF 1.01 header in dots per inch at [density] on both axes, with an empty thumbnail. Its offsets are from its own first byte:
     * the marker is 0 and 1, the length 2 and 3, `JFIF` and its zero byte 4 to 8, the version 9 and 10, the units 11, the densities 12 to
     * 15, and the thumbnail's two sizes 16 and 17.
     */
    private fun jfifSegment(density: Int): ByteArray {
        val segment = ByteArray(2 + JFIF_SEGMENT_LENGTH)
        segment[0] = MARKER_PREFIX.toByte()
        segment[1] = APP0.toByte()
        segment[2] = 0
        segment[3] = JFIF_SEGMENT_LENGTH.toByte()
        JFIF_ID.copyInto(segment, 4)
        segment[9] = 1
        segment[10] = 1
        segment[11] = UNITS_DOTS_PER_INCH.toByte()
        putShort(segment, 12, density)
        putShort(segment, 14, density)
        return segment
    }

    private fun putShort(bytes: ByteArray, at: Int, value: Int) {
        bytes[at] = (value shr 8).toByte()
        bytes[at + 1] = value.toByte()
    }
}
