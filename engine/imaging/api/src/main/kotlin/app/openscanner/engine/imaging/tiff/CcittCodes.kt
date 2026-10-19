// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.tiff

/**
 * The code words of ITU-T T.4 and T.6 (CCITT Group 3 and 4) that a bilevel page is made of: the run lengths of white and black
 * runs, and the two-dimensional mode codes. Each code is a value and its length in bits, as the standard lists them.
 */
internal object CcittCodes {
    /** One code word: the bits in [code], [bits] long, the first bit transmitted being the most significant. */
    class Code(val code: Int, val bits: Int)

    /** The two-dimensional coding modes (T.6, table 4). */
    val PASS = Code(0x1, 4)
    val HORIZONTAL = Code(0x1, 3)

    /**
     * `VERTICAL[d + 3]` is the code for a vertical mode, where `d = a1 - b1` is how far the changing element a1 lies from the
     * reference's b1, from -3 to +3, so a1 = b1 + d. A positive offset is VR (a1 to the right of b1), a negative one is VL.
     */
    val VERTICAL: Array<Code> = arrayOf(
        Code(0x2, 7), // d = -3, VL3 (0000010): a1 three pixels left of b1
        Code(0x2, 6), // d = -2, VL2 (000010)
        Code(0x2, 3), // d = -1, VL1 (010)
        Code(0x1, 1), // d = 0, V0 (1)
        Code(0x3, 3), // d = +1, VR1 (011)
        Code(0x3, 6), // d = +2, VR2 (000011)
        Code(0x3, 7), // d = +3, VR3 (0000011)
    )

    /** The end-of-line code: twelve bits, eleven zeros and a one. Two of them end a Group 4 strip (EOFB). */
    val EOL = Code(0x1, 12)

    /**
     * A run of [termination]`[n]` for n in 0..63. A longer run is make-up codes for its multiples of 64, [makeup]`[m]` standing for
     * `m * 64` (index 0 is unused), followed by the termination code for the rest. The make-up codes stop at 2560.
     */
    class RunCodes(val termination: Array<Code>, val makeup: Array<Code>)

    val WHITE = RunCodes(
        termination = codes(
            0x35 to 8, 0x7 to 6, 0x7 to 4, 0x8 to 4, 0xb to 4, 0xc to 4, 0xe to 4, 0xf to 4,
            0x13 to 5, 0x14 to 5, 0x7 to 5, 0x8 to 5, 0x8 to 6, 0x3 to 6, 0x34 to 6, 0x35 to 6,
            0x2a to 6, 0x2b to 6, 0x27 to 7, 0xc to 7, 0x8 to 7, 0x17 to 7, 0x3 to 7, 0x4 to 7,
            0x28 to 7, 0x2b to 7, 0x13 to 7, 0x24 to 7, 0x18 to 7, 0x2 to 8, 0x3 to 8, 0x1a to 8,
            0x1b to 8, 0x12 to 8, 0x13 to 8, 0x14 to 8, 0x15 to 8, 0x16 to 8, 0x17 to 8, 0x28 to 8,
            0x29 to 8, 0x2a to 8, 0x2b to 8, 0x2c to 8, 0x2d to 8, 0x4 to 8, 0x5 to 8, 0xa to 8,
            0xb to 8, 0x52 to 8, 0x53 to 8, 0x54 to 8, 0x55 to 8, 0x24 to 8, 0x25 to 8, 0x58 to 8,
            0x59 to 8, 0x5a to 8, 0x5b to 8, 0x4a to 8, 0x4b to 8, 0x32 to 8, 0x33 to 8, 0x34 to 8,
        ),
        makeup = codes(
            0 to 0, 0x1b to 5, 0x12 to 5, 0x17 to 6, 0x37 to 7, 0x36 to 8, 0x37 to 8, 0x64 to 8,
            0x65 to 8, 0x68 to 8, 0x67 to 8, 0xcc to 9, 0xcd to 9, 0xd2 to 9, 0xd3 to 9, 0xd4 to 9,
            0xd5 to 9, 0xd6 to 9, 0xd7 to 9, 0xd8 to 9, 0xd9 to 9, 0xda to 9, 0xdb to 9, 0x98 to 9,
            0x99 to 9, 0x9a to 9, 0x18 to 6, 0x9b to 9, 0x8 to 11, 0xc to 11, 0xd to 11, 0x12 to 12,
            0x13 to 12, 0x14 to 12, 0x15 to 12, 0x16 to 12, 0x17 to 12, 0x1c to 12, 0x1d to 12, 0x1e to 12,
            0x1f to 12,
        ),
    )

    val BLACK = RunCodes(
        termination = codes(
            0x37 to 10, 0x2 to 3, 0x3 to 2, 0x2 to 2, 0x3 to 3, 0x3 to 4, 0x2 to 4, 0x3 to 5,
            0x5 to 6, 0x4 to 6, 0x4 to 7, 0x5 to 7, 0x7 to 7, 0x4 to 8, 0x7 to 8, 0x18 to 9,
            0x17 to 10, 0x18 to 10, 0x8 to 10, 0x67 to 11, 0x68 to 11, 0x6c to 11, 0x37 to 11, 0x28 to 11,
            0x17 to 11, 0x18 to 11, 0xca to 12, 0xcb to 12, 0xcc to 12, 0xcd to 12, 0x68 to 12, 0x69 to 12,
            0x6a to 12, 0x6b to 12, 0xd2 to 12, 0xd3 to 12, 0xd4 to 12, 0xd5 to 12, 0xd6 to 12, 0xd7 to 12,
            0x6c to 12, 0x6d to 12, 0xda to 12, 0xdb to 12, 0x54 to 12, 0x55 to 12, 0x56 to 12, 0x57 to 12,
            0x64 to 12, 0x65 to 12, 0x52 to 12, 0x53 to 12, 0x24 to 12, 0x37 to 12, 0x38 to 12, 0x27 to 12,
            0x28 to 12, 0x58 to 12, 0x59 to 12, 0x2b to 12, 0x2c to 12, 0x5a to 12, 0x66 to 12, 0x67 to 12,
        ),
        makeup = codes(
            0 to 0, 0xf to 10, 0xc8 to 12, 0xc9 to 12, 0x5b to 12, 0x33 to 12, 0x34 to 12, 0x35 to 12,
            0x6c to 13, 0x6d to 13, 0x4a to 13, 0x4b to 13, 0x4c to 13, 0x4d to 13, 0x72 to 13, 0x73 to 13,
            0x74 to 13, 0x75 to 13, 0x76 to 13, 0x77 to 13, 0x52 to 13, 0x53 to 13, 0x54 to 13, 0x55 to 13,
            0x5a to 13, 0x5b to 13, 0x64 to 13, 0x65 to 13, 0x8 to 11, 0xc to 11, 0xd to 11, 0x12 to 12,
            0x13 to 12, 0x14 to 12, 0x15 to 12, 0x16 to 12, 0x17 to 12, 0x1c to 12, 0x1d to 12, 0x1e to 12,
            0x1f to 12,
        ),
    )

    private fun codes(vararg pairs: Pair<Int, Int>): Array<Code> =
        Array(pairs.size) { Code(pairs[it].first, pairs[it].second) }
}
