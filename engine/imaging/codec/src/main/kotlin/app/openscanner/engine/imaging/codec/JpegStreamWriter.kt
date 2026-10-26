// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.codec

import java.io.Closeable
import java.io.File

/**
 * A JPEG written to [file] a band of rows at a time (M1 1.11-12): a picture of [width] x [height] that never exists whole in
 * memory, which is what lets a long image of many pages be made on a phone that could not allocate it as one bitmap.
 *
 * Rows are interleaved RGB, [width] x 3 bytes each, and must add up to [height] before [finish]; a writer closed early leaves
 * no file. JPEG's own limit is 65,500 pixels a side.
 */
class JpegStreamWriter private constructor(private val handle: Long, private val file: File) : Closeable {
    private var open = true

    /** Writes [rows] rows from [rgb]; false when the encoder failed, and then the writer is closed and no file is left. */
    fun write(rgb: ByteArray, rows: Int): Boolean {
        if (!open) return false
        if (nativeWrite(handle, rgb, rows)) return true
        // libjpeg's state is undefined after its error handler has fired, so a later write or finish must not reach it.
        close()
        return false
    }

    /** Ends the file; false when it could not be completed (too few rows, a write error), and then no file is left. */
    fun finish(): Boolean {
        if (!open) return false
        open = false
        val ok = nativeFinish(handle)
        if (!ok) file.delete()
        return ok
    }

    override fun close() {
        if (open) {
            open = false
            nativeFinish(handle)
            file.delete()
        }
    }

    companion object {
        init {
            System.loadLibrary(JpegCodec.LIBRARY_NAME)
        }

        /** The longest side a JPEG can have. */
        const val MAX_SIDE = 65_500

        /** Starts a JPEG at [file], or null when it cannot be opened or the size is outside what a JPEG can be. */
        fun open(file: File, width: Int, height: Int, quality: Int): JpegStreamWriter? {
            val handle = nativeBegin(file.absolutePath, width, height, quality.coerceIn(1, 100))
            return if (handle == 0L) null else JpegStreamWriter(handle, file)
        }

        @JvmStatic
        private external fun nativeBegin(path: String, width: Int, height: Int, quality: Int): Long

        @JvmStatic
        private external fun nativeWrite(handle: Long, rgb: ByteArray, rows: Int): Boolean

        @JvmStatic
        private external fun nativeFinish(handle: Long): Boolean
    }
}
