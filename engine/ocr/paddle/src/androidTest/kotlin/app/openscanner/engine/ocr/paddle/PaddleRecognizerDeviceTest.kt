// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.common.DefaultAppDispatchers
import app.openscanner.core.common.DeviceTier
import app.openscanner.engine.ml.onnx.OrtRuntime
import app.openscanner.engine.ocr.OcrOutcome
import app.openscanner.engine.ocr.OcrRequest
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/**
 * The recogniser that ships, on the device that will run it (M1 1.8-02, plan "Tests: emulator").
 *
 * The host test runs the models through ONNX Runtime's desktop build; this runs the same files through the Android build,
 * loaded from the APK's own assets, over a page decoded from a JPEG exactly as the pipeline hands it one. The seconds it
 * takes are printed to the log: they are the first measurement of the engine's speed on Android, and a number that is
 * *not* a pass-or-fail threshold because an emulator's speed says little about a phone's.
 */
@RunWith(AndroidJUnit4::class)
class PaddleRecognizerDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val testContext = InstrumentationRegistry.getInstrumentation().context
    private val runtime = OrtRuntime(DeviceTier.T1_STANDARD)
    private val recogniser = PaddleRecognizer(
        runtime = runtime,
        dispatchers = DefaultAppDispatchers(),
        readFile = { path -> context.assets.open(path).use { it.readBytes() } },
    )

    @After
    fun close() = runtime.close()

    private fun jpeg(name: String): ByteArray {
        val bitmap = testContext.assets.open("ocr/$name").use { BitmapFactory.decodeStream(it) }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    @Test
    fun a_page_is_read_from_its_jpeg_on_the_android_runtime() {
        val started = System.nanoTime()
        val outcome = runBlocking {
            recogniser.recognize(OcrRequest(jpeg("prose_georgia.png"), "p1", listOf("en-US")))
        }
        val millis = (System.nanoTime() - started) / 1_000_000
        println("PaddleRecognizer on the device: prose_georgia.png in $millis ms")

        val result = (outcome as OcrOutcome.Recognised).result
        assertTrue(result.text, result.text.contains("It is a truth universally acknowledged"))
        assertTrue(result.text, result.text.contains("must be in want of a wife"))
        assertTrue(result.lines.size >= 10)
        assertEquals("en-US", result.languageTag)
    }

    @Test
    fun a_page_with_no_text_is_no_text_and_not_a_failure() {
        val blank = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFF0F0F0.toInt()) }
        val bytes = ByteArrayOutputStream().also { blank.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()

        val outcome = runBlocking { recogniser.recognize(OcrRequest(bytes, "p2", listOf("en"))) }

        assertEquals(OcrOutcome.NoText, outcome)
    }

    @Test
    fun a_script_the_bundled_models_cannot_read_is_said_so_and_not_guessed() {
        val outcome = runBlocking {
            recogniser.recognize(OcrRequest(jpeg("prose_georgia.png"), "p3", listOf("ja-JP", "zh-CN")))
        }

        assertTrue(outcome is OcrOutcome.Failed)
        assertEquals("ocr_language_unavailable", (outcome as OcrOutcome.Failed).reasonKey)
    }

    @Test
    fun garbage_bytes_are_a_failure_not_a_crash() {
        val outcome = runBlocking { recogniser.recognize(OcrRequest(byteArrayOf(1, 2, 3), "p4", listOf("en"))) }

        assertTrue(outcome is OcrOutcome.Failed)
    }

    @Test
    fun a_native_library_that_will_not_load_makes_the_engine_unavailable_not_a_failure_per_page() {
        // The bundled dictionary cannot be read, as when the native runtime is missing: the page fails and the engine says so.
        val broken = PaddleRecognizer(
            runtime = runtime,
            dispatchers = DefaultAppDispatchers(),
            readFile = { throw UnsatisfiedLinkError("native runtime missing") },
        )

        val outcome = runBlocking { broken.recognize(OcrRequest(jpeg("prose_georgia.png"), "p5", listOf("en"))) }

        assertTrue(outcome is OcrOutcome.Failed)
        assertFalse(broken.isAvailable)
    }
}
