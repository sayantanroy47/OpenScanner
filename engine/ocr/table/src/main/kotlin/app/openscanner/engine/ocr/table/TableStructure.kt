// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.table

import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrWord
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Finding a table's rows and columns and putting the recognised words into its cells (M1 1.22-01, FR-OCR-007).
 *
 * The plan names a learned table-structure model here. **This is classical**: it needs no weights, so it has no licence to
 * check and nothing to download, and it is exact where the structure is drawn. It works two ways, and says which in
 * [Table.ruled].
 *
 * - **Ruled**: when the page has drawn lines that make a grid ([Ruling], found from the picture by [RulingDetector]), the
 *   lines are the cell edges. Each word goes into the cell its middle falls in, and a cell with several lines of text
 *   reads them in order. This is exact: the grid is what was drawn.
 * - **Inferred**: with no lines, the layout speaks. Words are gathered into **rows** by where they sit up and down, and the
 *   **columns** are the vertical bands that no row's words cross: a column gap is a stretch of the page's width that is empty
 *   in nearly every row and wider than a couple of letters. Spaces inside a cell fall at different places in different rows, so
 *   they do not make a gap; a column boundary is where words in every row stop and start together. Each word goes into the
 *   column it overlaps most.
 *
 * A **ruled** cell that spans several columns or rows is found from the rule that is missing between them, and kept as one cell
 * with its span ([TableCell.rowSpan], [TableCell.columnSpan]). What it cannot do: spans in an **inferred** table (nothing marks
 * them there), and text that wraps onto a second line inside a cell of an unruled table is joined back only when its first
 * column is empty ([joinWrapped]). Both are recorded in `docs/DEFERRALS.md`.
 *
 * **Several tables on a page** ([recognizeAll]): drawn grids are told apart by their lines - rules that cross or touch belong
 * to one grid, and grids that share no rule are separate tables. The words outside every drawn grid, and a page with no grid,
 * are cut into blocks where the rows stop for a gap much taller than the usual pitch, and each block is read as a table of its
 * own when it reads as one (a heading or a paragraph between two tables does not).
 */
object TableStructure {
    /** The first table on the page, or null when there is nothing that reads as one (one row or one column). */
    fun recognize(result: OcrPageResult, ruling: Ruling? = null): Table? = recognizeAll(result, ruling).firstOrNull()

    /** Every table on the page, top to bottom (then left to right); empty when nothing reads as one. */
    fun recognizeAll(result: OcrPageResult, ruling: Ruling? = null): List<Table> {
        val words = result.words.filter { it.hasUsableBox && it.text.isNotBlank() }
        // The drawn grids; rules that do not join up into any grid (a detector's rules stop short of the crossings) are read as
        // the page's grid. One grid is that grid alone: a stray rule elsewhere on the page (a signature line, a rule under a
        // heading) used to be read with it, which stretched the table down to that rule and took the text above it as cells.
        val grids = ruling?.let(::grids)?.takeIf { it.isNotEmpty() } ?: listOfNotNull(ruling)
        val tables = ArrayList<Table>()
        val claimed = HashSet<OcrWord>()
        for (grid in grids) {
            // A grid claims only the words its cells take. Words outside its outer rules (a heading, a caption, a second
            // table beside it) stay unclaimed and go on to the inferred pass, rather than being dropped by the cell lookup.
            val xs = merge(grid.verticals.map { it.at })
            val ys = merge(grid.horizontals.map { it.at })
            val inside = words.filter { inCells(it, xs, ys) }
            val table = ruled(inside, grid) ?: continue
            tables += table
            claimed += inside
        }
        val rest = words.filter { it !in claimed }
        if (rest.size >= 2) {
            for (block in blocks(clusterRows(rest))) inferred(block.flatten())?.let { tables += it }
        }
        return tables.sortedWith(compareBy({ it.box.getOrElse(1) { 0f } }, { it.box.getOrElse(0) { 0f } }))
    }

    /**
     * The drawn grids of a page: its rules gathered by what they touch. A horizontal and a vertical rule touch when each reaches
     * the other's line; a grid needs two of each to have a cell.
     */
    private fun grids(ruling: Ruling): List<Ruling> {
        val lines = ruling.horizontals.map { true to it } + ruling.verticals.map { false to it }
        val parent = IntArray(lines.size) { it }
        fun root(i: Int): Int {
            var r = i
            while (parent[r] != r) r = parent[r]
            parent[i] = r
            return r
        }
        for (i in lines.indices) {
            for (j in i + 1 until lines.size) {
                val (iHorizontal, a) = lines[i]
                val (jHorizontal, b) = lines[j]
                if (iHorizontal == jHorizontal) continue
                if (a.at in b.from - TOUCH..b.to + TOUCH && b.at in a.from - TOUCH..a.to + TOUCH) {
                    parent[root(i)] = root(j)
                }
            }
        }
        return lines.indices.groupBy(::root).values.mapNotNull { members ->
            val horizontals = members.filter { lines[it].first }.map { lines[it].second }
            val verticals = members.filter { !lines[it].first }.map { lines[it].second }
            Ruling(horizontals, verticals).takeIf { horizontals.size >= 2 && verticals.size >= 2 }
        }
    }

    /** True when the middle of [word] falls between the outer rules of a grid with the edges [xs] and [ys]: a cell takes it. */
    private fun inCells(word: OcrWord, xs: List<Float>, ys: List<Float>): Boolean =
        interval(xs, centreX(word)) >= 0 && interval(ys, centreY(word)) >= 0

    /** Rows cut into blocks wherever the gap to the next row is far taller than the usual pitch between rows. */
    private fun blocks(rows: List<List<OcrWord>>): List<List<List<OcrWord>>> {
        if (rows.size < 3) return listOf(rows)
        val centres = rows.map { row -> row.map { centreY(it) }.average().toFloat() }
        val gaps = centres.zipWithNext { a, b -> b - a }
        val pitch = gaps.sorted()[gaps.size / 2]
        val out = ArrayList<List<List<OcrWord>>>()
        var current = ArrayList<List<OcrWord>>()
        rows.forEachIndexed { r, row ->
            if (r > 0 && gaps[r - 1] > pitch * BLOCK_GAP && current.isNotEmpty()) {
                out += current
                current = ArrayList()
            }
            current += row
        }
        if (current.isNotEmpty()) out += current
        return out
    }

    // ---- ruled ---------------------------------------------------------------------------------------------------------

    private fun ruled(words: List<OcrWord>, ruling: Ruling): Table? {
        val ys = merge(ruling.horizontals.map { it.at })
        val xs = merge(ruling.verticals.map { it.at })
        if (ys.size < 2 || xs.size < 2) return null
        val rows = ys.size - 1
        val columns = xs.size - 1
        val inCell = Array(rows) { Array(columns) { ArrayList<OcrWord>() } }
        for (word in words) {
            val box = word.bounds
            val cx = (box[0] + box[2]) / 2f
            val cy = (box[1] + box[3]) / 2f
            val r = interval(ys, cy)
            val c = interval(xs, cx)
            if (r >= 0 && c >= 0) inCell[r][c].add(word)
        }
        val box = listOf(xs.first(), ys.first(), xs.last(), ys.last())
        val regions = Spans.regions(rows, columns) { r, c, right ->
            // Is the edge after cell (r, c) drawn? The right edge is the rule at xs[c + 1] across row r; the bottom edge the
            // rule at ys[r + 1] across column c. An edge that is not drawn joins the two cells into one.
            if (right) {
                drawn(ruling.verticals, xs[c + 1], ys[r], ys[r + 1])
            } else {
                drawn(ruling.horizontals, ys[r + 1], xs[c], xs[c + 1])
            }
        }
        val texts = regions.map { region -> readInOrder(region.cells().flatMap { (r, c) -> inCell[r][c] }) }
        val table = Spans.trimmed(rows, columns, regions, texts, box) ?: return null
        if (table.rows < 2 && table.columns < 2) return null
        return table
    }

    /** True when one of [lines] lies at [at] and runs along most of the stretch from [from] to [to]. */
    private fun drawn(lines: List<RuleLine>, at: Float, from: Float, to: Float): Boolean {
        val inset = (to - from) * EDGE_INSET
        return lines.any { abs(it.at - at) <= MERGE && it.from <= from + inset && it.to >= to - inset }
    }

    /** Positions closer than [MERGE] are one line (a rule drawn 2 pixels thick is found twice). */
    private fun merge(positions: List<Float>): List<Float> {
        val sorted = positions.sorted()
        val out = ArrayList<Float>()
        var group = ArrayList<Float>()
        for (p in sorted) {
            if (group.isNotEmpty() && p - group.last() > MERGE) {
                out += group.average().toFloat()
                group = ArrayList()
            }
            group += p
        }
        if (group.isNotEmpty()) out += group.average().toFloat()
        return out
    }

    private fun interval(edges: List<Float>, at: Float): Int {
        for (i in 0 until edges.size - 1) if (at >= edges[i] && at < edges[i + 1]) return i
        return -1
    }

    /** A cell's words in reading order: lines top to bottom, words left to right within a line, joined by single spaces. */
    private fun readInOrder(words: List<OcrWord>): String {
        if (words.isEmpty()) return ""
        return clusterRows(words).joinToString(" ") { row ->
            row.sortedBy { centreX(it) }.joinToString(" ") { it.text }
        }
    }

    // ---- inferred ------------------------------------------------------------------------------------------------------

    private fun inferred(words: List<OcrWord>): Table? {
        if (words.size < 2) return null
        val rows = clusterRows(words)
        if (rows.size < 2) return null
        val boundaries = columnBoundaries(rows, words) ?: return null
        val columns = boundaries.size + 1
        val edges = listOf(0f) + boundaries + listOf(1f)
        val grid = List(rows.size) { Array(columns) { ArrayList<OcrWord>() } }
        rows.forEachIndexed { r, row ->
            for (word in row) grid[r][columnOf(word, edges)].add(word)
        }
        val text = grid.map { row -> row.map { cell -> cell.sortedBy { centreX(it) }.joinToString(" ") { it.text } } }
        val trimmed = withoutEmpty(joinWrapped(text, rows.map { row -> row.map { centreY(it) }.average().toFloat() }))
        if (trimmed.size < 2 || (trimmed.maxOfOrNull { it.size } ?: 0) < 2) return null
        val box = listOf(
            words.minOf { it.bounds[0] },
            words.minOf { it.bounds[1] },
            words.maxOf { it.bounds[2] },
            words.maxOf { it.bounds[3] },
        )
        return Table.of(trimmed, box, ruled = false)
    }

    /**
     * Rows that are the second line of a wrapped cell joined back to the row above (M1 1.22-01). Such a line sits closer to the
     * row before it than rows sit to each other, and its first column is empty (a row's key is written once); its text joins
     * the cells above it, column by column.
     */
    internal fun joinWrapped(text: List<List<String>>, centres: List<Float>): List<List<String>> {
        if (text.size < 3) return text
        val gaps = centres.zipWithNext { a, b -> b - a }.sorted()
        val pitch = gaps[gaps.size / 2]
        val out = ArrayList<MutableList<String>>()
        text.forEachIndexed { r, row ->
            val above = out.lastOrNull()
            val close = r > 0 && centres[r] - centres[r - 1] < pitch * WRAP_PITCH
            val continues = above != null && close && row.firstOrNull().isNullOrBlank() && above.first().isNotBlank()
            if (continues) {
                row.forEachIndexed { c, cell -> if (cell.isNotBlank()) above!![c] = (above[c] + " " + cell).trim() }
            } else {
                out += row.toMutableList()
            }
        }
        return out
    }

    /** The words gathered into rows by their height on the page, top to bottom; a row's words are left to right. */
    private fun clusterRows(words: List<OcrWord>): List<List<OcrWord>> {
        val heights = words.map { it.bounds[3] - it.bounds[1] }.sorted()
        val limit = heights[heights.size / 2] * ROW_TOLERANCE
        val sorted = words.sortedBy { centreY(it) }
        val rows = ArrayList<ArrayList<OcrWord>>()
        var mean = 0f
        for (word in sorted) {
            val y = centreY(word)
            if (rows.isNotEmpty() && abs(y - mean) <= limit) {
                val row = rows.last()
                row.add(word)
                mean = row.map { centreY(it) }.average().toFloat()
            } else {
                rows.add(arrayListOf(word))
                mean = y
            }
        }
        return rows.map { row -> row.sortedBy { centreX(it) } }
    }

    /**
     * The x positions that separate the columns, or null when there are none.
     *
     * Coverage of each thousandth of the width is the number of rows that have a word over it. A gap is a run of thousandths
     * that almost no row covers and that is wider than [GAP_CHARS] letters of the page's own size of type.
     */
    private fun columnBoundaries(rows: List<List<OcrWord>>, words: List<OcrWord>): List<Float>? {
        val coverage = IntArray(BINS)
        for (row in rows) {
            val covered = BooleanArray(BINS)
            for (word in row) {
                val box = word.bounds
                val from = (box[0] * BINS).toInt().coerceIn(0, BINS - 1)
                val to = ceil(box[2] * BINS).toInt().coerceIn(from + 1, BINS)
                for (i in from until to) covered[i] = true
            }
            for (i in 0 until BINS) if (covered[i]) coverage[i]++
        }
        val letters = words.map { (it.bounds[2] - it.bounds[0]) / max(1, it.text.length) }.sorted()
        val letter = letters[letters.size / 2]
        val minGap = max(MIN_GAP_BINS, (letter * GAP_CHARS * BINS).toInt())
        val tolerance = (rows.size * GAP_TOLERANCE).toInt()
        val first = coverage.indexOfFirst { it > 0 }
        val last = coverage.indexOfLast { it > 0 }
        if (first < 0 || last <= first) return null
        val boundaries = ArrayList<Float>()
        var i = first
        while (i <= last) {
            if (coverage[i] <= tolerance) {
                var j = i
                while (j <= last && coverage[j] <= tolerance) j++
                // A gap has words on both sides of it; the ends of the page's text are margins, not gaps.
                if (i > first && j <= last && j - i >= minGap) boundaries += (i + j) / 2f / BINS
                i = j
            } else {
                i++
            }
        }
        return boundaries.takeIf { it.isNotEmpty() }
    }

    /** The column a word overlaps most, between the [edges]. */
    private fun columnOf(word: OcrWord, edges: List<Float>): Int {
        val box = word.bounds
        var best = 0
        var bestOverlap = -1f
        for (c in 0 until edges.size - 1) {
            val overlap = min(box[2], edges[c + 1]) - max(box[0], edges[c])
            if (overlap > bestOverlap) {
                bestOverlap = overlap
                best = c
            }
        }
        return best
    }

    /** The grid without the rows and columns that have nothing in them. */
    private fun withoutEmpty(grid: List<List<String>>): List<List<String>> {
        val width = grid.maxOfOrNull { it.size } ?: 0
        val keepRows = grid.filter { row -> row.any { it.isNotBlank() } }
        val keepColumns = (0 until width).filter { c -> keepRows.any { it.getOrNull(c)?.isNotBlank() == true } }
        return keepRows.map { row -> keepColumns.map { c -> row.getOrElse(c) { "" } } }
    }

    private fun centreX(word: OcrWord): Float = word.bounds.let { (it[0] + it[2]) / 2f }

    private fun centreY(word: OcrWord): Float = word.bounds.let { (it[1] + it[3]) / 2f }

    private const val MERGE = 0.006f

    /** How far, as a share of the page, a rule may stop short of another and still be part of the same grid. */
    private const val TOUCH = 0.02f

    /** A gap between rows taller than this many usual pitches ends one table and starts the next. */
    private const val BLOCK_GAP = 3f

    /** A line closer than this share of the usual row pitch to the one above is that row's second line. */
    private const val WRAP_PITCH = 0.75f

    /** A rule counts as an edge when it covers the stretch but for this share at each end (rules stop short of a crossing). */
    private const val EDGE_INSET = 0.25f
    private const val ROW_TOLERANCE = 0.6f
    private const val BINS = 1000
    private const val MIN_GAP_BINS = 6
    private const val GAP_CHARS = 1.6f
    private const val GAP_TOLERANCE = 0.08f
}
