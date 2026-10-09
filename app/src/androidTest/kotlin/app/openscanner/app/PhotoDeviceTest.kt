// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openscanner.core.domain.importing.ImportRequest
import app.openscanner.core.domain.importing.StagedFile
import app.openscanner.core.domain.photo.GlareFusion
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.FilterRef
import app.openscanner.core.model.Quad
import app.openscanner.engine.imaging.codec.NativePixelCodec
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.random.Random

/**
 * Three shots of a glossy print, each with the lamp's reflection in a different place and the hand a little off, combined
 * through the app's own page moves and JPEG codec (M1 1.20-01, FR-CAP-022).
 *
 * The print and the reflections are drawn here; they are not photographs, so this shows the chain works and how it measures on a
 * clean synthetic case, not how real glossy prints behave.
 */
@RunWith(AndroidJUnit4::class)
class PhotoDeviceTest {
    @get:org.junit.Rule
    val clean = CleanLibraryRule()

    private val container: AppContainer
        get() = (ApplicationProvider.getApplicationContext<android.app.Application>() as OpenScannerApplication)
            .container

    private val width = 1200
    private val height = 800

    /** A coloured, busy print, larger than a shot so that a shot can be taken from a slightly different place. */
    private fun print(): Bitmap {
        val bitmap = createBitmap(width + 80, height + 80)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(90, 110, 140))
        val random = Random(11)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        repeat(260) {
            paint.color = Color.rgb(random.nextInt(30, 215), random.nextInt(30, 215), random.nextInt(30, 215))
            val x = random.nextInt(0, width + 80).toFloat()
            val y = random.nextInt(0, height + 80).toFloat()
            canvas.drawCircle(x, y, random.nextInt(12, 70).toFloat(), paint)
        }
        return bitmap
    }

    private fun shot(
        print: Bitmap,
        ox: Int,
        oy: Int,
        glareX: Float,
        glareY: Float,
        folder: File,
        name: String,
    ): StagedFile {
        val out = Bitmap.createBitmap(print, ox, oy, width, height).copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = RadialGradient(
            glareX, glareY, 130f,
            intArrayOf(Color.WHITE, Color.WHITE, Color.argb(0, 255, 255, 255)),
            floatArrayOf(0f, 0.75f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(glareX, glareY, 130f, paint)
        val file = File(folder, name)
        file.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        return StagedFile(file, name)
    }

    private suspend fun awaitIdle(id: DocumentId) {
        var quiet = 0
        repeat(240) {
            val state = container.documentRepository.document(id)?.processingState
            quiet = if (state != null && state.isBusy) 0 else quiet + 1
            if (quiet >= 3) return
            delay(500)
        }
    }

    @Test
    fun threeShotsWithTheReflectionInDifferentPlacesLoseMostOfTheGlare() = runBlocking {
        val print = print()
        val cache = ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir
        val folder = File(cache, "photo-${System.nanoTime()}").apply { mkdirs() }
        val files = listOf(
            shot(print, 40, 40, 300f, 250f, folder, "0.jpg"),
            shot(print, 46, 36, 850f, 520f, folder, "1.jpg"),
            shot(print, 33, 45, 560f, 650f, folder, "2.jpg"),
        )
        val id = container.importJob.run(ImportRequest(files)).documents.single()
        awaitIdle(id)
        val repository = container.documentRepository
        for (page in repository.pages(id)) {
            repository.updateRecipe(
                page.id,
                page.recipe.copy(
                    quad = Quad.FULL,
                    capturedQuad = Quad.FULL,
                    filter = FilterRef(FilterIds.ORIGINAL),
                    orientationChecked = true,
                    straighten = 0f,
                ),
            )
        }
        container.documentPipeline.process(id)
        val shots = repository.pages(id)
        assertEquals(3, shots.size)
        val before = shots.map { page ->
            GlareFusion.glareShare(NativePixelCodec.decode(File(page.renderPath ?: page.originalPath).readBytes())!!)
        }

        val started = System.nanoTime()
        val result = container.pageMoves.fuseGlare(shots.map { it.id })
        println("PHOTO fusion in ${(System.nanoTime() - started) / 1_000_000} ms: ${result.errorOrNull()}")
        assertTrue("fusion failed: ${result.errorOrNull()}", result.isSuccess)

        val after = repository.pages(id)
        assertEquals(1, after.size)
        val fused = NativePixelCodec.decode(File(after.single().originalPath).readBytes())!!
        val share = GlareFusion.glareShare(fused)
        println("PHOTO glare before=$before after=$share reduction=${result.getOrNull()!!.glareReduction}")
        assertTrue("glare before $before", before.all { it > 0.02f })
        assertTrue("glare after $share before $before", share < before.average().toFloat() * 0.2f)

        result.getOrNull()!!.undo()
        assertEquals(3, repository.pages(id).size)
    }
}
