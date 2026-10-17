// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.tiff

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile
import kotlin.random.Random

class RandomAccessTiffSinkTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun a_multi_page_tiff_written_to_a_file_reads_back_page_for_page() {
        val file = temp.newFile("pages.tif")
        val random = Random(12)
        val first = ByteArray(20 * 11 * 3) { random.nextInt(256).toByte() }
        // Eight pixels a row is exactly one byte a row, so no padding bits need to agree with the reader's.
        val second = ByteArray(4) { random.nextInt(256).toByte() }
        RandomAccessFile(file, "rw").use { raf ->
            val writer = TiffWriter(RandomAccessTiffSink(raf))
            writer.addPage(TiffRgbPage(20, 11, 300, first), TiffCompression.LZW)
            writer.addPage(TiffBilevelPage(8, 4, 300, second), TiffCompression.CCITT_G4)
            assertThat(writer.pageCount).isEqualTo(2)
        }

        val pages = MinimalTiffReader.read(file.readBytes())
        assertThat(pages).hasSize(2)
        assertThat(pages[0].pixels).isEqualTo(first)
        assertThat(pages[1].pixels).isEqualTo(second)
    }

    @Test
    fun the_sink_reports_the_length_of_the_file_as_its_position() {
        val file = temp.newFile("position.bin")
        RandomAccessFile(file, "rw").use { raf ->
            val sink = RandomAccessTiffSink(raf)
            assertThat(sink.position).isEqualTo(0L)
            sink.write(byteArrayOf(1, 2, 3, 4))
            assertThat(sink.position).isEqualTo(4L)
            sink.overwrite(1, byteArrayOf(9))
            assertThat(file.readBytes().toList()).containsExactly(1.toByte(), 9.toByte(), 3.toByte(), 4.toByte()).inOrder()
            assertThat(sink.position).isEqualTo(4L)
        }
    }
}
