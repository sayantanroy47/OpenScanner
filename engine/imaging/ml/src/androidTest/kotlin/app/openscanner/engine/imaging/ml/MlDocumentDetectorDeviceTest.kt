// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.ml

import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.common.DeviceTier
import app.openscanner.engine.imaging.DetectionSource
import app.openscanner.engine.imaging.LumaImage
import app.openscanner.engine.ml.onnx.OrtRuntime
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.hypot

/**
 * The learned detector on the device lane (M1 1.3-08, plan "Tests: emulator").
 *
 * The host test runs the model on ONNX Runtime's desktop build. This is the same model on the Android build of
 * the runtime - the one that ships - on the emulator's x86_64 image, loaded from the APK's own assets. If the
 * two disagree about a frame, one of the builds is not running the graph it was given, and that is exactly what
 * a host-only lane could never see.
 */
@RunWith(AndroidJUnit4::class)
class MlDocumentDetectorDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val testContext = InstrumentationRegistry.getInstrumentation().context
    private val runtime = OrtRuntime(DeviceTier.T1_STANDARD)

    @After
    fun close() = runtime.close()

    private fun frame(name: String): LumaImage {
        val bitmap = testContext.assets.open("detector/$name").use { BitmapFactory.decodeStream(it) }
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return LumaImage(bitmap.width, bitmap.height, ByteArray(pixels.size) { (pixels[it] and 0xFF).toByte() })
    }

    private fun labels(): List<List<String>> =
        testContext.assets.open("detector/labels.csv").bufferedReader().readLines().drop(1).map { it.split(',') }

    @Test
    fun the_model_in_the_apk_finds_pages_on_the_android_runtime() {
        val detector = MlDocumentDetector(
            runtime,
            { context.assets.open(PageCornerModel.ASSET_PATH).use { it.readBytes() } },
        )
        var present = 0
        var found = 0
        labels().forEach { cells ->
            if (cells[1] != "1") return@forEach
            present++
            val f = frame(cells[0])
            val result = detector.detectBlocking(f)
            assertEquals(DetectionSource.ML, result.source)
            val longest = maxOf(f.width, f.height).toFloat()
            val worst = result.quad.points.withIndex().maxOf { (i, p) ->
                val dx = (p.x - cells[2 + 2 * i].toFloat()) * f.width
                val dy = (p.y - cells[3 + 2 * i].toFloat()) * f.height
                hypot(dx, dy) / longest
            }
            if (result.isUsable && worst <= 0.03f) found++
        }
        assertTrue("only $found of $present held-out pages were found", found.toFloat() / present >= 0.75f)
        assertTrue(detector.isAvailable)
    }

    @Test
    fun a_corrupt_model_falls_back_on_the_device_too() {
        val reasons = mutableListOf<String>()
        val detector = MlDocumentDetector(runtime, { ByteArray(256) }, onUnavailable = { reasons += it })
        detector.detectBlocking(LumaImage(32, 32, ByteArray(32 * 32)))
        assertEquals(false, detector.isAvailable)
        assertEquals(1, reasons.size)
    }
}
