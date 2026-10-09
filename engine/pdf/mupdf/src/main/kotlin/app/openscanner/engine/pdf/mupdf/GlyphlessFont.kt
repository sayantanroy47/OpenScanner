// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * The font behind the invisible text layer (M1 1.11-03, FR-OCR-004).
 *
 * The layer is text drawn in render mode 3, which paints nothing, so what a viewer needs from the font is not shapes but
 * *identity*: every code must be a character, with a width, and extract as the right Unicode. This is a Type 0 font over a
 * TrueType program whose glyphs are all empty:
 *
 * - **codes are UTF-16 code units** (`Identity-H`, two bytes each), so any script the recogniser reads has a code - no
 *   per-script font to bundle, and a Japanese page is as selectable as a Latin one;
 * - **`CIDToGIDMap` sends every code to the one empty glyph**, so the font program is a few hundred bytes however many
 *   characters the page uses;
 * - **the `ToUnicode` map is the identity**, so text extracted from the PDF is exactly the text drawn.
 *
 * A character outside the Basic Multilingual Plane is two code units, and extracts as the pair, which joins to the one
 * character.
 */
internal object GlyphlessFont {
    /** The advance of every character, in thousandths of an em. The content stream scales runs to the word's width. */
    const val ADVANCE = 1000

    /** All 65,536 codes map to glyph 1, which is empty. */
    val cidToGid: ByteArray = ByteArray(2 * 65536).also { map ->
        for (code in 0 until 65536) map[2 * code + 1] = 1
    }

    val toUnicode: ByteArray = (
        "/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n" +
            "/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n" +
            "/CMapName /Adobe-Identity-UCS def\n/CMapType 2 def\n" +
            "1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n" +
            "1 beginbfrange\n<0000> <FFFF> <0000>\nendbfrange\n" +
            "endcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n"
    ).toByteArray(Charsets.US_ASCII)

    /**
     * The codes that advance nothing, as `first, last` pairs for the font's `/W` array.
     *
     * A combining mark sits on the letter before it, and the second half of a surrogate pair is the same character as the
     * first, so neither moves the pen. Readers already treat them so (pdf.js measures a word without its marks), and a
     * font that said otherwise would make the same word wider in one reader than in another.
     */
    val zeroWidthRanges: IntArray by lazy {
        val ranges = ArrayList<Int>()
        var start = -1
        for (code in 0..0x10000) {
            val zero = code < 0x10000 && advancesNothing(code)
            if (zero && start < 0) start = code
            if (!zero && start >= 0) {
                ranges += start
                ranges += code - 1
                start = -1
            }
        }
        ranges.toIntArray()
    }

    /** True for a code that does not advance the pen. */
    fun advancesNothing(code: Int): Boolean {
        if (code in 0xDC00..0xDFFF) return true
        val type = Character.getType(code)
        return type == Character.NON_SPACING_MARK.toInt() || type == Character.ENCLOSING_MARK.toInt()
    }

    /** A valid TrueType font with two empty glyphs: the missing-glyph one, and the one every code maps to. */
    val program: ByteArray by lazy { buildProgram() }

    private const val GLYPHS = 2
    private const val HEAD_ADJUSTMENT_OFFSET = 8

    private fun buildProgram(): ByteArray {
        // Table records are sorted by tag, which is how the map is already ordered (upper case sorts first).
        val tables = linkedMapOf(
            "OS/2" to os2(),
            "cmap" to cmap(),
            "glyf" to ByteArray(4),
            "head" to head(),
            "hhea" to hhea(),
            "hmtx" to hmtx(),
            "loca" to ByteArray(4 * (GLYPHS + 1)),
            "maxp" to maxp(),
            "name" to name(),
            "post" to post(),
        )
        val count = tables.size
        val directory = 12 + 16 * count
        var searchRange = 1
        var entrySelector = 0
        while (searchRange * 2 <= count) {
            searchRange *= 2
            entrySelector++
        }
        val header = ByteBuffer.allocate(directory)
        header.putInt(0x00010000)
        header.putShort(count.toShort())
        header.putShort((searchRange * 16).toShort())
        header.putShort(entrySelector.toShort())
        header.putShort((count * 16 - searchRange * 16).toShort())
        var offset = directory
        val padded = tables.mapValues { (_, data) -> data.copyOf((data.size + 3) / 4 * 4) }
        val offsets = HashMap<String, Int>()
        tables.forEach { (tag, data) ->
            offsets[tag] = offset
            header.put(tag.padEnd(4).toByteArray(Charsets.US_ASCII))
            header.putInt(checksum(padded.getValue(tag)))
            header.putInt(offset)
            header.putInt(data.size)
            offset += padded.getValue(tag).size
        }
        val out = ByteArrayOutputStream()
        out.write(header.array())
        padded.values.forEach { out.write(it) }
        val bytes = out.toByteArray()
        // The whole file's checksum is stored in the head table, computed with that field zero.
        val adjustment = 0xB1B0AFBA.toInt() - checksum(bytes)
        ByteBuffer.wrap(bytes).putInt(offsets.getValue("head") + HEAD_ADJUSTMENT_OFFSET, adjustment)
        return bytes
    }

    private fun checksum(data: ByteArray): Int {
        val buffer = ByteBuffer.wrap(data)
        var sum = 0
        while (buffer.remaining() >= 4) sum += buffer.int
        return sum
    }

    private fun head(): ByteArray = ByteBuffer.allocate(54).apply {
        putInt(0x00010000) // version
        putInt(0x00010000) // fontRevision
        putInt(0) // checkSumAdjustment, filled in once the file is laid out
        putInt(0x5F0F3CF5) // magic
        putShort(0) // flags
        putShort(1000) // unitsPerEm
        putLong(0) // created
        putLong(0) // modified
        putShort(0) // xMin
        putShort(0) // yMin
        putShort(1000) // xMax
        putShort(1000) // yMax
        putShort(0) // macStyle
        putShort(8) // lowestRecPPEM
        putShort(2) // fontDirectionHint
        putShort(1) // indexToLocFormat: long offsets
        putShort(0) // glyphDataFormat
    }.array()

    private fun hhea(): ByteArray = ByteBuffer.allocate(36).apply {
        putInt(0x00010000)
        putShort(1000) // ascender
        putShort(0) // descender
        putShort(0) // lineGap
        putShort(ADVANCE.toShort()) // advanceWidthMax
        putShort(0) // minLeftSideBearing
        putShort(0) // minRightSideBearing
        putShort(ADVANCE.toShort()) // xMaxExtent
        putShort(1) // caretSlopeRise
        putShort(0) // caretSlopeRun
        putShort(0) // caretOffset
        putLong(0) // four reserved shorts
        putShort(0) // metricDataFormat
        putShort(GLYPHS.toShort()) // numberOfHMetrics
    }.array()

    private fun hmtx(): ByteArray = ByteBuffer.allocate(4 * GLYPHS).apply {
        repeat(GLYPHS) {
            putShort(ADVANCE.toShort())
            putShort(0)
        }
    }.array()

    private fun maxp(): ByteArray = ByteBuffer.allocate(32).apply {
        putInt(0x00010000)
        putShort(GLYPHS.toShort())
        // maxPoints, maxContours, maxCompositePoints, maxCompositeContours, maxZones (2), maxTwilightPoints,
        // maxStorage, maxFunctionDefs, maxInstructionDefs, maxStackElements, maxSizeOfInstructions,
        // maxComponentElements, maxComponentDepth
        for (field in intArrayOf(0, 0, 0, 0, 2, 0, 0, 0, 0, 0, 0, 0, 0)) putShort(field.toShort())
    }.array()

    /** A format 4 `cmap` with only the terminating segment, so the table exists and maps nothing. */
    private fun cmap(): ByteArray {
        val subtable = ByteBuffer.allocate(24).apply {
            putShort(4) // format
            putShort(24) // length
            putShort(0) // language
            putShort(2) // segCountX2
            putShort(2) // searchRange
            putShort(0) // entrySelector
            putShort(0) // rangeShift
            putShort(0xFFFF.toShort()) // endCode
            putShort(0) // reservedPad
            putShort(0xFFFF.toShort()) // startCode
            putShort(1) // idDelta
            putShort(0) // idRangeOffset
        }.array()
        return ByteBuffer.allocate(12 + subtable.size).apply {
            putShort(0) // version
            putShort(1) // numTables
            putShort(3) // platformID: Windows
            putShort(1) // encodingID: Unicode BMP
            putInt(12) // offset
            put(subtable)
        }.array()
    }

    private fun name(): ByteArray {
        val text = "OpenScannerGlyphless".toByteArray(Charsets.UTF_16BE)
        return ByteBuffer.allocate(6 + 12 + text.size).apply {
            putShort(0) // format
            putShort(1) // count
            putShort(18) // stringOffset
            putShort(3) // platformID
            putShort(1) // encodingID
            putShort(0x0409) // languageID
            putShort(6) // nameID: the PostScript name
            putShort(text.size.toShort())
            putShort(0)
            put(text)
        }.array()
    }

    private fun os2(): ByteArray = ByteBuffer.allocate(86).apply {
        putShort(1) // version
        putShort(500) // xAvgCharWidth
        putShort(400) // usWeightClass
        putShort(5) // usWidthClass
        putShort(0) // fsType: installable embedding
        repeat(11) { putShort(0) } // the subscript, superscript and strikeout metrics, then sFamilyClass
        position(position() + 10) // panose
        position(position() + 16) // ulUnicodeRange1..4
        put("OSGL".toByteArray(Charsets.US_ASCII)) // achVendID
        putShort(0x40) // fsSelection: regular
        putShort(0) // usFirstCharIndex
        putShort(0xFFFF.toShort()) // usLastCharIndex
        putShort(1000) // sTypoAscender
        putShort(0) // sTypoDescender
        putShort(0) // sTypoLineGap
        putShort(1000) // usWinAscent
        putShort(0) // usWinDescent
        putInt(0) // ulCodePageRange1
        putInt(0) // ulCodePageRange2
    }.array()

    /** Format 3: no glyph names, which is what a font embedded in a PDF carries. */
    private fun post(): ByteArray = ByteBuffer.allocate(32).apply {
        putInt(0x00030000)
        putInt(0) // italicAngle
        putShort(-100) // underlinePosition
        putShort(50) // underlineThickness
    }.array()
}
