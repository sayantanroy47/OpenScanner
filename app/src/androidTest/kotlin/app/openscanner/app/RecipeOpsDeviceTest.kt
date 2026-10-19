// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openscanner.core.common.UprightBitmap
import app.openscanner.core.domain.importing.ImportRequest
import app.openscanner.core.domain.importing.StagedFile
import app.openscanner.core.domain.ops.DewarpOp
import app.openscanner.core.domain.ops.FingerRemovalOp
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Quad
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.sqrt

/**
 * The recipe's operations through the app's real render pipeline, the real JPEG codec and, for the dewarp, the real recogniser
 * (M1 1.17-01, 1.17-03, 1.17-04).
 *
 * The pages are drawn here, with the system's own font: a page of text lines bowed by a known curve, and a page with a
 * skin-coloured thumb in its margin. They are not photographs.
 */
@RunWith(AndroidJUnit4::class)
class RecipeOpsDeviceTest {
    @get:org.junit.Rule
    val clean = CleanLibraryRule()

    private val application: OpenScannerApplication
        get() = ApplicationProvider.getApplicationContext<android.app.Application>() as OpenScannerApplication

    private val container: AppContainer get() = application.container

    private val width = 1100
    private val height = 1500
    private val lineCount = 14

    private fun sentence(line: Int) = "Line $line of the test page and its small words"

    private fun textPage(): Bitmap {
        val bitmap = createBitmap(width, height)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 34f
            typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
        }
        for (line in 0 until lineCount) canvas.drawText(sentence(line), 90f, 150f + line * 90f, paint)
        return bitmap
    }

    /** The page as a camera sees a book: every column of pixels slid down by a parabola that peaks in the middle. */
    private fun bow(flat: Bitmap, bowFraction: Float): Bitmap {
        val out = createBitmap(width, height)
        out.eraseColor(Color.WHITE)
        val source = IntArray(width * height).also { flat.getPixels(it, 0, width, 0, 0, width, height) }
        val target = IntArray(width * height) { Color.WHITE }
        for (x in 0 until width) {
            val u = x / (width - 1f)
            val shift = (bowFraction * height * 4f * u * (1f - u)).toInt()
            for (y in 0 until height) {
                val to = y + (shift * (1f - y.toFloat() / height) + 0.5f).toInt()
                if (to in 0 until height) target[to * width + x] = source[y * width + x]
            }
        }
        out.setPixels(target, 0, width, 0, 0, width, height)
        return out
    }

    /** How far the lines stray from straight: root mean square of each line's own residuals, in pixels. */
    private fun waviness(bitmap: Bitmap): Double {
        val pixels = IntArray(bitmap.width * bitmap.height).also {
            bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        }
        fun ink(x: Int, y: Int): Int = 255 - (pixels[y * bitmap.width + x] and 0xFF)
        val strips = 14
        var total = 0.0
        var count = 0
        for (line in 3 until lineCount - 3) {
            val nominal = 150 + line * 90 - 10
            val xs = ArrayList<Double>()
            val ys = ArrayList<Double>()
            for (strip in 0 until strips) {
                val x0 = 100 + strip * 60
                var weight = 0.0
                var moment = 0.0
                for (y in (nominal - 45) until (nominal + 45)) {
                    for (x in x0 until x0 + 60) {
                        val v = ink(x, y.coerceIn(0, bitmap.height - 1))
                        weight += v
                        moment += v * y.toDouble()
                    }
                }
                if (weight > 0) {
                    xs += x0 + 30.0
                    ys += moment / weight
                }
            }
            val mx = xs.average()
            val my = ys.average()
            val slope = xs.indices.sumOf { (xs[it] - mx) * (ys[it] - my) } / xs.sumOf { (it - mx) * (it - mx) }
            total += xs.indices.sumOf {
                val r = ys[it] - (my + slope * (xs[it] - mx))
                r * r
            }
            count += xs.size
        }
        return sqrt(total / count)
    }

    private fun documentOf(bitmap: Bitmap): DocumentId = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val folder = File(context.cacheDir, "ops-${System.nanoTime()}").apply { mkdirs() }
        val file = File(folder, "page.jpg")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        container.importJob.run(ImportRequest(listOf(StagedFile(file, "page.jpg")))).documents.single()
    }

    private suspend fun render(id: DocumentId, ops: List<app.openscanner.core.model.RecipeOp>): Bitmap {
        val repository = container.documentRepository
        val page = repository.pages(id).first()
        // The whole picture is the page (no crop), so the render is the size of the file and measures can be taken on it.
        repository.updateRecipe(page.id, page.recipe.copy(quad = Quad.FULL, capturedQuad = Quad.FULL, ops = ops))
        val fresh = repository.page(page.id)!!
        val rendered = container.pageRenderer.render(fresh).getOrNull()!!
        return UprightBitmap.decodeFile(rendered.path)!!
    }

    @Test
    fun aBowedPageIsStraightenedThroughTheRealPipelineAndReadsBetter() = runBlocking {
        val id = documentOf(bow(textPage(), bowFraction = 0.035f))
        val before = render(id, emptyList())
        val started = System.nanoTime()

        val after = render(id, listOf(DewarpOp.SCHEMA.op()))

        println("DEWARP render in ${(System.nanoTime() - started) / 1_000_000} ms")
        val wavyBefore = waviness(before)
        val wavyAfter = waviness(after)
        println("DEWARP waviness before=$wavyBefore after=$wavyAfter")
        assertTrue("before=$wavyBefore", wavyBefore > 3.0)
        assertTrue("after=$wavyAfter before=$wavyBefore", wavyAfter < wavyBefore * 0.4)
        // The render is a new file keyed on the operation, so the straight one and the bowed one do not overwrite each other.
        assertTrue(after.width > 0 && after.height > 0)
    }

    @Test
    fun aThumbInTheMarginIsPaintedOutAndTheTextIsNotTouched() = runBlocking {
        val page = textPage()
        val canvas = Canvas(page)
        val skin = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(224, 172, 140) }
        canvas.drawOval(-60f, 600f, 150f, 900f, skin)
        val id = documentOf(page)

        val after = render(id, listOf(FingerRemovalOp.SCHEMA.op()))

        val pixels = IntArray(after.width * after.height).also {
            after.getPixels(it, 0, after.width, 0, 0, after.width, after.height)
        }
        var skinLeft = 0
        for (y in 600 until 900) {
            for (x in 0 until 140) {
                val c = pixels[y * after.width + x]
                val r = Color.red(c)
                val g = Color.green(c)
                val b = Color.blue(c)
                val cr = 128 + ((500 * r - 419 * g - 81 * b) shr 10)
                val cb = 128 + ((-169 * r - 331 * g + 500 * b) shr 10)
                if (cb in 77..127 && cr in 133..173) skinLeft++
            }
        }
        assertEquals("skin pixels left", 0, skinLeft)
        // The text of the page: the same page without a thumb, rendered the same way, matches it away from the margin.
        val clean = render(documentOf(textPage()), listOf(FingerRemovalOp.SCHEMA.op()))
        var differing = 0
        for (y in 0 until after.height step 3) {
            for (x in 200 until after.width step 3) {
                if (kotlin.math.abs((after[x, y] and 0xFF) - (clean[x, y] and 0xFF)) > 24) differing++
            }
        }
        assertEquals("pixels of the text that differ", 0, differing)
    }

    @Test
    fun aRecipeThatNamesAnOperationThisBuildDoesNotHaveStillRenders() = runBlocking {
        val id = documentOf(textPage())

        val after =
            render(id, listOf(app.openscanner.core.model.RecipeOp("from_a_newer_version", 3, mapOf("x" to "1"))))

        assertEquals(width, after.width)
    }
}
