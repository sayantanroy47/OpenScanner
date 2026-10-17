// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.tiff

import java.io.RandomAccessFile

/**
 * A [TiffSink] over a file on disk, so a multi-page TIFF can be written in the workspace and copied out afterwards.
 *
 * Writes always append, and [overwrite] seeks back only to change the directory pointers. The file is not closed here: the
 * caller opened it and closes it.
 */
class RandomAccessTiffSink(private val file: RandomAccessFile) : TiffSink {
    override val position: Long
        get() = file.length()

    override fun write(bytes: ByteArray) {
        file.seek(file.length())
        file.write(bytes)
    }

    override fun overwrite(at: Long, bytes: ByteArray) {
        require(at >= 0 && at + bytes.size <= file.length()) {
            "cannot overwrite $at..${at + bytes.size} of ${file.length()} bytes"
        }
        file.seek(at)
        file.write(bytes)
    }
}
