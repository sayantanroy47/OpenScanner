// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.barcode.zxing

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The JNI surface of the barcode reader; everything above it is Kotlin. */
internal object NativeBarcodes {
    private val loading = Mutex()

    /** Null until the first [load] finishes; then whether the library works, for the rest of the process. */
    @Volatile
    private var loaded: Boolean? = null

    /**
     * Loads `os_barcode` once per process and says whether it answers. Loading reads the library from disk, which took
     * 17 seconds on a cold emulator, so it happens on [dispatcher] the first time a reader is used and never while the
     * app is starting; a caller that arrives during the load waits for the same answer.
     */
    suspend fun load(dispatcher: CoroutineDispatcher): Boolean = loaded ?: loading.withLock {
        loaded ?: withContext(dispatcher) {
            // A library that loads but cannot read a picture is as unusable as one that is missing.
            runCatching {
                System.loadLibrary("os_barcode")
                nativeRead(ByteArray(1), 1, 1, false)
            }.isSuccess
        }.also { loaded = it }
    }

    /**
     * Every barcode in the grey picture, as a flat array of groups of four: the format name (a String), the text (UTF-8
     * bytes), the raw bytes and eight corner fractions (a float array). Empty when there is none; null when the native side could
     * not allocate its answer (out of Java memory), which a caller must read as "nothing found". Only callable after [load] said true.
     */
    @JvmStatic
    external fun nativeRead(luma: ByteArray, width: Int, height: Int, tryHarder: Boolean): Array<Any?>?
}
