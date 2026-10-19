// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.barcode.zxing

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.common.DefaultAppDispatchers
import app.openscanner.engine.barcode.Symbology
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The reader on the device that will run it, over the corpus `tools/barcode/make_fixtures.py` writes (M1 1.7-07).
 *
 * Every picture was encoded by a **different** implementation from the one under test, then turned, put on a grey table,
 * blurred, made noisy and seen at an angle, so a pass is not the decoder agreeing with its own encoder. The whole corpus
 * must decode, and each file is named in the failure message so a regression says which code stopped reading.
 */
class ZxingCorpusTest {
    private val assets = InstrumentationRegistry.getInstrumentation().context.assets
    private val decoder = ZxingBarcodeDecoder(DefaultAppDispatchers(), tryHarder = true)

    private class Fixture(val file: String, val format: String, val variant: String, val expect: List<String>)

    private fun manifest(): List<Fixture> {
        val json = JSONArray(assets.open("barcodes/manifest.json").bufferedReader().use { it.readText() })
        return (0 until json.length()).map {
            val entry = json.getJSONObject(it)
            val expect = entry.getJSONArray("expect")
            Fixture(
                entry.getString("file"),
                entry.getString("format"),
                entry.getString("variant"),
                (0 until expect.length()).map(expect::getString),
            )
        }
    }

    private fun lumaOf(file: String): Triple<ByteArray, Int, Int> {
        val bitmap = assets.open("barcodes/$file").use { BitmapFactory.decodeStream(it) }
        val argb = bitmap.copy(Bitmap.Config.ARGB_8888, false)
        val pixels = IntArray(argb.width * argb.height)
        argb.getPixels(pixels, 0, argb.width, 0, 0, argb.width, argb.height)
        val luma = ByteArray(pixels.size) { ((pixels[it] shr 8) and 0xFF).toByte() }
        return Triple(luma, argb.width, argb.height)
    }

    @Test
    fun the_library_loaded() {
        assertTrue("os_barcode did not load", runBlocking { decoder.isAvailable() })
    }

    @Test
    fun every_code_in_the_corpus_is_read() {
        val failures = mutableListOf<String>()
        manifest().forEach { fixture ->
            val (luma, width, height) = lumaOf(fixture.file)
            val read = runBlocking { decoder.decode(luma, width, height) }
            if (read.none { it.text in fixture.expect }) {
                failures += "${fixture.file}: wanted ${fixture.expect}, read ${read.map { it.text }}"
            }
        }
        assertTrue("Not read:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun a_code_is_reported_as_the_kind_it_is() {
        val expected = mapOf(
            "qr_url__clean.png" to Symbology.QR_CODE,
            "datamatrix__clean.png" to Symbology.DATA_MATRIX,
            "pdf417__clean.png" to Symbology.PDF417,
            "aztec__clean.png" to Symbology.AZTEC,
            "ean13__clean.png" to Symbology.EAN_13,
            "ean8__clean.png" to Symbology.EAN_8,
            // zxing-cpp reports a UPC-A as the EAN-13 it is (the same bars with a leading zero), which is also the GTIN
            // the product is looked up by, so the test names the EAN-13 spelling.
            "upca__clean.png" to Symbology.EAN_13,
            "code128__clean.png" to Symbology.CODE_128,
            "code39__clean.png" to Symbology.CODE_39,
            "itf__clean.png" to Symbology.ITF,
        )
        expected.forEach { (file, symbology) ->
            val (luma, width, height) = lumaOf(file)
            val read = runBlocking { decoder.decode(luma, width, height) }
            assertEquals("$file: ${read.map { it.symbology }}", symbology, read.firstOrNull()?.symbology)
        }
    }

    @Test
    fun the_corners_lie_inside_the_picture_and_around_the_code() {
        val (luma, width, height) = lumaOf("qr_url__clean.png")
        val code = runBlocking { decoder.decode(luma, width, height) }.single()

        assertEquals(8, code.corners.size)
        assertTrue(code.corners.all { it in 0f..1f })
        // The code sits in the middle of the table, so the corners straddle the centre.
        assertTrue(code.corners.filterIndexed { i, _ -> i % 2 == 0 }.let { xs -> xs.min() < 0.5f && xs.max() > 0.5f })
        assertTrue(code.corners.filterIndexed { i, _ -> i % 2 == 1 }.let { ys -> ys.min() < 0.5f && ys.max() > 0.5f })
    }

    @Test
    fun utf8_text_survives_the_crossing() {
        val (luma, width, height) = lumaOf("qr_utf8__clean.png")
        val code = runBlocking { decoder.decode(luma, width, height) }.single()

        assertEquals("Grüße, 世界", code.text)
    }

    @Test
    fun a_picture_with_no_code_reads_nothing_and_does_not_throw() {
        val blank = ByteArray(640 * 480) { 128.toByte() }
        assertTrue(runBlocking { decoder.decode(blank, 640, 480) }.isEmpty())
        assertTrue(runBlocking { decoder.decode(ByteArray(10), 640, 480) }.isEmpty())
        assertTrue(runBlocking { decoder.decode(ByteArray(0), 0, 0) }.isEmpty())
    }
}
