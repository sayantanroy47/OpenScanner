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
import app.openscanner.core.domain.ocr.OcrBackfill
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PageId
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The backfill on a device, with the real recogniser (M1 1.21-03): pages whose text is missing are read, a run that is stopped
 * part-way is carried on by the next from where it stopped, and the real background worker does the same.
 *
 * "Missing text" is made the way it really happens - the pages are imported and read, and then the recorded text of some is
 * removed, as if the scan had been made while recognition was off or the app had been killed before the text was written.
 */
@RunWith(AndroidJUnit4::class)
class OcrBackfillDeviceTest {
    @get:org.junit.Rule
    val clean = CleanLibraryRule()

    private val container: AppContainer
        get() = (ApplicationProvider.getApplicationContext<android.app.Application>() as OpenScannerApplication)
            .container

    private fun page(number: Int): Bitmap {
        val bitmap = createBitmap(1240, 400)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 62f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        canvas.drawText("Invoice number $number total", 60f, 150f, paint)
        canvas.drawText("Thank you for your order", 60f, 280f, paint)
        return bitmap
    }

    private suspend fun awaitIdle(ids: List<DocumentId>) {
        var quiet = 0
        repeat(480) {
            val busy = ids.any { container.documentRepository.document(it)?.processingState?.isBusy == true }
            quiet = if (busy) 0 else quiet + 1
            if (quiet >= 4) return
            delay(500)
        }
    }

    /** Imports [count] one-page documents and waits until each has been rendered and read. */
    private suspend fun library(count: Int): List<PageId> {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val folder = File(context.cacheDir, "backfill-${System.nanoTime()}").apply { mkdirs() }
        val documents = (1..count).map { n ->
            val file = File(folder, "page-$n.jpg")
            file.outputStream().use { page(n).compress(Bitmap.CompressFormat.JPEG, 95, it) }
            container.importJob.run(ImportRequest(listOf(StagedFile(file, file.name)))).documents.single()
        }
        awaitIdle(documents)
        return documents.flatMap { id -> container.documentRepository.pages(id).map { it.id } }
    }

    /** Takes a page's recorded text away: the row and the file, as if it had never been read. */
    private suspend fun forget(id: PageId) {
        val page = container.documentRepository.page(id)!!
        container.database.ocrResultDao().deleteForPage(id.value)
        container.fileStore.ocrFile(page.documentId, id).delete()
    }

    private suspend fun missing(ids: List<PageId>): Int =
        ids.count { container.database.ocrResultDao().forPage(it.value) == null }

    @Test
    fun aRunThatIsStoppedPartWayIsCarriedOnByTheNextAndNoPageIsReadTwice() = runBlocking {
        val ids = library(4)
        ids.forEach { forget(it) }
        assertEquals(4, missing(ids))
        // The library may hold other pages from earlier tests; this test counts its own.
        val before = container.ocrBackfill.pending()
        assertTrue("pending $before", before >= 4)

        var asked = 0
        val stoppedAfterTwo = container.ocrBackfill.run(shouldContinue = { asked++ < 4 })
        println("BACKFILL first run read $stoppedAfterTwo")
        assertTrue("first run $stoppedAfterTwo", stoppedAfterTwo in 1..3)
        assertEquals(4 - stoppedAfterTwo, missing(ids))

        // A new object, as after the process was killed: it knows nothing but what the database says.
        val restarted = OcrBackfill(container.documentRepository, container.ocrJob, container.dispatchers)
        val rest = restarted.run()
        println("BACKFILL second run read $rest")
        assertEquals(0, missing(ids))
        assertTrue(rest >= 4 - stoppedAfterTwo)
        assertEquals(0, restarted.pending())
        for (id in ids) {
            val text = container.ocrJob.textOf(container.documentRepository.page(id)!!)
            assertTrue("page $id read as '$text'", text.contains("Invoice", ignoreCase = true))
        }
    }

    @Test
    fun theBackgroundWorkReadsThePagesThatAreMissingTheirText() = runBlocking {
        val ids = library(2)
        ids.forEach { forget(it) }
        assertEquals(2, missing(ids))

        container.ocrBackfillScheduler.enqueue()

        var waited = 0
        while (missing(ids) > 0 && waited < 240) {
            delay(500)
            waited++
        }
        println("BACKFILL worker finished after ${waited / 2.0} s")
        assertEquals(0, missing(ids))
    }
}
