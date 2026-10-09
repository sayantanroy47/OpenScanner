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
import app.openscanner.core.domain.ops.BrushPaths
import app.openscanner.core.domain.ops.BrushStroke
import app.openscanner.core.domain.ops.ColorDropoutOp
import app.openscanner.core.domain.ops.FadedRestoreOp
import app.openscanner.core.domain.ops.GridRemovalOp
import app.openscanner.core.domain.ops.InpaintOp
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.FilterRef
import app.openscanner.core.model.Quad
import app.openscanner.core.model.RecipeOp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The clean-up operations through the app's real render pipeline and the real JPEG codec (M1 1.19-01, 1.19-02).
 *
 * The pages are drawn here with the system's own font; they are not photographs, so these show that each operation does its
 * job end to end, not how it fares on every real page.
 */
@RunWith(AndroidJUnit4::class)
class CleanUpDeviceTest {
    @get:org.junit.Rule
    val clean = CleanLibraryRule()

    private val container: AppContainer
        get() = (ApplicationProvider.getApplicationContext<android.app.Application>() as OpenScannerApplication)
            .container

    private val width = 1000
    private val height = 1400

    private fun paint(colour: Int, size: Float = 34f) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colour
        textSize = size
        strokeWidth = 3f
        typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
    }

    private fun page(background: Int = Color.WHITE, draw: Canvas.() -> Unit): Bitmap {
        val bitmap = createBitmap(width, height)
        bitmap.eraseColor(background)
        Canvas(bitmap).draw()
        return bitmap
    }

    private fun documentOf(bitmap: Bitmap): DocumentId = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val folder = File(context.cacheDir, "cleanup-${System.nanoTime()}").apply { mkdirs() }
        val file = File(folder, "page.jpg")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        container.importJob.run(ImportRequest(listOf(StagedFile(file, "page.jpg")))).documents.single()
    }

    /** Rendered with the filter off, so the operation's own effect is what is measured and not the default clean-up. */
    private suspend fun render(id: DocumentId, ops: List<RecipeOp>): Bitmap {
        val repository = container.documentRepository
        val page = repository.pages(id).first()
        repository.updateRecipe(
            page.id,
            page.recipe.copy(
                quad = Quad.FULL,
                capturedQuad = Quad.FULL,
                ops = ops,
                filter = FilterRef(FilterIds.ORIGINAL),
            ),
        )
        val rendered = container.pageRenderer.render(repository.page(page.id)!!).getOrNull()!!
        return UprightBitmap.decodeFile(rendered.path)!!
    }

    private fun grey(bitmap: Bitmap, x: Int, y: Int): Int {
        val c = bitmap[x, y]
        return (Color.red(c) + Color.green(c) + Color.blue(c)) / 3
    }

    /** The mean grey of the paper between the lines, away from any ink. */
    private fun paperGrey(bitmap: Bitmap): Int {
        var sum = 0L
        var n = 0
        for (y in 60 until 100 step 2) {
            for (x in 60 until bitmap.width - 60 step 4) {
                sum += grey(bitmap, x, y)
                n++
            }
        }
        return (sum / n).toInt()
    }

    @Test
    fun aFadedReceiptGetsWhitePaperAndDarkInk() = runBlocking {
        // Grey paper, a shadow across one side and ink that is only a little darker than the paper: a receipt left in the sun.
        val faded = page(Color.rgb(196, 196, 196)) {
            val ink = paint(Color.rgb(150, 150, 150), 30f)
            for (line in 0 until 16) drawText("Item $line ..... ${line * 3 + 2}.50", 80f, 160f + line * 70f, ink)
            val shade = Paint().apply {
                shader =
                    android.graphics.LinearGradient(
                        0f, 0f, 1000f, 0f, 0x00000000, 0x55000000, android.graphics.Shader.TileMode.CLAMP,
                    )
            }
            drawRect(0f, 0f, 1000f, 1400f, shade)
        }
        val id = documentOf(faded)
        val before = render(id, emptyList())

        val after = render(id, listOf(FadedRestoreOp.SCHEMA.op()))

        // The paper is whiter on both sides of the shadow, and the ink stands out more against it.
        assertTrue("left ${grey(after, 70, 80)}", grey(after, 70, 80) >= 225)
        assertTrue("right ${grey(after, 930, 80)}", grey(after, 930, 80) >= 225)
        assertTrue("paper ${paperGrey(before)} -> ${paperGrey(after)}", paperGrey(after) > paperGrey(before) + 20)
        var darkest = 255
        for (y in 130 until 175) for (x in 80 until 400) darkest = minOf(darkest, grey(after, x, y))
        assertTrue("darkest ink $darkest", darkest < 110)
    }

    @Test
    fun theColourThatIsAskedForIsDroppedAndTheBlackStays() = runBlocking {
        val form = page {
            val blue = paint(Color.rgb(40, 70, 210), 34f)
            val black = paint(Color.BLACK, 34f)
            drawText("PRINTED FORM BOX", 80f, 150f, blue)
            drawRect(70f, 180f, 900f, 184f, blue)
            drawText("Handwritten answer", 80f, 300f, black)
        }
        val id = documentOf(form)

        val before = render(id, emptyList())
        val after = render(id, listOf(ColorDropoutOp.SCHEMA.op(mapOf("color" to "blue"))))

        var blueBefore = 0
        var blueLeft = 0
        for (y in 110 until 190) {
            for (x in 70 until 900) {
                if (grey(before, x, y) < 200) blueBefore++
                if (grey(after, x, y) < 200) blueLeft++
            }
        }
        var blackInk = 0
        for (y in 265 until 310) for (x in 80 until 500) if (grey(after, x, y) < 120) blackInk++
        // Anti-aliased edges and JPEG ringing leave a few stray pixels; what matters is that the colour is gone.
        assertTrue("dropped-colour pixels left $blueLeft of $blueBefore", blueLeft * 100 < blueBefore)
        assertTrue("black ink pixels $blackInk", blackInk > 200)
    }

    @Test
    fun aRuledGridGoesAndTheWritingOnItStays() = runBlocking {
        val sheet = page {
            val rule = Paint().apply {
                color = Color.rgb(60, 60, 60)
                strokeWidth = 3f
            }
            for (x in 40..960 step 60) drawLine(x.toFloat(), 40f, x.toFloat(), 1360f, rule)
            for (y in 40..1360 step 60) drawLine(40f, y.toFloat(), 960f, y.toFloat(), rule)
            drawText("HELLO", 110f, 255f, paint(Color.BLACK, 70f))
        }
        val id = documentOf(sheet)

        val after = render(id, listOf(GridRemovalOp.SCHEMA.op()))

        val dump = (385..475).joinToString(" ") { grey(after, it, 400).toString() } + " | col " +
            (385..415).joinToString(" ") { grey(after, 460, it).toString() }
        assertEquals(dump, dump)
        // Between the letters' rows: a stretch of rule that used to be dark is paper now.
        var darkOnRules = 0
        for (x in 400 until 900) for (dy in -1..1) if (grey(after, x, 400 + dy) < 160) darkOnRules++
        assertEquals("rule pixels left $dump", 0, darkOnRules)
        var letters = 0
        for (y in 200 until 262) for (x in 110 until 330) if (grey(after, x, y) < 120) letters++
        assertTrue("letter pixels $letters", letters > 300)
    }

    @Test
    fun rubbingOutAStampPaintsItWithThePaperAndTheRestIsUntouched() = runBlocking {
        val stamped = page {
            val ink = paint(Color.BLACK, 34f)
            for (line in 0 until 12) drawText("Line $line of text on the page", 80f, 150f + line * 90f, ink)
            val stamp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(200, 30, 30) }
            drawRect(600f, 1100f, 900f, 1250f, stamp)
        }
        val id = documentOf(stamped)
        val reference = render(id, emptyList())
        val stroke = BrushStroke(radius = 150, points = listOf(580 to 840, 750 to 840, 920 to 840))
        val ops = listOf(InpaintOp.SCHEMA.op(mapOf(InpaintOp.PATHS to BrushPaths.encode(listOf(stroke)))))

        val after = render(id, ops)

        assertEquals(reference.width, after.width)
        // The stamp, drawn over by the stroke (thousandths of the width/height of the render), is paper.
        var red = 0
        for (y in 1100 until 1250) {
            for (x in 600 until 900) {
                val c = after[x, y]
                if (Color.red(c) > 150 && Color.green(c) < 100) red++
            }
        }
        assertEquals("stamp pixels left", 0, red)
        // Far from the stroke the text is exactly as it was.
        var differing = 0
        for (y in 100 until 700 step 2) {
            for (x in 60 until 500 step 2) {
                if (kotlin.math.abs(grey(after, x, y) - grey(reference, x, y)) > 16) differing++
            }
        }
        assertEquals("text pixels that differ", 0, differing)
    }
}
