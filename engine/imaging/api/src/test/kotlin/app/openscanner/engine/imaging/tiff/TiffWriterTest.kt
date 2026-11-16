// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.tiff

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.random.Random

class TiffWriterTest {
    private fun randomRgb(width: Int, height: Int, seed: Int): ByteArray {
        val random = Random(seed)
        return ByteArray(width * height * 3) { random.nextInt(256).toByte() }
    }

    /**
     * Mostly white rows with some black pixels, so the compressed forms are neither tiny nor enormous. The padding bits after the last
     * pixel of a row are zero, which is what the reader returns for them, so a round trip compares equal.
     */
    private fun randomBilevel(width: Int, height: Int, seed: Int): ByteArray {
        val random = Random(seed)
        val stride = (width + 7) / 8
        val bits = ByteArray(stride * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (random.nextInt(10) !=
                    0
                )
                    bits[y * stride + (x ushr 3)] = (bits[y * stride + (x ushr 3)].toInt() or (0x80 ushr (x and 7))).toByte()
            }
        }
        return bits
    }

    private fun writeWith(block: TiffWriter.() -> Unit): ByteArray {
        val sink = ByteArrayTiffSink()
        TiffWriter(sink).apply(block)
        return sink.toByteArray()
    }

    private fun <T : Throwable> failure(type: Class<T>, block: () -> Unit): T {
        try {
            block()
        } catch (thrown: Throwable) {
            if (type.isInstance(thrown)) {
                @Suppress("UNCHECKED_CAST")
                return thrown as T
            }
            throw thrown
        }
        throw AssertionError("expected ${type.simpleName}")
    }

    @Test
    fun the_file_starts_with_the_little_endian_header_and_a_directory_offset() {
        val file = writeWith { addPage(TiffBilevelPage(8, 1, 300, byteArrayOf(0xFF.toByte())), TiffCompression.NONE) }
        assertThat(file[0]).isEqualTo('I'.code.toByte())
        assertThat(file[1]).isEqualTo('I'.code.toByte())
        assertThat(file[2]).isEqualTo(42.toByte())
        assertThat(file[3]).isEqualTo(0.toByte())
        assertThat(MinimalTiffReader.read(file)).hasSize(1)
    }

    @Test
    fun a_colour_page_round_trips_with_its_samples_and_resolution() {
        val rgb = randomRgb(37, 23, 1)
        val file = writeWith { addPage(TiffRgbPage(37, 23, 300, rgb), TiffCompression.LZW) }
        val page = MinimalTiffReader.read(file).single()
        assertThat(page.width).isEqualTo(37)
        assertThat(page.height).isEqualTo(23)
        assertThat(page.dpi).isEqualTo(300)
        assertThat(page.compression).isEqualTo(5)
        assertThat(page.photometric).isEqualTo(2)
        assertThat(page.samplesPerPixel).isEqualTo(3)
        assertThat(page.bitsPerSample.toList()).containsExactly(8, 8, 8).inOrder()
        assertThat(page.pixels).isEqualTo(rgb)
    }

    @Test
    fun an_uncompressed_colour_page_round_trips() {
        val rgb = randomRgb(16, 9, 2)
        val file = writeWith { addPage(TiffRgbPage(16, 9, 200, rgb), TiffCompression.NONE) }
        val page = MinimalTiffReader.read(file).single()
        assertThat(page.compression).isEqualTo(1)
        assertThat(page.pixels).isEqualTo(rgb)
    }

    @Test
    fun a_bilevel_page_round_trips_with_ccitt_group_4() {
        val bits = randomBilevel(173, 61, 3)
        val file = writeWith { addPage(TiffBilevelPage(173, 61, 300, bits), TiffCompression.CCITT_G4) }
        val page = MinimalTiffReader.read(file).single()
        assertThat(page.compression).isEqualTo(4)
        // WhiteIsZero: fax decoders write black runs as 1 bits.
        assertThat(page.photometric).isEqualTo(0)
        assertThat(page.samplesPerPixel).isEqualTo(1)
        assertThat(page.bitsPerSample.toList()).containsExactly(1).inOrder()
        assertThat(page.stripCount).isEqualTo(1)
        assertThat(page.rowsPerStrip).isEqualTo(61)
        assertThat(page.pixels).isEqualTo(bits)
    }

    @Test
    fun a_bilevel_page_round_trips_with_lzw() {
        val bits = randomBilevel(90, 40, 4)
        val file = writeWith { addPage(TiffBilevelPage(90, 40, 200, bits), TiffCompression.LZW) }
        assertThat(MinimalTiffReader.read(file).single().pixels).isEqualTo(bits)
    }

    @Test
    fun an_uncompressed_bilevel_page_round_trips() {
        val bits = randomBilevel(9, 5, 5)
        val file = writeWith { addPage(TiffBilevelPage(9, 5, 72, bits), TiffCompression.NONE) }
        assertThat(MinimalTiffReader.read(file).single().pixels).isEqualTo(bits)
    }

    @Test
    fun a_tall_colour_page_is_split_into_strips_that_each_decode() {
        val rgb = randomRgb(64, 1500, 6)
        val file = writeWith { addPage(TiffRgbPage(64, 1500, 150, rgb), TiffCompression.LZW) }
        val page = MinimalTiffReader.read(file).single()
        assertThat(page.stripCount).isGreaterThan(1)
        assertThat(page.rowsPerStrip).isLessThan(1500)
        assertThat(page.pixels).isEqualTo(rgb)
    }

    @Test
    fun several_pages_are_chained_in_the_order_they_were_added() {
        val first = randomRgb(10, 10, 7)
        val second = randomBilevel(33, 12, 8)
        val third = randomRgb(3, 2, 9)
        val file = writeWith {
            addPage(TiffRgbPage(10, 10, 300, first), TiffCompression.LZW)
            addPage(TiffBilevelPage(33, 12, 300, second), TiffCompression.CCITT_G4)
            addPage(TiffRgbPage(3, 2, 150, third), TiffCompression.NONE)
            assertThat(pageCount).isEqualTo(3)
        }
        val pages = MinimalTiffReader.read(file)
        assertThat(pages.map { it.width }).containsExactly(10, 33, 3).inOrder()
        assertThat(pages.map { it.dpi }).containsExactly(300, 300, 150).inOrder()
        assertThat(pages[0].pixels).isEqualTo(first)
        assertThat(pages[1].pixels).isEqualTo(second)
        assertThat(pages[2].pixels).isEqualTo(third)
    }

    @Test
    fun an_odd_sized_value_keeps_the_directories_on_word_boundaries() {
        // A page of width 1 with an odd byte count in every value is the awkward case for the alignment rules.
        val file = writeWith {
            addPage(TiffBilevelPage(1, 3, 300, byteArrayOf(0x00, 0x80.toByte(), 0x00)), TiffCompression.LZW)
            addPage(TiffRgbPage(5, 1, 300, randomRgb(5, 1, 10)), TiffCompression.LZW)
        }
        assertThat(file.size % 2).isEqualTo(0)
        val pages = MinimalTiffReader.read(file)
        assertThat(pages).hasSize(2)
        assertThat(pages[1].pixels).isEqualTo(randomRgb(5, 1, 10))
    }

    @Test
    fun ccitt_group_4_is_refused_for_a_colour_page() {
        val refused = failure(IllegalArgumentException::class.java) {
            writeWith { addPage(TiffRgbPage(4, 4, 300, randomRgb(4, 4, 11)), TiffCompression.CCITT_G4) }
        }
        assertThat(refused.message).contains("bilevel")
    }

    @Test
    fun a_bilevel_page_with_the_wrong_number_of_bytes_is_refused() {
        failure(IllegalArgumentException::class.java) { TiffBilevelPage(9, 2, 300, ByteArray(3)) }
    }

    @Test
    fun a_colour_page_with_the_wrong_number_of_bytes_is_refused() {
        failure(IllegalArgumentException::class.java) { TiffRgbPage(2, 2, 300, ByteArray(11)) }
    }

    @Test
    fun a_page_needs_a_resolution() {
        failure(IllegalArgumentException::class.java) { TiffBilevelPage(8, 1, 0, ByteArray(1)) }
    }

    @Test
    fun a_writer_starts_only_on_an_empty_sink() {
        val sink = ByteArrayTiffSink().apply { write(byteArrayOf(1)) }
        failure(IllegalArgumentException::class.java) { TiffWriter(sink) }
    }

    @Test
    fun the_memory_sink_refuses_to_overwrite_bytes_it_does_not_have() {
        val sink = ByteArrayTiffSink().apply { write(byteArrayOf(1, 2, 3)) }
        failure(IllegalArgumentException::class.java) { sink.overwrite(2, byteArrayOf(9, 9)) }
        sink.overwrite(1, byteArrayOf(9, 9))
        assertThat(sink.toByteArray().toList()).containsExactly(1.toByte(), 9.toByte(), 9.toByte()).inOrder()
    }

    @Test
    fun the_memory_sink_grows_past_its_first_buffer() {
        val sink = ByteArrayTiffSink()
        repeat(10_000) { sink.write(byteArrayOf((it and 0xFF).toByte())) }
        assertThat(sink.position).isEqualTo(10_000L)
        assertThat(sink.toByteArray()[9_999]).isEqualTo((9_999 and 0xFF).toByte())
    }
}
