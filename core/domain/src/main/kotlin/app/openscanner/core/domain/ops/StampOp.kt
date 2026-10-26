// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ops

import app.openscanner.core.model.RecipeOpIds
import app.openscanner.engine.imaging.PixelImage
import kotlin.math.max

/**
 * A line of text drawn into a corner of the finished page (M1 1.23-02, FR-SEC-005): the time and place an evidence scan was
 * taken, so they are visible on the picture and not only in the signed record.
 *
 * It is drawn in white on a dark band along the bottom left, in a small bitmap font of its own ([StampFont]) so that it needs
 * no platform text engine and a host test can check it pixel by pixel. The characters it knows are the ones a time and a
 * position are made of - digits, `- : . ,` space, `U T C N S E W` - and any other is left out. Like the eraser it works on the
 * finished picture ([OpStage.LATE]), so it is never turned or filtered after it is drawn.
 *
 * The stamp is drawn into the render only. The page's **original**, which the evidence record signs, has no stamp.
 */
class StampOp : RecipeOpHandler {
    override val schema: OpSchema = SCHEMA

    override val engineVersion: String = ENGINE_VERSION

    override val stage: OpStage = OpStage.LATE

    override fun apply(image: PixelImage, parameters: OpParameters, context: OpContext): PixelImage {
        val text = parameters.text(TEXT).filter { it in StampFont.KNOWN }
        if (text.isBlank()) return image
        // A font pixel is about a 320th of the picture's width, so the line is readable at any size and never wider than the page.
        val unit = max(1, image.width / UNITS_ACROSS)
        val glyphWidth = (StampFont.WIDTH + 1) * unit
        val maxChars = max(1, (image.width - 2 * PADDING * unit) / glyphWidth)
        val line = text.take(maxChars)
        val textWidth = line.length * glyphWidth
        val textHeight = StampFont.HEIGHT * unit
        val band = textHeight + 2 * PADDING * unit
        if (band >= image.height) return image
        val out = image.copy()
        val left = 0
        val top = out.height - band
        val bandWidth = minOf(out.width, textWidth + 2 * PADDING * unit)
        for (y in top until out.height) {
            for (x in left until bandWidth) {
                // The band darkens what is under it rather than hiding it entirely, so the page stays visible.
                out.set(x, y, out.red(x, y) / 4, out.green(x, y) / 4, out.blue(x, y) / 4)
            }
        }
        var x0 = left + PADDING * unit
        val y0 = top + PADDING * unit
        for (character in line) {
            val rows = StampFont.glyph(character)
            for (row in 0 until StampFont.HEIGHT) {
                for (column in 0 until StampFont.WIDTH) {
                    if (rows[row] shr (StampFont.WIDTH - 1 - column) and 1 == 0) continue
                    for (dy in 0 until unit) {
                        for (dx in 0 until unit) {
                            out.set(x0 + column * unit + dx, y0 + row * unit + dy, WHITE, WHITE, WHITE)
                        }
                    }
                }
            }
            x0 += glyphWidth
        }
        return out
    }

    companion object {
        const val ID = RecipeOpIds.STAMP
        const val TEXT = "text"
        const val ENGINE_VERSION = "stamp-font5x7-1"
        const val MAX_LENGTH = 120
        private const val UNITS_ACROSS = 320
        private const val PADDING = 2
        private const val WHITE = 255

        // Every character of StampFont.KNOWN: an evidence stamp on a phone whose zone is not UTC also writes the local time and
        // its offset in brackets, such as "(21:08 +05:30)", and the schema must accept what the stamp is made of.
        private val ALLOWED = Regex("^[0-9A-Z:.,+/()\\- ]*$")

        val SCHEMA = OpSchema(ID, version = 1, params = listOf(OpParam.TextParam(TEXT, MAX_LENGTH, ALLOWED)))
    }
}

/** A 5 x 7 pixel font of the characters a time and a position are written with. Each glyph is seven rows of five bits. */
internal object StampFont {
    const val WIDTH = 5
    const val HEIGHT = 7
    /** Digits, the capital letters, and the marks a time, an offset and a place are written with. */
    const val KNOWN = "0123456789-:.,+/() ABCDEFGHIJKLMNOPQRSTUVWXYZ"

    private val GLYPHS: Map<Char, IntArray> = mapOf(
        '0' to intArrayOf(0b01110, 0b10001, 0b10011, 0b10101, 0b11001, 0b10001, 0b01110),
        '1' to intArrayOf(0b00100, 0b01100, 0b00100, 0b00100, 0b00100, 0b00100, 0b01110),
        '2' to intArrayOf(0b01110, 0b10001, 0b00001, 0b00010, 0b00100, 0b01000, 0b11111),
        '3' to intArrayOf(0b11110, 0b00001, 0b00001, 0b01110, 0b00001, 0b00001, 0b11110),
        '4' to intArrayOf(0b00010, 0b00110, 0b01010, 0b10010, 0b11111, 0b00010, 0b00010),
        '5' to intArrayOf(0b11111, 0b10000, 0b11110, 0b00001, 0b00001, 0b10001, 0b01110),
        '6' to intArrayOf(0b00110, 0b01000, 0b10000, 0b11110, 0b10001, 0b10001, 0b01110),
        '7' to intArrayOf(0b11111, 0b00001, 0b00010, 0b00100, 0b01000, 0b01000, 0b01000),
        '8' to intArrayOf(0b01110, 0b10001, 0b10001, 0b01110, 0b10001, 0b10001, 0b01110),
        '9' to intArrayOf(0b01110, 0b10001, 0b10001, 0b01111, 0b00001, 0b00010, 0b01100),
        '-' to intArrayOf(0, 0, 0, 0b11111, 0, 0, 0),
        ':' to intArrayOf(0, 0b01100, 0b01100, 0, 0b01100, 0b01100, 0),
        '.' to intArrayOf(0, 0, 0, 0, 0, 0b01100, 0b01100),
        ',' to intArrayOf(0, 0, 0, 0, 0b01100, 0b00100, 0b01000),
        ' ' to intArrayOf(0, 0, 0, 0, 0, 0, 0),
        'U' to intArrayOf(0b10001, 0b10001, 0b10001, 0b10001, 0b10001, 0b10001, 0b01110),
        'T' to intArrayOf(0b11111, 0b00100, 0b00100, 0b00100, 0b00100, 0b00100, 0b00100),
        'C' to intArrayOf(0b01110, 0b10001, 0b10000, 0b10000, 0b10000, 0b10001, 0b01110),
        'N' to intArrayOf(0b10001, 0b11001, 0b10101, 0b10011, 0b10001, 0b10001, 0b10001),
        'S' to intArrayOf(0b01111, 0b10000, 0b10000, 0b01110, 0b00001, 0b00001, 0b11110),
        'E' to intArrayOf(0b11111, 0b10000, 0b10000, 0b11110, 0b10000, 0b10000, 0b11111),
        'W' to intArrayOf(0b10001, 0b10001, 0b10001, 0b10101, 0b10101, 0b11011, 0b10001),
        'A' to intArrayOf(0b01110, 0b10001, 0b10001, 0b11111, 0b10001, 0b10001, 0b10001),
        'B' to intArrayOf(0b11110, 0b10001, 0b10001, 0b11110, 0b10001, 0b10001, 0b11110),
        'D' to intArrayOf(0b11100, 0b10010, 0b10001, 0b10001, 0b10001, 0b10010, 0b11100),
        'F' to intArrayOf(0b11111, 0b10000, 0b10000, 0b11110, 0b10000, 0b10000, 0b10000),
        'G' to intArrayOf(0b01110, 0b10001, 0b10000, 0b10111, 0b10001, 0b10001, 0b01111),
        'H' to intArrayOf(0b10001, 0b10001, 0b10001, 0b11111, 0b10001, 0b10001, 0b10001),
        'I' to intArrayOf(0b01110, 0b00100, 0b00100, 0b00100, 0b00100, 0b00100, 0b01110),
        'J' to intArrayOf(0b00111, 0b00010, 0b00010, 0b00010, 0b00010, 0b10010, 0b01100),
        'K' to intArrayOf(0b10001, 0b10010, 0b10100, 0b11000, 0b10100, 0b10010, 0b10001),
        'L' to intArrayOf(0b10000, 0b10000, 0b10000, 0b10000, 0b10000, 0b10000, 0b11111),
        'M' to intArrayOf(0b10001, 0b11011, 0b10101, 0b10101, 0b10001, 0b10001, 0b10001),
        'O' to intArrayOf(0b01110, 0b10001, 0b10001, 0b10001, 0b10001, 0b10001, 0b01110),
        'P' to intArrayOf(0b11110, 0b10001, 0b10001, 0b11110, 0b10000, 0b10000, 0b10000),
        'Q' to intArrayOf(0b01110, 0b10001, 0b10001, 0b10001, 0b10101, 0b10010, 0b01101),
        'R' to intArrayOf(0b11110, 0b10001, 0b10001, 0b11110, 0b10100, 0b10010, 0b10001),
        'V' to intArrayOf(0b10001, 0b10001, 0b10001, 0b10001, 0b10001, 0b01010, 0b00100),
        'X' to intArrayOf(0b10001, 0b10001, 0b01010, 0b00100, 0b01010, 0b10001, 0b10001),
        'Y' to intArrayOf(0b10001, 0b10001, 0b01010, 0b00100, 0b00100, 0b00100, 0b00100),
        'Z' to intArrayOf(0b11111, 0b00001, 0b00010, 0b00100, 0b01000, 0b10000, 0b11111),
        '+' to intArrayOf(0, 0b00100, 0b00100, 0b11111, 0b00100, 0b00100, 0),
        '/' to intArrayOf(0b00001, 0b00010, 0b00010, 0b00100, 0b01000, 0b01000, 0b10000),
        '(' to intArrayOf(0b00010, 0b00100, 0b01000, 0b01000, 0b01000, 0b00100, 0b00010),
        ')' to intArrayOf(0b01000, 0b00100, 0b00010, 0b00010, 0b00010, 0b00100, 0b01000),
    )

    fun glyph(character: Char): IntArray = GLYPHS[character] ?: GLYPHS.getValue(' ')
}
