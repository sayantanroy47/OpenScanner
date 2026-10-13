// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.TrafficStats
import android.os.Process
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.domain.importing.ImportRequest
import app.openscanner.core.domain.importing.StagedFile
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Nothing leaves the phone (M1 1.9-03, NFR-PRIV-001): the app's own network counters, read from the system, do not move while a
 * page is imported, rendered, read by the recogniser and exported as a searchable PDF - the whole of what a scan does.
 *
 * The counters are the kernel's per-app totals, so this is the device's own answer, not the app's word about itself.
 */
@RunWith(AndroidJUnit4::class)
class ZeroEgressDeviceTest {
    @get:Rule
    val clean = CleanLibraryRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val container get() = (context as OpenScannerApplication).container

    private fun sent(): Long = TrafficStats.getUidTxBytes(Process.myUid()).coerceAtLeast(0)

    private fun received(): Long = TrafficStats.getUidRxBytes(Process.myUid()).coerceAtLeast(0)

    @Test
    fun aScanReadAndExportedSendsAndReceivesNothing() = runBlocking {
        val sentBefore = sent()
        val receivedBefore = received()

        val file = File(context.cacheDir, "egress.jpg")
        file.outputStream().use { page().compress(Bitmap.CompressFormat.JPEG, 95, it) }
        val id = container.importJob.run(ImportRequest(listOf(StagedFile(file, file.name)))).documents.single()
        var waits = 0
        while (waits++ < WAITS) {
            val pages = container.documentRepository.pages(id)
            val read = pages.all { container.database.ocrResultDao().forPage(it.id.value) != null }
            if (read && container.documentRepository.document(id)?.processingState?.isBusy == false) break
            delay(WAIT_MS)
        }
        val document = container.documentRepository.document(id)!!
        val spec = ExportSpec(ExportFormat.PDF, includeTextLayer = true)
        val pdf = container.exportDocument.export(document, spec).getOrNull()
        assertTrue("the export failed", pdf != null && File(pdf.path).length() > 0)

        assertEquals("bytes sent", 0L, sent() - sentBefore)
        assertEquals("bytes received", 0L, received() - receivedBefore)
    }

    private fun page(): Bitmap {
        val bitmap = createBitmap(1240, 600)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 62f
        }
        canvas.drawText("Nothing on this page leaves the phone", 60f, 300f, paint)
        return bitmap
    }

    private companion object {
        const val WAITS = 240
        const val WAIT_MS = 500L
    }
}
