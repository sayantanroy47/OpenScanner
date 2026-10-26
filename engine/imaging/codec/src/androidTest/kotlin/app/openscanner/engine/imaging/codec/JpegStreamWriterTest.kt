// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.codec

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A JPEG written in bands (M1 1.11-12): the rows arrive in pieces and the file is the picture they make. */
@RunWith(AndroidJUnit4::class)
class JpegStreamWriterTest {
    private val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir

    private fun band(width: Int, rows: Int, value: Int) = ByteArray(width * rows * 3) { value.toByte() }

    @Test
    fun bands_written_one_after_another_make_one_jpeg_of_the_whole_size() {
        val file = File(dir, "bands.jpg")
        val writer = assertNotNull(JpegStreamWriter.open(file, 64, 300, 90))

        assertTrue(writer.write(band(64, 100, 20), 100))
        assertTrue(writer.write(band(64, 100, 128), 100))
        assertTrue(writer.write(band(64, 100, 235), 100))
        assertTrue(writer.finish())

        val decoded = JpegCodec.decode(file.readBytes()).getOrNull()!!
        assertEquals(64, decoded.width)
        assertEquals(300, decoded.height)
        // The middle of each band is the value it was written with, near enough for a JPEG.
        listOf(50 to 20, 150 to 128, 250 to 235).forEach { (row, value) ->
            val pixel = decoded.pixels[(row * 64 + 32) * 3].toInt() and 0xFF
            assertTrue(kotlin.math.abs(pixel - value) <= 4, "row $row is $pixel, wrote $value")
        }
    }

    @Test
    fun a_writer_finished_short_or_closed_early_leaves_no_file_and_an_impossible_size_is_refused() {
        val short = File(dir, "short.jpg")
        val writer = assertNotNull(JpegStreamWriter.open(short, 32, 100, 90))
        assertTrue(writer.write(band(32, 40, 200), 40))
        assertFalse(writer.finish())
        assertFalse(short.exists())

        val closed = File(dir, "closed.jpg")
        JpegStreamWriter.open(closed, 32, 10, 90)!!.close()
        assertFalse(closed.exists())

        assertNull(JpegStreamWriter.open(File(dir, "huge.jpg"), 10, 70_000, 90))
    }

    @Test
    fun a_refused_write_closes_the_writer_so_later_calls_do_not_reach_the_encoder() {
        val file = File(dir, "refused.jpg")
        val writer = assertNotNull(JpegStreamWriter.open(file, 32, 100, 90))
        assertTrue(writer.write(band(32, 40, 200), 40))
        // Two rows promised from a buffer that holds one: the write is refused and the writer is closed.
        assertFalse(writer.write(band(32, 1, 0), 2))
        assertFalse(writer.write(band(32, 40, 200), 40))
        assertFalse(writer.finish())
        assertFalse(file.exists())
    }
}
