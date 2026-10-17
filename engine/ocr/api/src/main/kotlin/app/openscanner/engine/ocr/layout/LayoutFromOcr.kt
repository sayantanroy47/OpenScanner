// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.layout

import app.openscanner.engine.ocr.OcrPageResult

/** A word with its box, in page fractions, as the layout adapters hand it over. */
data class LayoutWord(val text: String, val left: Float, val top: Float, val right: Float, val bottom: Float)

/** A word gap wider than this many word heights starts a new segment: a table cell, not a space between words. */
private const val SEGMENT_GAP = 1.0f

/**
 * One line from its words, in the order they are read. The words are grouped into segments wherever the space between two
 * of them is wider than [SEGMENT_GAP] of a word's height. Returns null for a line with no word that has a box.
 */
fun layoutLineOf(words: List<LayoutWord>): LayoutLine? {
    val usable = words.filter { it.text.isNotBlank() && it.right > it.left && it.bottom > it.top }
    if (usable.isEmpty()) return null
    val heights = usable.map { it.bottom - it.top }.sorted()
    val height = heights[heights.size / 2]
    val groups = mutableListOf(mutableListOf(0))
    for (i in 1 until usable.size) {
        val gap = usable[i].left - usable[i - 1].right
        if (gap > SEGMENT_GAP * height) groups.add(mutableListOf(i)) else groups.last().add(i)
    }
    val segments = groups.map { group ->
        LayoutSegment(
            left = group.minOf { usable[it].left },
            right = group.maxOf { usable[it].right },
            text = group.joinToString(" ") { usable[it].text },
        )
    }
    return LayoutLine(
        text = usable.joinToString(" ") { it.text },
        left = usable.minOf { it.left },
        top = usable.minOf { it.top },
        right = usable.maxOf { it.right },
        bottom = usable.maxOf { it.bottom },
        segments = segments,
    )
}

/**
 * A recognised page as the layout analyser reads it: each OCR line becomes a layout line, its words kept in the order OCR
 * gave them (which is left to right within a line).
 */
fun OcrPageResult.toLayoutPage(): LayoutPage = LayoutPage(
    lines.mapNotNull { line ->
        layoutLineOf(
            line.words.filter { it.hasUsableBox }.map { word ->
                val box = word.bounds
                LayoutWord(word.text, box[0], box[1], box[2], box[3])
            },
        )
    },
)
