// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.extract

import app.openscanner.core.model.Point
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrWord

/** A line of OCR text at [top] (a fraction of the page) with letters [height] tall, as the recogniser reports one. */
internal fun ocrLine(text: String, top: Float, height: Float = 0.05f): OcrLine {
    val words = text.split(' ').filter { it.isNotEmpty() }
    val width = 0.9f / words.size.coerceAtLeast(1)
    return OcrLine(
        words.mapIndexed { i, word ->
            val left = 0.05f + i * width
            OcrWord(
                text = word,
                corners = listOf(
                    Point(left, top),
                    Point(left + width * 0.9f, top),
                    Point(left + width * 0.9f, top + height),
                    Point(left, top + height),
                ),
                confidence = 0.9f,
                lineIndex = 0,
            )
        },
    )
}

/** A page whose lines run down it from the top, each with its own letter height and a gap below. */
internal fun ocrPage(vararg lines: Pair<String, Float>): OcrPageResult {
    var top = 0.02f
    val made = lines.map { (text, height) ->
        ocrLine(text, top, height).also { top += height + 0.02f }
    }
    return OcrPageResult("p1", made, "en", "test", "1")
}

internal fun plainPage(vararg texts: String): OcrPageResult = ocrPage(*texts.map { it to 0.04f }.toTypedArray())
