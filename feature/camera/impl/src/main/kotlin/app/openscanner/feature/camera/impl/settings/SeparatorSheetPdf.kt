// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.settings

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import androidx.core.content.FileProvider
import androidx.core.graphics.createBitmap
import app.openscanner.core.domain.stack.SeparatorSheet
import app.openscanner.feature.camera.impl.R
import java.io.File

/**
 * The separator sheet as a page to print (M1 1.16-03): the patch bars and the `OS:SEP` code from [SeparatorSheet], with a
 * line of words so a person who finds the sheet in a pile knows what it is for.
 *
 * It is made on demand into the export cache and handed to the share sheet, so it can be sent to a printer, saved, or kept;
 * nothing about it is stored in the library.
 */
internal object SeparatorSheetPdf {
    private const val PAGE_WIDTH_PT = 595
    private const val PAGE_HEIGHT_PT = 842

    /** 150 dots per inch on A4: enough that the code survives a copier, small enough to build in a moment. */
    private const val RASTER_WIDTH = 1240
    private const val RASTER_HEIGHT = 1754

    fun write(context: Context): File {
        val folder = File(context.cacheDir, "export").apply { mkdirs() }
        val target = File(folder, "openscanner-separator-sheet.pdf")
        val pdf = PdfDocument()
        var raster: Bitmap? = null
        try {
            val page = pdf.startPage(PdfDocument.PageInfo.Builder(PAGE_WIDTH_PT, PAGE_HEIGHT_PT, 1).create())
            raster = draw(page.canvas, context)
            pdf.finishPage(page)
            target.outputStream().use { pdf.writeTo(it) }
        } finally {
            pdf.close()
            // The document can read a bitmap it was given when it is written, not when it is drawn, so the bitmap is released last.
            raster?.recycle()
        }
        return target
    }

    fun share(context: Context, file: File): Boolean = runCatching {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("application/pdf")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)

    /** Draws the page and returns the bitmap it drew, which the caller recycles once the document is written. */
    private fun draw(canvas: Canvas, context: Context): Bitmap {
        val gray = SeparatorSheet.render(RASTER_WIDTH, RASTER_HEIGHT)
        // Filled a row at a time: a whole-page IntArray beside the bitmap was nine megabytes more for nothing.
        val raster = createBitmap(RASTER_WIDTH, RASTER_HEIGHT, Bitmap.Config.ARGB_8888)
        val row = IntArray(RASTER_WIDTH)
        for (y in 0 until RASTER_HEIGHT) {
            val offset = y * RASTER_WIDTH
            for (x in 0 until RASTER_WIDTH) {
                val v = gray[offset + x].toInt() and 0xFF
                row[x] = Color.rgb(v, v, v)
            }
            raster.setPixels(row, 0, RASTER_WIDTH, 0, y, RASTER_WIDTH, 1)
        }
        canvas.drawBitmap(raster, null, Rect(0, 0, PAGE_WIDTH_PT, PAGE_HEIGHT_PT), Paint(Paint.FILTER_BITMAP_FLAG))

        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = TITLE_SIZE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.DKGRAY
            textSize = HINT_SIZE
            textAlign = Paint.Align.CENTER
        }
        val heading = context.getString(R.string.os_feature_camera_impl_separator_sheet_title)
        canvas.drawText(heading, PAGE_WIDTH_PT / 2f, TITLE_Y, title)
        val lines = context.getString(R.string.os_feature_camera_impl_separator_sheet_hint).split('\n')
        lines.forEachIndexed { i, line -> canvas.drawText(line, PAGE_WIDTH_PT / 2f, HINT_Y + i * HINT_LEADING, hint) }
        return raster
    }

    private const val TITLE_SIZE = 28f
    private const val HINT_SIZE = 14f
    private const val TITLE_Y = 232f
    private const val HINT_Y = 770f
    private const val HINT_LEADING = 20f
}
