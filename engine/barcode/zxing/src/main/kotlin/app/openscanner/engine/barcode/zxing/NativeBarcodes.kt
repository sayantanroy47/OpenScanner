// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.barcode.zxing

/** The JNI surface of the barcode reader; everything above it is Kotlin. */
internal object NativeBarcodes {
    init {
        System.loadLibrary("os_barcode")
    }

    /**
     * Every barcode in the grey picture, as a flat array of groups of four: the format name (a String), the text (UTF-8
     * bytes), the raw bytes and eight corner fractions (a float array). Empty when there is none.
     */
    @JvmStatic
    external fun nativeRead(luma: ByteArray, width: Int, height: Int, tryHarder: Boolean): Array<Any?>
}
