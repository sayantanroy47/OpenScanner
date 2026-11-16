// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.tiff

/**
 * CCITT Group 4 (ITU-T T.6) encoding of a bilevel picture, the two-dimensional coding that TIFF calls compression 4.
 *
 * Each row is coded against the row above it, which for the first row is an imaginary all-white line. Every row is one of the
 * three modes of T.6: pass, horizontal, or vertical with an offset of up to three pixels from the reference line. The output ends
 * with the end-of-facsimile block (two end-of-line codes), and the last byte is padded with zero bits.
 *
 * A colour is 0 for white and 1 for black. The bits of the input are 1 for white, which is what the pixel rows of
 * [TiffBilevelPage] hold, so a bit is read as the colour `1 - bit`.
 */
internal class CcittG4Encoder {
    /**
     * The Group 4 coding of [rows] rows of [columns] pixels, which are [stride] bytes apart in [bits]. The result is one strip:
     * a Group 4 strip never refers to rows of another strip, so each strip starts from the imaginary white line.
     */
    fun encode(bits: ByteArray, columns: Int, rows: Int, stride: Int): ByteArray {
        require(columns > 0 && rows > 0) { "a picture must have rows and columns, got ${columns}x$rows" }
        require(stride >= (columns + 7) / 8) { "a row of $columns pixels needs at least ${(columns + 7) / 8} bytes, got $stride" }
        val out = BitWriter(stride * rows / 4 + 16)
        for (row in 0 until rows) {
            val base = row * stride
            if (row == 0) {
                encodeRow(out, bits, base, null, 0, columns)
            } else {
                encodeRow(out, bits, base, bits, base - stride, columns)
            }
        }
        putCode(out, CcittCodes.EOL)
        putCode(out, CcittCodes.EOL)
        return out.toByteArray()
    }

    private fun encodeRow(out: BitWriter, line: ByteArray, base: Int, ref: ByteArray?, refBase: Int, columns: Int) {
        var a0 = -1
        var color = WHITE
        while (a0 < columns) {
            val a1 = findChanging(line, base, a0, columns)
            val b1 = findChangingColor(ref, refBase, a0, columns, color xor 1)
            val b2 = findChanging(ref, refBase, b1, columns)
            val delta = a1 - b1
            if (a0 < 0) a0 = 0
            when {
                b2 < a1 -> {
                    putCode(out, CcittCodes.PASS)
                    a0 = b2
                }

                delta in -3..3 -> {
                    putCode(out, CcittCodes.VERTICAL[delta + 3])
                    a0 = a1
                    color = color xor 1
                }

                else -> {
                    val a2 = findChanging(line, base, a1, columns)
                    putCode(out, CcittCodes.HORIZONTAL)
                    putRun(out, a1 - a0, color)
                    putRun(out, a2 - a1, color xor 1)
                    a0 = a2
                }
            }
        }
    }

    /** The colour of pixel [x] of the row at [base]: 0 for white, 1 for black. */
    private fun colorAt(line: ByteArray, base: Int, x: Int): Int =
        ((line[base + (x ushr 3)].toInt() ushr (7 - (x and 7))) and 1) xor 1

    /**
     * The first pixel after [from] where the colour changes, or [columns] when it does not. A search from -1 treats the pixel
     * before the row as white, so a row that starts black has a change at 0.
     */
    private fun findChanging(line: ByteArray?, base: Int, from: Int, columns: Int): Int {
        if (line == null || from >= columns) return columns
        val a: Int
        var x: Int
        if (from == -1) {
            a = WHITE
            x = 0
        } else {
            a = colorAt(line, base, from)
            x = from + 1
        }
        while (x < columns) {
            if (colorAt(line, base, x) != a) break
            x++
        }
        return x
    }

    /** The first change at or after [from] that leads to [color], or [columns] when there is none. */
    private fun findChangingColor(line: ByteArray?, base: Int, from: Int, columns: Int, color: Int): Int {
        if (line == null || from >= columns) return columns
        var x = findChanging(line, base, from, columns)
        if (x < columns && colorAt(line, base, x) != color) x = findChanging(line, base, x, columns)
        return x
    }

    /** A run of [run] pixels of [color]: make-up codes for the multiples of 64, then the termination code for the rest. */
    private fun putRun(out: BitWriter, run: Int, color: Int) {
        val codes = if (color == WHITE) CcittCodes.WHITE else CcittCodes.BLACK
        if (run > MAX_TERMINATING) {
            var multiples = run shr 6
            while (multiples > MAX_MAKEUP) {
                putCode(out, codes.makeup[MAX_MAKEUP])
                multiples -= MAX_MAKEUP
            }
            if (multiples > 0) putCode(out, codes.makeup[multiples])
            putCode(out, codes.termination[run and MAX_TERMINATING])
        } else {
            putCode(out, codes.termination[run])
        }
    }

    private fun putCode(out: BitWriter, code: CcittCodes.Code) {
        out.write(code.code, code.bits)
    }

    private companion object {
        const val WHITE = 0
        const val MAX_TERMINATING = 63
        const val MAX_MAKEUP = 40
    }
}
