// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.FilterRef
import app.openscanner.core.model.Ids
import app.openscanner.core.model.PageId
import app.openscanner.core.model.Quad
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.util.zip.ZipFile

/**
 * A ruled table photographed as a Table document, through the app's own pipeline on a device (M1 1.22): read into rows and columns,
 * kept beside the page, and written out as a workbook.
 *
 * The table is drawn, so this shows the chain - recogniser, structure, `table.json`, the XLSX writer, the share cache - works on
 * the device's own codec and file store, and on a Lite phone; how well tables are found is `TableEvalTest`'s measurement.
 */
@RunWith(AndroidJUnit4::class)
class TableDeviceTest {
    @get:org.junit.Rule
    val clean = CleanLibraryRule()

    private val container: AppContainer
        get() = (ApplicationProvider.getApplicationContext<android.app.Application>() as OpenScannerApplication)
            .container

    private val rows = listOf(
        listOf("Item", "Qty", "Price"),
        listOf("Cable", "3", "4.50"),
        listOf("Adapter", "12", "9.00"),
        listOf("Charger", "2", "15.00"),
    )

    private val second = listOf(
        listOf("Date", "Amount"),
        listOf("May", "40"),
        listOf("June", "75"),
    )

    private fun picture(): ByteArray = jpeg(1500, 800) { drawGrid(it, rows, 100f, floatArrayOf(520f, 380f, 400f)) }

    /** A page with two ruled tables, one under the other and well apart (M1 1.22-01). */
    private fun twoTables(): ByteArray = jpeg(1500, 1500) { canvas ->
        drawGrid(canvas, rows, 100f, floatArrayOf(520f, 380f, 400f))
        drawGrid(canvas, second, 1000f, floatArrayOf(520f, 380f))
    }

    private fun jpeg(width: Int, height: Int, draw: (Canvas) -> Unit): ByteArray {
        val bitmap = createBitmap(width, height)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        draw(canvas)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
        return out.toByteArray()
    }

    private fun drawGrid(canvas: Canvas, rows: List<List<String>>, top: Float, columnWidth: FloatArray) {
        val line = Paint().apply {
            color = Color.BLACK
            strokeWidth = 4f
        }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 54f
        }
        val left = 100f
        val rowHeight = 150f
        var x = left
        for (c in 0..columnWidth.size) {
            canvas.drawLine(x, top, x, top + rowHeight * rows.size, line)
            if (c < columnWidth.size) x += columnWidth[c]
        }
        for (r in 0..rows.size) {
            canvas.drawLine(left, top + r * rowHeight, left + columnWidth.sum(), top + r * rowHeight, line)
        }
        rows.forEachIndexed { r, cells ->
            var cx = left
            cells.forEachIndexed { c, cell ->
                canvas.drawText(cell, cx + 28f, top + r * rowHeight + 95f, text)
                cx += columnWidth[c]
            }
        }
    }

    /** A Table document of one page that is [bytes], cropped to the whole picture with its colours as they are. */
    private suspend fun tablePage(bytes: ByteArray, width: Int, height: Int): Pair<DocumentId, PageId> {
        val repository = container.documentRepository
        val doc = repository.create(title = "Table", docType = DocumentType.TABLE, isDraft = false)
        val id = Ids.page()
        val original = container.fileStore.originalFile(doc.id, id).apply {
            parentFile?.mkdirs()
            writeBytes(bytes)
        }
        repository.addPage(
            doc.id, original.absolutePath, "hash", "capture", pageId = id, width = width, height = height,
        )
        repository.updateRecipe(
            id,
            repository.page(id)!!.recipe.copy(
                quad = Quad.FULL,
                capturedQuad = Quad.FULL,
                filter = FilterRef(FilterIds.ORIGINAL),
                orientationChecked = true,
                straighten = 0f,
            ),
        )
        return doc.id to id
    }

    @Test
    fun twoTablesOnOnePageAreReadAsTwo() = runBlocking {
        val (doc, id) = tablePage(twoTables(), 1500, 1500)

        val processed = container.documentPipeline.process(doc)
        assertTrue(processed.toString(), processed.isSuccess)

        val record = container.documentTablesStage.tablesOf(container.documentRepository.page(id)!!)
        assertNotNull("no table was recorded", record)
        println("TABLES read ${record!!.tables.map { it.grid() }}")
        assertEquals(2, record.tables.size)
        assertEquals(rows.map { it.first() }, record.tables[0].grid().map { it.first() })
        assertEquals(second.map { it.first() }, record.tables[1].grid().map { it.first() })
    }

    @Test
    fun aRuledTableIsReadIntoCellsKeptWithThePageAndWrittenAsAWorkbook() = runBlocking {
        val repository = container.documentRepository
        val (docId, id) = tablePage(picture(), 1500, 800)
        val doc = repository.document(docId)!!

        val processed = container.documentPipeline.process(doc.id)
        assertTrue(processed.toString(), processed.isSuccess)

        val record = container.documentTablesStage.tablesOf(repository.page(id)!!)
        assertNotNull("no table was recorded", record)
        val table = record!!.tables.single()
        println("TABLE read ${table.grid()}")
        assertTrue("it was found from the drawn rules", table.ruled)
        assertEquals(rows.size, table.rows)
        assertEquals(3, table.columns)
        val grid = table.grid()
        assertEquals(rows.map { it.first() }, grid.map { it.first() })
        assertEquals("12", grid[2][1])

        val artifact = container.exportDocument
            .export(repository.document(doc.id)!!, ExportSpec(ExportFormat.XLSX))
            .getOrNull()
        assertNotNull(artifact)
        ZipFile(artifact!!.path).use { zip ->
            // The words are in the shared-strings part, and the numbers are numbers in the sheet.
            fun part(name: String) = zip.getInputStream(zip.getEntry(name)).readBytes().toString(Charsets.UTF_8)
            val strings = part("xl/sharedStrings.xml")
            assertTrue(strings, strings.contains("Adapter") && strings.contains("Charger"))
            val sheet = part("xl/worksheets/sheet1.xml")
            assertTrue(sheet, sheet.contains("<v>15</v>"))
        }
    }
}
