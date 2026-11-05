// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr

/**
 * The order a page's lines are read in (M1 1.8-03).
 *
 * A recogniser finds lines in whatever order its detector produced them, which is not an order anyone reads in. On a
 * single column the answer is top to bottom, but the moment there are two columns, a sidebar, or a table, "sort by y"
 * reads straight across the gutter and the sentence of one column is interleaved with the sentence of the other - which
 * is exactly the text a search index, a TXT export and a screen reader must not be given.
 *
 * The classic answer is the **recursive XY-cut**, and this is it. Look at the lines of a region and find the widest
 * empty band, horizontally or vertically. A band wide enough to be a margin is a cut: the region splits there, and each
 * half is cut again. A region with no such band is a *block* - a paragraph, a column - and its lines are read top to
 * bottom. Gaps are measured in **line heights**, not in page fractions, so the same rule serves 9-point print and a
 * poster: a vertical gutter has to be wider than [MIN_VERTICAL_GAP] lines and a paragraph break taller than
 * [MIN_HORIZONTAL_GAP] of one. When both a horizontal and a vertical cut qualify, the wider one wins, which is what
 * makes a two-column page read down the left column before the right even though every line of the left has a partner
 * on the right at the same height.
 */
object ReadingOrder {
    /** A line's box, as fractions of the page. */
    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val height: Float get() = bottom - top
        val centreY: Float get() = (top + bottom) / 2f
    }

    /** A paragraph or column: the indices of its lines, in reading order. */
    data class Block(val lines: List<Int>)

    /**
     * The blocks of the page in reading order. Every index in `0 until boxes.size` appears exactly once.
     *
     * Every coordinate must be in **one unit on both axes** (A3b-001). A box in fractions of a page has its x measured in the
     * page width and its y in the page height, so a gutter across x is compared with a line height down y on a different scale:
     * the effective threshold is then about 1.06 line heights on an A4 portrait and about 2.1 on a landscape page. The caller
     * scales both axes by the same length, such as the page height.
     * [minVerticalGap] is the gutter threshold in line heights; it is only right for that same-unit input.
     */
    fun blocks(boxes: List<Box>, minVerticalGap: Float = MIN_VERTICAL_GAP): List<Block> {
        if (boxes.isEmpty()) return emptyList()
        val out = ArrayList<Block>()
        cut(boxes, boxes.indices.toList(), minVerticalGap, out)
        return out
    }

    private fun cut(boxes: List<Box>, group: List<Int>, minVerticalGap: Float, out: MutableList<Block>) {
        if (group.size <= 1) {
            out.add(Block(group))
            return
        }
        val lineHeight = median(group.map { boxes[it].height }).coerceAtLeast(MIN_LINE_HEIGHT)
        val horizontal = widestGap(group, { boxes[it].top }, { boxes[it].bottom })
        val vertical = widestGap(group, { boxes[it].left }, { boxes[it].right })

        val horizontalOk = horizontal != null && horizontal.width >= MIN_HORIZONTAL_GAP * lineHeight
        val verticalOk = vertical != null && vertical.width >= minVerticalGap * lineHeight &&
            isGutter(boxes, group, vertical)
        val useVertical = verticalOk && (!horizontalOk || vertical!!.width > horizontal!!.width)
        val gap = when {
            useVertical -> vertical
            horizontalOk -> horizontal
            else -> null
        }
        if (gap == null) {
            out.add(Block(rows(boxes, group)))
            return
        }
        val key: (Int) -> Float = if (useVertical) ({ boxes[it].left }) else ({ boxes[it].top })
        val first = group.filter { key(it) < gap.position }
        val second = group.filter { key(it) >= gap.position }
        // A cut that leaves one side empty would recurse for ever; it cannot happen with a real gap, but cannot be risked.
        if (first.isEmpty() || second.isEmpty()) {
            out.add(Block(rows(boxes, group)))
            return
        }
        cut(boxes, first, minVerticalGap, out)
        cut(boxes, second, minVerticalGap, out)
    }

    private class Gap(val position: Float, val width: Float)

    /**
     * True when the empty band is a **gutter between columns of text** and not the space between a label and its figure.
     *
     * A receipt's items and prices, a table's cells and a form's fields are all separated by a wide empty band with
     * lines on both sides, and cutting there would read every item and then every price. A gutter between real columns
     * is narrow next to the columns it separates - a few characters between two thirty-character columns - whereas a
     * label-and-figure gap is wide next to the figure it leaves. So the band is a gutter only when it is narrower than
     * [MAX_GUTTER_TO_COLUMN] of the *narrower* side's typical line.
     */
    private fun isGutter(boxes: List<Box>, group: List<Int>, gap: Gap?): Boolean {
        if (gap == null) return false
        val left = group.filter { boxes[it].left < gap.position }
        val right = group.filter { boxes[it].left >= gap.position }
        if (left.isEmpty() || right.isEmpty()) return false
        val leftWidth = median(left.map { boxes[it].right - boxes[it].left })
        val rightWidth = median(right.map { boxes[it].right - boxes[it].left })
        return gap.width <= MAX_GUTTER_TO_COLUMN * minOf(leftWidth, rightWidth)
    }

    /** The widest band of the axis that no line covers, with where it starts. */
    private fun widestGap(group: List<Int>, start: (Int) -> Float, end: (Int) -> Float): Gap? {
        val sorted = group.sortedBy(start)
        var reach = end(sorted.first())
        var best: Gap? = null
        for (i in 1 until sorted.size) {
            val s = start(sorted[i])
            if (s > reach && (best == null || s - reach > best.width)) best = Gap(position = s, width = s - reach)
            if (end(sorted[i]) > reach) reach = end(sorted[i])
        }
        return best
    }

    /**
     * The lines of a block in reading order: top to bottom, and left to right among lines that share a row. The detector
     * may split one printed line into two boxes at a wide space, and "by top" alone would then read them in either order.
     */
    private fun rows(boxes: List<Box>, group: List<Int>): List<Int> {
        val rows = ArrayList<MutableList<Int>>()
        for (index in group.sortedBy { boxes[it].centreY }) {
            val row = rows.lastOrNull()
            val sameRow = row != null && row.any { overlapsRow(boxes[it], boxes[index]) }
            if (sameRow) row!!.add(index) else rows.add(mutableListOf(index))
        }
        return rows.flatMap { row -> row.sortedBy { boxes[it].left } }
    }

    /** True when the two boxes share more than half of the shorter one's height. */
    private fun overlapsRow(a: Box, b: Box): Boolean {
        val overlap = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
        return overlap > ROW_OVERLAP * minOf(a.height, b.height)
    }

    private fun median(values: List<Float>): Float {
        val sorted = values.sorted()
        return sorted[sorted.size / 2]
    }

    /** A paragraph break: a gap at least this many line heights tall splits the region. */
    const val MIN_HORIZONTAL_GAP = 0.75f

    /**
     * A gutter: a gap at least this many line heights wide splits the region.
     *
     * Measured with the app's own detector and recogniser on justified two-column pages (A3b-001, 2026-10-29). With one unit on
     * both axes, a gutter whose band measures 1.49 line heights is split at 0.8 and at 1.0 and 1.2, but not at 1.5; a band of
     * 0.94 is split only at 0.8. The receipt, prose and two-column guard pages keep their order at every value tried. The old
     * 1.5 was compared across mixed units, which cut a band of about 1.06 line heights on an A4 portrait and about 2.1 on a
     * landscape page, so the same gutter was split on one page and not on the other.
     */
    const val MIN_VERTICAL_GAP = 0.8f

    /** A gutter is at most this fraction of the narrower column's median line width; wider is a label and a figure. */
    const val MAX_GUTTER_TO_COLUMN = 0.5f

    private const val MIN_LINE_HEIGHT = 1e-4f
    private const val ROW_OVERLAP = 0.5f
}
