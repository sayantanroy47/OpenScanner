// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.barcode

import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter

/** A code as a grid of modules: [isDark] is true where the code prints a bar or a square. The quiet zone is part of the grid. */
class BarcodeGrid(val width: Int, val height: Int, private val dark: BooleanArray) {
    init {
        require(width > 0 && height > 0 && dark.size == width * height) { "a grid is width by height modules" }
    }

    fun isDark(x: Int, y: Int): Boolean = dark[y * width + x]
}

/** The formats a card's code is re-drawn in. Each is one the zxing core writer encodes (Apache-2.0). */
enum class EncodableFormat(val zxing: BarcodeFormat) {
    QR_CODE(BarcodeFormat.QR_CODE),
    CODE_128(BarcodeFormat.CODE_128),
    EAN_13(BarcodeFormat.EAN_13),
    EAN_8(BarcodeFormat.EAN_8),
    UPC_A(BarcodeFormat.UPC_A),
}

/**
 * Re-draws a code the app read, so it can be shown crisp at a till (FR-LIB-016).
 *
 * The zxing-cpp engine in this app reads codes and does not write them, so the drawing is done here with the zxing core writers. The
 * format is the one the text fits: a retail number with a valid check digit is drawn as the retail barcode a till expects, other
 * printable text as Code 128, and anything else as a QR code. A text the chosen writer refuses returns null, and the caller shows the
 * text instead of a broken picture.
 */
object BarcodeEncoder {
    /** Longest text Code 128 is asked to draw. A membership number is far shorter; a longer text is better as a QR code. */
    const val CODE_128_MAX_LENGTH: Int = 80

    /** The format [text] is drawn in when the person did not choose one. */
    fun formatFor(text: String): EncodableFormat {
        val trimmed = text.trim()
        val digits = trimmed.isNotEmpty() && trimmed.all { it in '0'..'9' }
        return when {
            digits && trimmed.length == EAN_13_LENGTH && EanChecksum.ean13(trimmed) -> EncodableFormat.EAN_13
            digits && trimmed.length == UPC_A_LENGTH && EanChecksum.upcA(trimmed) -> EncodableFormat.UPC_A
            digits && trimmed.length == EAN_8_LENGTH && EanChecksum.ean8(trimmed) -> EncodableFormat.EAN_8
            trimmed.isNotEmpty() && trimmed.length <= CODE_128_MAX_LENGTH && trimmed.all { it in ' '..'~' } -> EncodableFormat.CODE_128
            else -> EncodableFormat.QR_CODE
        }
    }

    /**
     * The grid for [text] in [format], or null when the writer refuses it. The text is drawn as given, without trimming, because a code
     * is what was read.
     */
    fun encode(text: String, format: EncodableFormat): BarcodeGrid? {
        if (text.isEmpty()) return null
        return try {
            val matrix = MultiFormatWriter().encode(text, format.zxing, 0, 0)
            val dark = BooleanArray(matrix.width * matrix.height)
            for (y in 0 until matrix.height) {
                for (x in 0 until matrix.width) {
                    dark[y * matrix.width + x] = matrix.get(x, y)
                }
            }
            BarcodeGrid(matrix.width, matrix.height, dark)
        } catch (refused: IllegalArgumentException) {
            null
        } catch (refused: com.google.zxing.WriterException) {
            null
        }
    }

    /** The format and grid for [text], choosing the format with [formatFor]. Null when even the chosen format refuses it. */
    fun encodeAuto(text: String): Pair<EncodableFormat, BarcodeGrid>? {
        val format = formatFor(text)
        return encode(text, format)?.let { format to it }
    }

    private const val EAN_13_LENGTH = 13
    private const val UPC_A_LENGTH = 12
    private const val EAN_8_LENGTH = 8
}

/** The check digits of the retail codes, so a number with a wrong last digit is drawn as text rather than as a code a till rejects. */
internal object EanChecksum {
    /** EAN-13: weights 1 and 3 alternate from the left over the first 12 digits. */
    fun ean13(digits: String): Boolean = check(digits, firstWeight = 1, secondWeight = 3)

    /** UPC-A: weights 3 and 1 alternate from the left over the first 11 digits. */
    fun upcA(digits: String): Boolean = check(digits, firstWeight = 3, secondWeight = 1)

    /** EAN-8: weights 3 and 1 alternate from the left over the first 7 digits. */
    fun ean8(digits: String): Boolean = check(digits, firstWeight = 3, secondWeight = 1)

    private fun check(digits: String, firstWeight: Int, secondWeight: Int): Boolean {
        if (digits.length < 2) return false
        val body = digits.dropLast(1)
        var total = 0
        body.forEachIndexed { index, char ->
            val weight = if (index % 2 == 0) firstWeight else secondWeight
            total += (char - '0') * weight
        }
        val expected = (10 - total % 10) % 10
        return digits.last() - '0' == expected
    }
}
