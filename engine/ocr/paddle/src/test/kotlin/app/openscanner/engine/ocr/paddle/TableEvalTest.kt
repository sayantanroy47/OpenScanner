// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

import app.openscanner.core.common.DeviceTier
import app.openscanner.engine.ml.onnx.OrtRuntime
import app.openscanner.engine.ocr.table.RulingDetector
import app.openscanner.engine.ocr.table.TableStructure
import com.google.common.truth.Truth.assertThat
import org.junit.AfterClass
import org.junit.Test
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * Tables read end to end with the real models (M1 1.22-01 eval): drawn tables, ruled and not, go through the recogniser and the
 * structure finder, and every cell is compared with what was drawn there. **Cell F1** counts a cell as right only when its row,
 * its column and its text all match; the plan asks for at least 0.85.
 *
 * The tables are drawn here with the system's fonts - ruled grids, a table with a shaded header and empty cells, and two with no
 * lines at all (numbers right-aligned, words of several lengths in a cell). They are clean synthetic pages, not photographs of
 * tables on a desk.
 */
class TableEvalTest {
    private class Drawn(
        val name: String,
        val grid: List<List<String>>,
        val ruled: Boolean,
        val image: BufferedImage,
    )

    private fun file(path: String) = File("src/main/assets/$path").readBytes()

    private fun pipeline(): PaddlePipeline {
        val dictionary = String(file(PaddleRecognizer.DICTIONARY_PATH), Charsets.UTF_8).lines()
            .filter { it.isNotEmpty() }
        return PaddlePipeline(
            DbDetector(runtime, { file(PaddleRecognizer.DETECTOR_PATH) }, PaddleRecognizer.DETECTOR_SPEC),
            CtcRecogniser(
                runtime,
                { file(PaddleRecognizer.RECOGNISER_PATH) },
                PaddleRecognizer.RECOGNISER_SPEC,
                dictionary,
            ),
        )
    }

    /** Draws [grid] with columns [lefts] (pixels) and rows [rowHeight] tall from [top]; ruled tables get a grid of lines. */
    private fun draw(
        name: String,
        grid: List<List<String>>,
        lefts: List<Int>,
        right: Int,
        ruled: Boolean,
        font: Font,
        rowHeight: Int = 62,
        header: Boolean = false,
        rightAlign: Set<Int> = emptySet(),
    ): Drawn {
        val width = 1700
        val top = 160
        val height = top + grid.size * rowHeight + 160
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.color = Color.WHITE
        g.fillRect(0, 0, width, height)
        g.font = font
        val metrics = g.fontMetrics
        if (header) {
            g.color = Color(225, 225, 225)
            g.fillRect(lefts.first() - 14, top, right - lefts.first() + 28, rowHeight)
        }
        g.color = Color.BLACK
        grid.forEachIndexed { r, row ->
            row.forEachIndexed { c, text ->
                if (text.isEmpty()) return@forEachIndexed
                val columnRight = if (c + 1 < lefts.size) lefts[c + 1] - 40 else right
                val x = if (c in rightAlign) columnRight - metrics.stringWidth(text) else lefts[c]
                g.drawString(text, x, top + r * rowHeight + (rowHeight + metrics.ascent) / 2 - 6)
            }
        }
        if (ruled) {
            g.stroke = java.awt.BasicStroke(3f)
            val x0 = lefts.first() - 14
            val x1 = right + 14
            for (r in 0..grid.size) g.drawLine(x0, top + r * rowHeight, x1, top + r * rowHeight)
            val edges = listOf(x0) + lefts.drop(1).map { it - 20 } + listOf(x1)
            for (x in edges) g.drawLine(x, top, x, top + grid.size * rowHeight)
        }
        g.dispose()
        return Drawn(name, grid, ruled, image)
    }

    private fun tables(): List<Drawn> {
        val sans = Font("SansSerif", Font.PLAIN, 34)
        val serif = Font("Serif", Font.PLAIN, 34)
        val mono = Font("Monospaced", Font.PLAIN, 32)
        return listOf(
            draw(
                "receipt_ruled",
                listOf(
                    listOf("Item", "Qty", "Unit price", "Total"),
                    listOf("Blue widget", "3", "4.50", "13.50"),
                    listOf("Red gadget", "12", "0.75", "9.00"),
                    listOf("Copper cable", "1", "19.99", "19.99"),
                    listOf("Packing", "1", "5.00", "5.00"),
                    listOf("Delivery", "1", "7.25", "7.25"),
                ),
                lefts = listOf(150, 700, 900, 1250), right = 1550, ruled = true, font = sans,
            ),
            draw(
                "people_ruled_header_gaps",
                listOf(
                    listOf("Name", "Role", "City", "Years", "Team"),
                    listOf("Ada Lovelace", "Engineer", "London", "12", "Core"),
                    listOf("Grace Hopper", "Admiral", "", "30", ""),
                    listOf("Linus Torvalds", "", "Portland", "28", "Kernel"),
                    listOf("Margaret Hamilton", "Director", "Boston", "25", ""),
                ),
                lefts = listOf(130, 560, 830, 1100, 1300), right = 1560, ruled = true, font = serif, header = true,
            ),
            draw(
                "finance_plain",
                listOf(
                    listOf("Quarter", "Revenue", "Costs", "Profit"),
                    listOf("Q1 2025", "1,250.00", "980.50", "269.50"),
                    listOf("Q2 2025", "1,410.75", "1,020.00", "390.75"),
                    listOf("Q3 2025", "1,330.20", "1,105.40", "224.80"),
                    listOf("Q4 2025", "1,720.10", "1,240.90", "479.20"),
                    listOf("Total", "5,711.05", "4,346.80", "1,364.25"),
                ),
                lefts = listOf(150, 600, 950, 1300), right = 1600, ruled = false, font = sans,
                rightAlign = setOf(1, 2, 3),
            ),
            draw(
                "words_plain",
                listOf(
                    listOf("Country", "Capital city", "Official language", "Population"),
                    listOf("Germany", "Berlin", "German", "83 million"),
                    listOf("Switzerland", "Bern", "German French Italian", "8.7 million"),
                    listOf("Belgium", "Brussels", "Dutch French German", "11.6 million"),
                    listOf("Austria", "Vienna", "German", "9.1 million"),
                ),
                lefts = listOf(120, 480, 840, 1330), right = 1600, ruled = false, font = mono,
            ),
        )
    }

    private fun normal(text: String) = text.replace(Regex("\\s+"), " ").trim()

    private fun cells(grid: List<List<String>>): Set<Triple<Int, Int, String>> {
        val out = HashSet<Triple<Int, Int, String>>()
        grid.forEachIndexed { r, row ->
            row.forEachIndexed { c, t -> if (normal(t).isNotEmpty()) out += Triple(r, c, normal(t)) }
        }
        return out
    }

    @Test
    fun cell_f1_over_the_drawn_tables_is_at_least_point_eight_five() {
        val pipeline = pipeline()
        var truePositives = 0
        var predicted = 0
        var wanted = 0
        for (drawn in tables()) {
            ImageIO.write(drawn.image, "png", File("build/table-${drawn.name}.png"))
            val pixels = IntArray(drawn.image.width * drawn.image.height)
            drawn.image.getRGB(0, 0, drawn.image.width, drawn.image.height, pixels, 0, drawn.image.width)
            val page = PixelImage(drawn.image.width, drawn.image.height, pixels)
            val result = pipeline.recognise(page, drawn.name, "en", "p", "t")
            val grey = ByteArray(pixels.size) { i ->
                val p = pixels[i]
                (((p shr 16 and 0xFF) * 77 + (p shr 8 and 0xFF) * 150 + (p and 0xFF) * 29) shr 8).toByte()
            }
            val ruling = RulingDetector.detect(grey, drawn.image.width, drawn.image.height)
            val table = TableStructure.recognize(result, ruling)
            val got = table?.let { cells(it.grid()) }.orEmpty()
            val truth = cells(drawn.grid)
            val right = got.intersect(truth).size
            println(
                "TABLE ${drawn.name}: ruledFound=${table?.ruled} rows=${table?.rows} cols=${table?.columns} " +
                    "right=$right of ${truth.size} (predicted ${got.size})",
            )
            (truth - got).forEach { println("TABLE   missing $it") }
            (got - truth).forEach { println("TABLE   extra   $it") }
            truePositives += right
            predicted += got.size
            wanted += truth.size
        }
        val precision = truePositives.toDouble() / predicted
        val recall = truePositives.toDouble() / wanted
        val f1 = 2 * precision * recall / (precision + recall)
        val shown = "%.3f / %.3f".format(precision, recall)
        println("TABLE cell F1 = ${"%.3f".format(f1)} (precision / recall $shown)")
        assertThat(f1).isAtLeast(0.85)
    }

    companion object {
        private val runtime = OrtRuntime(DeviceTier.T2_FLAGSHIP)

        @JvmStatic
        @AfterClass
        fun close() = runtime.close()
    }
}
