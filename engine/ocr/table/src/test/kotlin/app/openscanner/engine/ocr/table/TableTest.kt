// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.table

import app.openscanner.core.model.Point
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrWord
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Table structure from words and from lines, the editor's operations and the record (M1 1.22-01, 1.22-02). */
class TableTest {
    private val letter = 0.012f

    private fun word(text: String, left: Float, row: Int, rowHeight: Float = 0.05f, top: Float = 0.1f): OcrWord {
        val y0 = top + row * rowHeight
        val y1 = y0 + 0.025f
        val x1 = left + text.length * letter
        return OcrWord(text, listOf(Point(left, y0), Point(x1, y0), Point(x1, y1), Point(left, y1)), 0.95f, row)
    }

    /** A page whose words are the cells of [grid], each starting at its column's left edge, one row per line. */
    private fun page(grid: List<List<String>>, lefts: List<Float>): OcrPageResult {
        val lines = grid.mapIndexed { r, row ->
            val words = row.flatMapIndexed { c, cell ->
                // A cell with several words has its words one letter-and-a-space apart, as text is.
                var x = lefts[c]
                cell.split(" ").filter { it.isNotEmpty() }.map { piece ->
                    word(piece, x, r).also { x += (piece.length + 1) * letter }
                }
            }
            OcrLine(words)
        }
        return OcrPageResult("p", lines, "en", "test", "1")
    }

    private val items = listOf(
        listOf("Item", "Qty", "Unit price", "Total"),
        listOf("Blue widget", "3", "4.50", "13.50"),
        listOf("Red gadget extra long", "12", "0.75", "9.00"),
        listOf("Cable", "1", "19.99", "19.99"),
        listOf("Packing and delivery", "1", "5.00", "5.00"),
    )
    private val lefts = listOf(0.08f, 0.42f, 0.55f, 0.78f)

    @Test
    fun columns_are_the_bands_no_row_crosses_even_when_cells_have_several_words() {
        val table = TableStructure.recognize(page(items, lefts))!!

        assertThat(table.ruled).isFalse()
        assertThat(table.rows).isEqualTo(5)
        assertThat(table.columns).isEqualTo(4)
        assertThat(table.grid()).isEqualTo(items)
    }

    @Test
    fun a_column_with_a_few_empty_cells_is_still_a_column_and_the_cells_stay_where_they_were() {
        val grid = listOf(
            listOf("Name", "Role", "Notes"),
            listOf("Ada", "Engineer", ""),
            listOf("Grace", "", "On leave"),
            listOf("Linus", "Maintainer", "Remote"),
        )

        val table = TableStructure.recognize(page(grid, listOf(0.1f, 0.4f, 0.7f)))!!

        assertThat(table.grid()).isEqualTo(grid)
    }

    @Test
    fun a_paragraph_of_text_is_not_a_table() {
        // Prose: words of different lengths, each starting one space after the last, so no gap lines up from row to row.
        val vocabulary = listOf("the", "scanner", "reads", "every", "page", "and", "keeps", "it", "on", "this", "phone")
        val lines = (0 until 6).map { row ->
            var x = 0.08f
            val words = (0 until 8).map { w ->
                val text = vocabulary[(row * 3 + w * 5) % vocabulary.size]
                word(text, x, row).also { x += (text.length + 1) * letter }
            }
            OcrLine(words)
        }

        assertThat(TableStructure.recognize(OcrPageResult("p", lines, "en", "test", "1"))).isNull()
    }

    @Test
    fun a_ruled_grid_takes_its_cells_from_the_lines_and_a_wrapped_cell_reads_in_order() {
        val xs = listOf(0.1f, 0.4f, 0.7f, 0.9f)
        val ys = listOf(0.1f, 0.2f, 0.4f, 0.5f)
        val ruling = Ruling(
            horizontals = ys.map { RuleLine(it, 0.1f, 0.9f) },
            verticals = xs.map { RuleLine(it, 0.1f, 0.5f) },
        )
        val words = listOf(
            word("Name", 0.12f, 0, top = 0.13f),
            word("Qty", 0.42f, 0, top = 0.13f),
            word("Cost", 0.72f, 0, top = 0.13f),
            // A cell of two lines.
            word("Long", 0.12f, 0, top = 0.24f),
            word("description", 0.12f, 0, top = 0.29f),
            word("2", 0.42f, 0, top = 0.26f),
            word("9.50", 0.72f, 0, top = 0.26f),
            word("Cable", 0.12f, 0, top = 0.43f),
            word("1", 0.42f, 0, top = 0.43f),
            // Outside the grid: ignored.
            word("Footer", 0.12f, 0, top = 0.8f),
        )

        val table = TableStructure.recognize(OcrPageResult("p", listOf(OcrLine(words)), "en", "test", "1"), ruling)!!

        assertThat(table.ruled).isTrue()
        assertThat(table.grid()).isEqualTo(
            listOf(
                listOf("Name", "Qty", "Cost"),
                listOf("Long description", "2", "9.50"),
                listOf("Cable", "1", ""),
            ),
        )
        assertThat(table.box).isEqualTo(listOf(0.1f, 0.1f, 0.9f, 0.5f))
    }

    @Test
    fun a_stray_rule_away_from_the_grid_does_not_stretch_the_table_over_the_text_above_it() {
        val xs = listOf(0.1f, 0.4f, 0.7f, 0.9f)
        val ys = listOf(0.1f, 0.2f, 0.3f)
        val ruling = Ruling(
            // The grid, and a signature line well below it that touches none of its rules.
            horizontals = ys.map { RuleLine(it, 0.1f, 0.9f) } + RuleLine(0.8f, 0.1f, 0.6f),
            verticals = xs.map { RuleLine(it, 0.1f, 0.3f) },
        )
        val words = listOf(
            word("Name", 0.12f, 0, top = 0.13f),
            word("Qty", 0.42f, 0, top = 0.13f),
            word("Cost", 0.72f, 0, top = 0.13f),
            word("Cable", 0.12f, 0, top = 0.23f),
            word("1", 0.42f, 0, top = 0.23f),
            word("9.50", 0.72f, 0, top = 0.23f),
            // Text between the grid and the stray rule.
            word("Signed", 0.12f, 0, top = 0.75f),
        )

        val table = TableStructure.recognize(OcrPageResult("p", listOf(OcrLine(words)), "en", "test", "1"), ruling)!!

        assertThat(table.ruled).isTrue()
        assertThat(table.grid()).isEqualTo(listOf(listOf("Name", "Qty", "Cost"), listOf("Cable", "1", "9.50")))
        assertThat(table.box).isEqualTo(listOf(0.1f, 0.1f, 0.9f, 0.3f))
    }

    @Test
    fun lines_that_do_not_make_a_grid_fall_back_to_the_layout_of_the_words() {
        val onlyOne = Ruling(listOf(RuleLine(0.3f, 0.1f, 0.9f)), emptyList())

        val table = TableStructure.recognize(page(items, lefts), onlyOne)!!

        assertThat(table.ruled).isFalse()
        assertThat(table.grid()).isEqualTo(items)
    }

    @Test
    fun two_tables_apart_on_a_page_are_read_as_two() {
        val second = listOf(
            listOf("Date", "Amount"),
            listOf("2 May", "40.00"),
            listOf("9 May", "12.50"),
        )
        // The second table starts well below the first: a gap of several rows.
        val upper = page(items, lefts).lines
        val lower = second.mapIndexed { r, row ->
            OcrLine(row.mapIndexed { c, cell -> word(cell, listOf(0.1f, 0.5f)[c], r, top = 0.6f) })
        }
        val result = OcrPageResult("p", upper + lower, "en", "test", "1")

        val tables = TableStructure.recognizeAll(result)

        assertThat(tables.map { it.grid() }).containsExactly(items, second).inOrder()
        assertThat(TableStructure.recognize(result)!!.grid()).isEqualTo(items)
    }

    @Test
    fun two_drawn_grids_that_share_no_rule_are_two_tables() {
        fun grid(top: Float) = Ruling(
            horizontals = listOf(top, top + 0.1f, top + 0.2f).map { RuleLine(it, 0.1f, 0.9f) },
            verticals = listOf(0.1f, 0.5f, 0.9f).map { RuleLine(it, top, top + 0.2f) },
        )
        val a = grid(0.1f)
        val b = grid(0.6f)
        val ruling = Ruling(a.horizontals + b.horizontals, a.verticals + b.verticals)
        fun cells(top: Float, prefix: String) = listOf(
            word("${prefix}1", 0.12f, 0, top = top + 0.03f),
            word("${prefix}2", 0.52f, 0, top = top + 0.03f),
            word("${prefix}3", 0.12f, 0, top = top + 0.13f),
            word("${prefix}4", 0.52f, 0, top = top + 0.13f),
        )
        val result = OcrPageResult("p", listOf(OcrLine(cells(0.1f, "a") + cells(0.6f, "b"))), "en", "test", "1")

        val tables = TableStructure.recognizeAll(result, ruling)

        assertThat(tables).hasSize(2)
        assertThat(tables.all { it.ruled }).isTrue()
        assertThat(tables[0].grid()).isEqualTo(listOf(listOf("a1", "a2"), listOf("a3", "a4")))
        assertThat(tables[1].grid()).isEqualTo(listOf(listOf("b1", "b2"), listOf("b3", "b4")))
    }

    @Test
    fun nothing_recognised_is_no_table() {
        assertThat(TableStructure.recognize(OcrPageResult("p", emptyList(), "en", "test", "1"))).isNull()
    }

    // ---- editing and the record ----------------------------------------------------------------------------------------

    @Test
    fun cells_can_be_changed_and_rows_and_columns_added_and_removed() {
        val table = Table.of(listOf(listOf("a", "b"), listOf("c", "d")))

        assertThat(TableEdit.setText(table, 1, 0, "X").grid()).isEqualTo(listOf(listOf("a", "b"), listOf("X", "d")))
        assertThat(TableEdit.setText(table, 0, 0, "").cellAt(0, 0)).isNull()
        assertThat(TableEdit.setText(table, 5, 5, "no")).isEqualTo(table)
        assertThat(TableEdit.insertRow(table, 1).grid())
            .isEqualTo(listOf(listOf("a", "b"), listOf("", ""), listOf("c", "d")))
        assertThat(TableEdit.insertColumn(table, 2).grid())
            .isEqualTo(listOf(listOf("a", "b", ""), listOf("c", "d", "")))
        assertThat(TableEdit.deleteRow(table, 0).grid()).isEqualTo(listOf(listOf("c", "d")))
        assertThat(TableEdit.deleteColumn(table, 1).grid()).isEqualTo(listOf(listOf("a"), listOf("c")))
        // The last row and the last column stay.
        assertThat(TableEdit.deleteRow(TableEdit.deleteRow(table, 0), 0).rows).isEqualTo(1)
        assertThat(TableEdit.deleteColumn(TableEdit.deleteColumn(table, 0), 0).columns).isEqualTo(1)
    }

    @Test
    fun the_record_round_trips_and_a_damaged_one_is_no_table() {
        val document = TableDocument(
            pageId = "p1",
            tables = listOf(Table.of(items, listOf(0.1f, 0.1f, 0.9f, 0.6f), ruled = true)),
            userEdited = true,
        )

        val decoded = TableCodec.decode(TableCodec.encode(document))!!

        assertThat(decoded).isEqualTo(document)
        assertThat(decoded.tables.single().grid()).isEqualTo(items)
        assertThat(TableCodec.decode("{ not json")).isNull()
        assertThat(TableCodec.decode("""{"pageId":"p","tables":[],"future":{"x":1}}""")).isNotNull()
    }

    // ---- ruling from pixels --------------------------------------------------------------------------------------------

    private fun canvas(w: Int, h: Int, paper: Int = 240) = ByteArray(w * h) { paper.toByte() }

    private fun ByteArray.hline(w: Int, y: Int, x0: Int, x1: Int, thick: Int = 2) {
        for (t in 0 until thick) for (x in x0..x1) this[(y + t) * w + x] = 20
    }

    private fun ByteArray.vline(w: Int, x: Int, y0: Int, y1: Int, thick: Int = 2) {
        for (t in 0 until thick) for (y in y0..y1) this[y * w + x + t] = 20
    }

    @Test
    fun the_lines_of_a_drawn_grid_are_found_where_they_are_and_text_is_not_a_line() {
        val w = 800
        val h = 1000
        val grey = canvas(w, h)
        for (y in listOf(100, 300, 500)) grey.hline(w, y, 80, 720)
        for (x in listOf(80, 400, 720)) grey.vline(w, x, 100, 500)
        // Text: short strokes with gaps, in rows between the lines.
        for (row in 0 until 2) {
            for (letter in 0 until 20) {
                grey.vline(w, 100 + letter * 30, 150 + row * 200, 175 + row * 200, thick = 3)
            }
        }

        val ruling = RulingDetector.detect(grey, w, h)

        assertThat(ruling.horizontals).hasSize(3)
        assertThat(ruling.verticals).hasSize(3)
        assertThat(ruling.horizontals.map { it.at }).containsExactly(0.101f, 0.301f, 0.501f).inOrder()
        ruling.horizontals.forEach {
            assertThat(it.from).isWithin(0.01f).of(0.1f)
            assertThat(it.to).isWithin(0.01f).of(0.9f)
        }
        assertThat(
            ruling.verticals.map { it.at }.zip(listOf(0.1f, 0.5f, 0.9f)).all { (a, b) ->
                kotlin.math.abs(a - b) <
                    0.01f
            },
        )
            .isTrue()
    }

    @Test
    fun a_line_with_a_blemish_across_it_is_still_one_line_and_a_filled_block_is_not_a_line() {
        val w = 800
        val h = 600
        val grey = canvas(w, h)
        grey.hline(w, 200, 50, 750)
        // A gap of three pixels (a letter or a speck crossing the rule), which is bridged.
        for (y in 198..204) for (x in 400..402) grey[y * w + x] = 240.toByte()
        // A filled grey bar 40 pixels tall.
        for (y in 400 until 440) for (x in 50 until 750) grey[y * w + x] = 30
        val ruling = RulingDetector.detect(grey, w, h)

        assertThat(ruling.horizontals).hasSize(1)
        assertThat(ruling.horizontals.single().length).isGreaterThan(0.85f)
    }

    @Test
    fun the_grid_of_a_page_photographed_a_little_askew_is_still_found_whole() {
        // A 3 x 3 grid turned by 1.5 degrees: no scan line holds a long run of any rule (A3-007, round 3).
        val w = 800
        val h = 600
        val grey = canvas(w, h)
        val t = kotlin.math.tan(Math.toRadians(1.5))
        val cx = 400.0
        val cy = 200.0
        for (y in 0 until h) {
            for (x in 0 until w) {
                val onRow = x in 100..700 && listOf(100, 200, 300).any { y0 -> kotlin.math.abs(y - (y0 + (x - cx) * t)) <= 1.5 }
                val onColumn = y in 100..300 && listOf(100, 400, 700).any { x0 -> kotlin.math.abs(x - (x0 - (y - cy) * t)) <= 1.5 }
                if (onRow || onColumn) grey[y * w + x] = 20
            }
        }

        val ruling = RulingDetector.detect(grey, w, h)

        assertThat(ruling.horizontals).hasSize(3)
        assertThat(ruling.verticals).hasSize(3)
        // Each rule is found whole, where it crosses its own middle.
        ruling.horizontals.forEach { assertThat(it.length).isGreaterThan(0.7f) }
        assertThat(
            ruling.horizontals.map { it.at * h }.zip(listOf(100f, 200f, 300f)).all { (found, drawn) ->
                kotlin.math.abs(found - drawn) <
                    4f
            },
        )
            .isTrue()
        assertThat(
            ruling.verticals.map { it.at * w }.zip(listOf(100f, 400f, 700f)).all { (found, drawn) ->
                kotlin.math.abs(found - drawn) <
                    4f
            },
        )
            .isTrue()
    }

    @Test
    fun a_page_with_no_lines_has_no_ruling() {
        val grey = canvas(400, 400)

        val ruling = RulingDetector.detect(grey, 400, 400)

        assertThat(ruling.horizontals).isEmpty()
        assertThat(ruling.verticals).isEmpty()
    }
}
