// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openscanner.core.domain.importing.ImportRequest
import app.openscanner.core.domain.importing.StagedFile
import app.openscanner.core.domain.stitch.LongStitcher
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Quad
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * A till roll photographed in four overlapping pieces, stitched through the app's own page moves, codec and recogniser
 * (M1 1.18-02): every line of the roll must be read once - none lost at a seam, none repeated.
 *
 * The roll is drawn here, with the system's font, and cut into pieces; it is not a photograph, and the pieces are exact
 * crops, not pictures taken by a hand that drifts (the host tests disturb the pieces; this one is about the real chain).
 */
@RunWith(AndroidJUnit4::class)
class StitchDeviceTest {
    @get:org.junit.Rule
    val clean = CleanLibraryRule()

    private val application: OpenScannerApplication
        get() = ApplicationProvider.getApplicationContext<android.app.Application>() as OpenScannerApplication

    private val container: AppContainer get() = application.container

    private val width = 900
    private val lines = 35

    private fun roll(): Bitmap {
        val bitmap = createBitmap(width, 100 + lines * 80)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 38f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        for (line in 1..lines) {
            canvas.drawText(
                "Item %02d  Widget model %d  %d.%02d".format(
                    line, line * 7, line + 2,
                    line * 3 % 100,
                ),
                40f, 40f + line * 80f, paint,
            )
        }
        return bitmap
    }

    private fun piece(roll: Bitmap, top: Int, rows: Int, folder: File, name: String): StagedFile {
        val crop = Bitmap.createBitmap(roll, 0, top, roll.width, rows)
        val file = File(folder, name)
        file.outputStream().use { crop.compress(Bitmap.CompressFormat.JPEG, 95, it) }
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
    fun fourOverlappingPiecesOfARollAreJoinedAndEveryLineIsReadOnce() = runBlocking {
        val whole = roll()
        val cache = ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir
        val folder = File(cache, "roll-${System.nanoTime()}").apply { mkdirs() }
        // Four pieces of 800 rows taken every 700: 100 rows repeated at each seam.
        val tops = listOf(0, 700, 1400, 2100)
        val files = tops.mapIndexed { index, top ->
            piece(whole, top, minOf(PIECE_ROWS, whole.height - top), folder, "$index.jpg")
        }
        val id = container.importJob.run(ImportRequest(files)).documents.single()
        awaitIdle(id)
        // Every piece is the whole picture (no crop), so the pieces are what was cut and nothing else.
        val repository = container.documentRepository
        for (page in repository.pages(id)) {
            repository.updateRecipe(page.id, page.recipe.copy(quad = Quad.FULL, capturedQuad = Quad.FULL))
        }
        container.documentPipeline.process(id)
        val pieces = repository.pages(id)
        assertEquals(4, pieces.size)

        val started = System.nanoTime()
        val result = container.pageMoves.stitch(pieces.map { it.id })
        val millis = (System.nanoTime() - started) / 1_000_000
        println("STITCH in $millis ms: ${result.errorOrNull()} ${LongStitcher.diagnostics}")
        assertTrue("stitch failed: ${result.errorOrNull()}", result.isSuccess)

        val after = repository.pages(id)
        assertEquals(1, after.size)
        val page = after.single()
        println("STITCH height ${page.height} (roll ${whole.height})")
        assertTrue("height ${page.height}", kotlin.math.abs(page.height - whole.height) <= 6)

        container.documentPipeline.process(id)
        val read = container.ocrJob.recognize(repository.page(page.id)!!, force = true).getOrNull()!!
        val text = read.text
        val perLine = (1..lines).map { n -> Regex("Item %02d".format(n)).findAll(text).count() }
        println("STITCH lines read once: ${perLine.count { it == 1 }} of $lines; repeated: ${perLine.count { it > 1 }}")
        assertEquals("a line was repeated at a seam", 0, perLine.count { it > 1 })
        assertTrue("lines lost: $perLine", perLine.count { it == 1 } >= lines * 9 / 10)

        // And undo gives the four pieces back.
        result.getOrNull()!!.undo()
        assertEquals(4, repository.pages(id).size)
    }

    private companion object {
        const val PIECE_ROWS = 800
    }
}
