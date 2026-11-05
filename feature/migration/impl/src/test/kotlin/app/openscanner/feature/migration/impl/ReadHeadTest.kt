// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

class ReadHeadTest {
    /** A stream that hands back one byte per read, as a pipe-backed provider stream can. */
    private class TrickleStream(private val bytes: ByteArray) : InputStream() {
        private var position = 0

        override fun read(): Int = if (position < bytes.size) bytes[position++].toInt() and 0xFF else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            val value = read()
            if (value < 0) return -1
            b[off] = value.toByte()
            return 1
        }
    }

    @Test
    fun aStreamThatReturnsOneByteAtATimeStillGivesTheWholeHead() {
        val pdf = "%PDF-1.7 rest of the file".toByteArray()
        assertThat(readHead(TrickleStream(pdf), 5)).isEqualTo("%PDF-".toByteArray())
    }

    @Test
    fun aStreamShorterThanTheHeadGivesWhatItHas() {
        assertThat(readHead(ByteArrayInputStream(byteArrayOf(1, 2, 3)), 1024)).isEqualTo(byteArrayOf(1, 2, 3))
    }

    @Test
    fun anEmptyStreamGivesAnEmptyHead() {
        assertThat(readHead(ByteArrayInputStream(ByteArray(0)), 1024)).isEmpty()
    }
}
