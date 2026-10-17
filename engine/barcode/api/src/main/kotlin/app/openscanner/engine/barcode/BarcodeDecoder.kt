// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.barcode

/**
 * Reads the barcodes in a picture (ARD 8, M1 1.7-07).
 *
 * The seam is one call with one return type: a grey picture goes in, every code found in it comes out. A **live**
 * reader
 * calls it with the analysis frame the camera already makes, a **still** reader with a captured photograph, and
 * neither needs to know which library is behind it.
 */
interface BarcodeDecoder {
    /**
     * False when the native library did not load on this device; a reader then says so instead of failing silently.
     *
     * The first call may load that library, which reads it from disk and can take seconds on a slow phone, so it
     * suspends and does the work off the main thread; later calls answer at once. Ask only when a reader is needed.
     */
    suspend fun isAvailable(): Boolean

    /**
     * Every barcode in the picture, most prominent first; empty when there is none.
     *
     * @param luma one byte of brightness per pixel, row by row, `width * height` long
     */
    suspend fun decode(luma: ByteArray, width: Int, height: Int): List<BarcodeValue>
}

/**
 * One barcode that was read.
 *
 * @param text the content as text; for a binary payload, the bytes read as UTF-8 with replacements
 * @param bytes the raw content, for a payload that is not text
 * @param symbology which kind of code it was
 * @param corners the four corners of the code in the picture as fractions of its width and height, clockwise from
 *   the top-left (x0, y0, x1, y1, x2, y2, x3, y3), for the overlay
 */
class BarcodeValue(
    val text: String,
    val bytes: ByteArray,
    val symbology: Symbology,
    val corners: FloatArray,
) {
    /** What the content means, once, because a result sheet reads it several times. */
    val content: BarcodeContent by lazy { BarcodeContentParser.parse(text, symbology) }

    override fun equals(other: Any?): Boolean =
        other is BarcodeValue && text == other.text && symbology == other.symbology && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = 31 * (31 * text.hashCode() + symbology.hashCode()) + bytes.contentHashCode()

    override fun toString(): String = "BarcodeValue($symbology, ${text.take(MAX_TO_STRING)})"

    private companion object {
        const val MAX_TO_STRING = 40
    }
}

/** The kinds of code this build reads. */
enum class Symbology(
    /** The name a person would say. */
    val label: String,
    /** True for a code that is a grid of squares, false for one made of bars. */
    val isMatrix: Boolean,
) {
    QR_CODE("QR code", true),
    MICRO_QR("Micro QR code", true),
    RM_QR("rMQR code", true),
    DATA_MATRIX("Data Matrix", true),
    AZTEC("Aztec code", true),
    PDF417("PDF417", true),
    MAXICODE("MaxiCode", true),
    CODE_128("Code 128", false),
    CODE_39("Code 39", false),
    CODE_93("Code 93", false),
    CODABAR("Codabar", false),
    ITF("ITF", false),
    EAN_13("EAN-13", false),
    EAN_8("EAN-8", false),
    UPC_A("UPC-A", false),
    UPC_E("UPC-E", false),
    DATABAR("GS1 DataBar", false),
    OTHER("Barcode", false),
    ;

    /** True for the retail symbologies a product is looked up by. */
    val isRetail: Boolean get() = this == EAN_13 || this == EAN_8 || this == UPC_A || this == UPC_E

    companion object {
        /**
         * The symbology for the name the native reader reports, in whichever of its spellings: `QR Code`, `QRCode`,
         * `Data Matrix`, `EAN-13`, `Code 39 Standard`, `DataBar Expanded`, `Compact PDF417`. Spaces, hyphens and case do
         * not matter, so a library that renames "Code 39 Extended" tomorrow does not turn it into an unknown code.
         */
        fun fromReaderName(name: String): Symbology {
            val key = name.lowercase().filter { it.isLetterOrDigit() }
            return when {
                key.startsWith("microqr") -> MICRO_QR
                key.startsWith("rmqr") -> RM_QR
                key.startsWith("qr") -> QR_CODE
                key.startsWith("datamatrix") -> DATA_MATRIX
                key.startsWith("aztec") -> AZTEC
                key.contains("pdf417") -> PDF417
                key.startsWith("maxicode") -> MAXICODE
                key.startsWith("code128") -> CODE_128
                key.startsWith("code39") || key.startsWith("code32") || key.startsWith("pharmazentralnummer") -> CODE_39
                key.startsWith("code93") -> CODE_93
                key.startsWith("codabar") -> CODABAR
                key.startsWith("itf") -> ITF
                key.startsWith("ean13") || key.startsWith("isbn") -> EAN_13
                key.startsWith("ean8") -> EAN_8
                key.startsWith("upca") -> UPC_A
                key.startsWith("upce") -> UPC_E
                key.startsWith("databar") -> DATABAR
                else -> OTHER
            }
        }
    }
}
