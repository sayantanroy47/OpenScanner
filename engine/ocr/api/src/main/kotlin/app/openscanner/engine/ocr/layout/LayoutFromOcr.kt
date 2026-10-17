// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.layout

import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult

/** A word gap wider than this many word heights starts a new segment: a table cell, not a space between words. */
private const val SEGMENT_GAP = 1.0f

/**
 * A recognised page as the layout analyser reads it. Each line keeps its words' order; the words are grouped into segments
 * wherever the space between two of them is wider than [SEGMENT_GAP] of a word's height.
 */
fun OcrPageResult.toLayoutPage(): LayoutPage = LayoutPage(lines.mapNotNull { layoutLineOf(it) })

private fun layoutLineOf(line: OcrLine): LayoutLine? {
    val words = line.words.filter { it.hasUsableBox && it.text.isNotBlank() }
    if (words.isEmpty()) return null
    val boxes = words.map { it.bounds }
    val height = boxes.map { it[3] - it[1] }.sorted().let { it[it.size / 2] }
    val groups = mutableListOf(mutableListOf(0))
    for (i in 1 until words.size) {
        val gap = boxes[i][0] - boxes[i - 1][2]
        if (gap > SEGMENT_GAP * height) groups.add(mutableListOf(i)) else groups.last().add(i)
    }
    val segments = groups.map { group ->
        LayoutSegment(
            left = group.minOf { boxes[it][0] },
            right = group.maxOf { boxes[it][2] },
            text = group.joinToString(" ") { words[it].text },
        )
    }
    return LayoutLine(
        text = words.joinToString(" ") { it.text },
        left = boxes.minOf { it[0] },
        top = boxes.minOf { it[1] },
        right = boxes.maxOf { it[2] },
        bottom = boxes.maxOf { it[3] },
        segments = segments,
    )
}
