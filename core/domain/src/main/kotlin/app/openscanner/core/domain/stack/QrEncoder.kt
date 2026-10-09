// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.stack

/**
 * A QR Code encoder for the short strings OpenScanner prints (M1 1.16-03): a separator sheet's `OS:SEP` and an `ASN` label.
 *
 * The vendored zxing-cpp is built with its readers only (the writers' encoding library was left out to keep the app small),
 * so the code a separator sheet carries is made here. It is deliberately small: byte mode, versions 1 to 4 (up to 62
 * bytes), error correction M or Q, and the standard eight masks scored by the standard four penalty rules. The test that
 * counts is the one on the device, which reads what this makes with the real reader.
 */
object QrEncoder {
    /** Error correction levels offered. Q survives about a quarter of the symbol being spoiled, M about 15%. */
    enum class Ecc(val formatBits: Int) {
        M(0),
        Q(3),
    }

    /** A finished symbol: [size] modules a side, row by row, true for dark. The quiet zone is the caller's. */
    class Code(val size: Int, private val modules: BooleanArray) {
        operator fun get(x: Int, y: Int): Boolean = modules[y * size + x]
    }

    private class Layout(val version: Int, val dataCodewords: Int, val eccPerBlock: Int, val blocks: Int)

    // Version, level -> (data codewords, error-correction codewords per block, blocks), from ISO/IEC 18004 table 9.
    private fun layout(version: Int, ecc: Ecc): Layout = when (ecc) {
        Ecc.M -> when (version) {
            1 -> Layout(1, 16, 10, 1)
            2 -> Layout(2, 28, 16, 1)
            3 -> Layout(3, 44, 26, 1)
            else -> Layout(4, 64, 18, 2)
        }

        Ecc.Q -> when (version) {
            1 -> Layout(1, 13, 13, 1)
            2 -> Layout(2, 22, 22, 1)
            3 -> Layout(3, 34, 18, 2)
            else -> Layout(4, 48, 26, 2)
        }
    }

    private const val MAX_VERSION = 4
    private const val BYTE_MODE = 0b0100

    /** The longest string, in UTF-8 bytes, that [ecc] can hold. */
    fun capacity(ecc: Ecc): Int = (layout(MAX_VERSION, ecc).dataCodewords * 8 - 12) / 8

    fun encode(text: String, ecc: Ecc = Ecc.Q): Code {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val chosen =
            (1..MAX_VERSION).map { layout(it, ecc) }.firstOrNull { bytes.size <= (it.dataCodewords * 8 - 12) / 8 }
                ?: throw IllegalArgumentException(
                    "${bytes.size} bytes do not fit a QR code of version $MAX_VERSION at $ecc",
                )
        val data = dataCodewords(bytes, chosen)
        val all = interleave(data, chosen)
        return draw(chosen.version, ecc, all)
    }

    // ---- the bit stream and Reed-Solomon ---------------------------------------------------------------------------

    private fun dataCodewords(bytes: ByteArray, layout: Layout): ByteArray {
        val bits = ArrayList<Boolean>()

        fun put(value: Int, count: Int) {
            for (i in count - 1 downTo 0) bits += ((value ushr i) and 1) == 1
        }
        put(BYTE_MODE, 4)
        put(bytes.size, 8)
        bytes.forEach { put(it.toInt() and 0xFF, 8) }
        val capacityBits = layout.dataCodewords * 8
        put(0, minOf(4, capacityBits - bits.size))
        while (bits.size % 8 != 0) bits += false
        val out = ByteArray(layout.dataCodewords)
        for (i in 0 until bits.size / 8) {
            var value = 0
            for (j in 0 until 8) value = (value shl 1) or (if (bits[i * 8 + j]) 1 else 0)
            out[i] = value.toByte()
        }
        var pad = 0xEC
        for (i in bits.size / 8 until out.size) {
            out[i] = pad.toByte()
            pad = pad xor (0xEC xor 0x11)
        }
        return out
    }

    private fun interleave(data: ByteArray, layout: Layout): ByteArray {
        val perBlock = data.size / layout.blocks
        val dataBlocks = List(layout.blocks) { data.copyOfRange(it * perBlock, (it + 1) * perBlock) }
        val eccBlocks = dataBlocks.map { reedSolomon(it, layout.eccPerBlock) }
        val out = ArrayList<Byte>()
        for (i in 0 until perBlock) dataBlocks.forEach { out += it[i] }
        for (i in 0 until layout.eccPerBlock) eccBlocks.forEach { out += it[i] }
        return out.toByteArray()
    }

    /** The Reed-Solomon remainder of [data] over GF(256) with the QR polynomial 0x11D: [count] codewords. */
    internal fun reedSolomon(data: ByteArray, count: Int): ByteArray {
        val generator = generator(count)
        val remainder = IntArray(count)
        for (byte in data) {
            val factor = (byte.toInt() and 0xFF) xor remainder[0]
            for (i in 0 until count - 1) remainder[i] = remainder[i + 1]
            remainder[count - 1] = 0
            for (i in 0 until count) remainder[i] = remainder[i] xor multiply(generator[i], factor)
        }
        return ByteArray(count) { remainder[it].toByte() }
    }

    /** The coefficients of (x - a^0)(x - a^1)...(x - a^(degree-1)), highest power first, without the leading 1. */
    private fun generator(degree: Int): IntArray {
        val result = IntArray(degree)
        result[degree - 1] = 1
        var root = 1
        for (i in 0 until degree) {
            for (j in 0 until degree) {
                result[j] = multiply(result[j], root)
                if (j + 1 < degree) result[j] = result[j] xor result[j + 1]
            }
            root = multiply(root, 2)
        }
        return result
    }

    private fun multiply(x: Int, y: Int): Int {
        var z = 0
        for (i in 7 downTo 0) {
            z = (z shl 1) xor ((z ushr 7) * 0x11D)
            z = z xor (((y ushr i) and 1) * x)
        }
        return z
    }

    // ---- the symbol ------------------------------------------------------------------------------------------------

    private class Canvas(val size: Int) {
        val dark = BooleanArray(size * size)
        val function = BooleanArray(size * size)

        fun set(x: Int, y: Int, value: Boolean) {
            dark[y * size + x] = value
            function[y * size + x] = true
        }
    }

    private fun draw(version: Int, ecc: Ecc, codewords: ByteArray): Code {
        val size = 17 + 4 * version
        val base = Canvas(size)
        drawFunctionPatterns(base, version)
        drawCodewords(base, codewords)

        var bestMask = 0
        var bestPenalty = Int.MAX_VALUE
        var best: BooleanArray? = null
        for (mask in 0 until MASKS) {
            val candidate = Canvas(size).also {
                base.dark.copyInto(it.dark)
                base.function.copyInto(it.function)
            }
            applyMask(candidate, mask)
            drawFormat(candidate, ecc, mask)
            val penalty = penalty(candidate)
            if (penalty < bestPenalty) {
                bestPenalty = penalty
                bestMask = mask
                best = candidate.dark
            }
        }
        check(best != null && bestMask in 0 until MASKS)
        return Code(size, best)
    }

    private fun drawFunctionPatterns(canvas: Canvas, version: Int) {
        val size = canvas.size
        for (i in 0 until size) {
            canvas.set(6, i, i % 2 == 0)
            canvas.set(i, 6, i % 2 == 0)
        }
        finder(canvas, 3, 3)
        finder(canvas, size - 4, 3)
        finder(canvas, 3, size - 4)
        if (version >= 2) alignment(canvas, size - 7, size - 7)
        // Reserve the format areas so the data is not placed on them; the real bits are written once the mask is known.
        drawFormat(canvas, Ecc.M, 0)
    }

    private fun finder(canvas: Canvas, cx: Int, cy: Int) {
        for (dy in -4..4) {
            for (dx in -4..4) {
                val x = cx + dx
                val y = cy + dy
                if (x < 0 || y < 0 || x >= canvas.size || y >= canvas.size) continue
                val distance = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                canvas.set(x, y, distance != 2 && distance != 4)
            }
        }
    }

    private fun alignment(canvas: Canvas, cx: Int, cy: Int) {
        for (dy in -2..2) {
            for (dx in -2..2) {
                canvas.set(cx + dx, cy + dy, maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) != 1)
            }
        }
    }

    private fun drawFormat(canvas: Canvas, ecc: Ecc, mask: Int) {
        val data = (ecc.formatBits shl 3) or mask
        var remainder = data
        for (i in 0 until 10) remainder = (remainder shl 1) xor ((remainder ushr 9) * 0x537)
        val bits = ((data shl 10) or remainder) xor 0x5412
        fun bit(i: Int) = ((bits ushr i) and 1) != 0
        val size = canvas.size
        for (i in 0..5) canvas.set(8, i, bit(i))
        canvas.set(8, 7, bit(6))
        canvas.set(8, 8, bit(7))
        canvas.set(7, 8, bit(8))
        for (i in 9..14) canvas.set(14 - i, 8, bit(i))
        for (i in 0..7) canvas.set(size - 1 - i, 8, bit(i))
        for (i in 8..14) canvas.set(8, size - 15 + i, bit(i))
        canvas.set(8, size - 8, true)
    }

    private fun drawCodewords(canvas: Canvas, codewords: ByteArray) {
        val size = canvas.size
        var bit = 0
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right = 5
            for (vertical in 0 until size) {
                for (j in 0 until 2) {
                    val x = right - j
                    val upward = ((right + 1) and 2) == 0
                    val y = if (upward) size - 1 - vertical else vertical
                    if (!canvas.function[y * size + x] && bit < codewords.size * 8) {
                        canvas.dark[y * size + x] = ((codewords[bit ushr 3].toInt() ushr (7 - (bit and 7))) and 1) != 0
                        bit++
                    }
                }
            }
            right -= 2
        }
    }

    private fun applyMask(canvas: Canvas, mask: Int) {
        val size = canvas.size
        for (y in 0 until size) {
            for (x in 0 until size) {
                if (canvas.function[y * size + x]) continue
                val invert = when (mask) {
                    0 -> (x + y) % 2 == 0
                    1 -> y % 2 == 0
                    2 -> x % 3 == 0
                    3 -> (x + y) % 3 == 0
                    4 -> (x / 3 + y / 2) % 2 == 0
                    5 -> x * y % 2 + x * y % 3 == 0
                    6 -> (x * y % 2 + x * y % 3) % 2 == 0
                    else -> ((x + y) % 2 + x * y % 3) % 2 == 0
                }
                if (invert) canvas.dark[y * size + x] = !canvas.dark[y * size + x]
            }
        }
    }

    /** The four penalty rules of ISO/IEC 18004 section 7.8.3: a lower score is a symbol easier to read. */
    private fun penalty(canvas: Canvas): Int {
        val size = canvas.size
        fun at(x: Int, y: Int) = canvas.dark[y * size + x]
        var total = 0
        // Rule 1: five or more in a row or column.
        for (line in 0 until size) {
            for (vertical in listOf(false, true)) {
                var run = 1
                for (i in 1 until size) {
                    val same = if (vertical) at(line, i) == at(line, i - 1) else at(i, line) == at(i - 1, line)
                    if (same) {
                        run++
                        if (run == 5)
                            total += 3
                        else if (run > 5)
                            total++
                    } else {
                        run = 1
                    }
                }
            }
        }
        // Rule 2: 2 x 2 blocks of one colour.
        for (y in 0 until size - 1) {
            for (x in 0 until size - 1) {
                val c = at(x, y)
                if (c == at(x + 1, y) && c == at(x, y + 1) && c == at(x + 1, y + 1)) total += 3
            }
        }
        // Rule 3: the finder-like pattern 1:1:3:1:1 with four light modules to one side.
        val pattern = booleanArrayOf(true, false, true, true, true, false, true)
        for (line in 0 until size) {
            for (vertical in listOf(false, true)) {
                for (start in 0..size - pattern.size) {
                    fun cell(i: Int) = if (vertical) at(line, i) else at(i, line)
                    if (pattern.indices.all { cell(start + it) == pattern[it] }) {
                        val before = (1..4).all { start - it < 0 || !cell(start - it) } && start - 4 >= 0
                        val after =
                            (0 until 4).all { start + pattern.size + it >= size || !cell(start + pattern.size + it) } &&
                                start + pattern.size + 3 < size
                        if (before) total += 40
                        if (after) total += 40
                    }
                }
            }
        }
        // Rule 4: how far the share of dark modules is from half.
        val darkCount = canvas.dark.count { it }
        val percent = darkCount * 100 / (size * size)
        total += kotlin.math.abs(percent - 50) / 5 * 10
        return total
    }

    private const val MASKS = 8
}
