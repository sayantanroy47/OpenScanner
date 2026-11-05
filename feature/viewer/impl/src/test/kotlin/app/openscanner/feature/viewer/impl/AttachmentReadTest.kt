// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.ByteArrayInputStream

class AttachmentReadTest {
    @Test
    fun a_file_within_the_limit_is_read_whole() {
        val bytes = "attachment".toByteArray()

        assertThat(readCapped(ByteArrayInputStream(bytes), limit = 100)).isEqualTo(bytes)
    }

    @Test
    fun a_file_of_exactly_the_limit_is_allowed() {
        val bytes = ByteArray(10) { it.toByte() }

        assertThat(readCapped(ByteArrayInputStream(bytes), limit = 10)).isEqualTo(bytes)
    }

    @Test
    fun a_file_one_byte_over_the_limit_is_refused() {
        assertThat(readCapped(ByteArrayInputStream(ByteArray(11)), limit = 10)).isNull()
    }

    @Test
    fun a_file_far_over_the_limit_is_refused_without_being_read_to_the_end() {
        // A file of unknown size, several chunks long, is stopped as soon as it passes the limit.
        val stream = CountingInputStream(ByteArray(10 * 64 * 1024))

        assertThat(readCapped(stream, limit = 64L * 1024)).isNull()
        assertThat(stream.consumed).isLessThan(10 * 64 * 1024)
    }

    @Test
    fun an_empty_file_is_an_attachment_with_no_bytes() {
        assertThat(readCapped(ByteArrayInputStream(ByteArray(0)), limit = 10)).isEqualTo(ByteArray(0))
    }

    /** A stream that counts the bytes its reader has taken, so a test can see how far a read went. */
    private class CountingInputStream(private val data: ByteArray) : java.io.InputStream() {
        private var at = 0
        val consumed: Int get() = at

        override fun read(): Int = if (at < data.size) data[at++].toInt() and 0xff else -1

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (at >= data.size) return -1
            val count = minOf(length, data.size - at)
            System.arraycopy(data, at, buffer, offset, count)
            at += count
            return count
        }
    }
}
