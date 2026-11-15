// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.barcode.zxing

import app.openscanner.core.common.AppDispatchers
import app.openscanner.engine.barcode.BarcodeDecoder
import app.openscanner.engine.barcode.BarcodeValue
import app.openscanner.engine.barcode.Symbology
import kotlinx.coroutines.withContext

/**
 * The barcode reader, on zxing-cpp (M1 plan 1.7-07).
 *
 * [tryHarder] is the difference between the two ways this is used. A **live** reader runs it on every analysis frame, so it
 * must be cheap and may miss a small code that a better look would find - the next frame is a few milliseconds away. A
 * **still** reader reads one photograph the person took on purpose and can afford to look hard at every line. Both try
 * inverted (white-on-black) codes, codes turned a quarter, and a smaller copy of a large frame (A1c-018): the costs are in
 * `zxing_jni.cpp`.
 */
class ZxingBarcodeDecoder(
    private val dispatchers: AppDispatchers,
    private val tryHarder: Boolean = false,
) : BarcodeDecoder {
    /**
     * False when the native library could not be loaded, which is a device or packaging fault worth saying out loud.
     *
     * Making a reader loads nothing: the camera's entries build one while the app's first screen composes, and loading
     * the library there held the main thread for seconds. The first question loads it on the IO lane instead.
     */
    override suspend fun isAvailable(): Boolean = NativeBarcodes.load(dispatchers.io)

    override suspend fun decode(luma: ByteArray, width: Int, height: Int): List<BarcodeValue> {
        if (!isAvailable()) return emptyList()
        return withContext(dispatchers.default) {
            // Null when the native side ran out of Java memory: that is nothing read, not a reason to throw into the camera.
            val groups = NativeBarcodes.nativeRead(luma, width, height, tryHarder) ?: return@withContext emptyList()
            buildList {
                var index = 0
                while (index + GROUP <= groups.size) {
                    val name = groups[index] as? String
                    val text = groups[index + 1] as? ByteArray
                    val bytes = groups[index + 2] as? ByteArray
                    val corners = groups[index + 3] as? FloatArray
                    index += GROUP
                    if (name == null || text == null || bytes == null || corners == null) continue
                    add(
                        BarcodeValue(
                            text = String(text, Charsets.UTF_8),
                            bytes = bytes,
                            symbology = Symbology.fromReaderName(name),
                            corners = corners,
                        ),
                    )
                }
            }
        }
    }

    private companion object {
        const val GROUP = 4
    }
}
