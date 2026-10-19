// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import java.io.ByteArrayOutputStream
import java.time.LocalDateTime
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** XML text and the declaration every part starts with. */
internal object Xml {
    const val DECLARATION = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"

    /** The declaration and doctype of an XHTML document, as EPUB's chapters and navigation document start. */
    const val DECLARATION_XHTML = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<!DOCTYPE html>\n"

    /**
     * Text as XML content or as an attribute value. The markup characters are escaped, and the characters XML 1.0 cannot hold at all
     * (most control characters, lone surrogates, U+FFFE and U+FFFF) are dropped rather than written as a file no reader opens.
     */
    fun text(value: String): String {
        val out = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val codePoint = value.codePointAt(i)
            i += Character.charCount(codePoint)
            if (!isXmlCodePoint(codePoint)) continue
            when (codePoint) {
                '&'.code -> out.append("&amp;")
                '<'.code -> out.append("&lt;")
                '>'.code -> out.append("&gt;")
                '"'.code -> out.append("&quot;")
                '\''.code -> out.append("&apos;")
                else -> out.appendCodePoint(codePoint)
            }
        }
        return out.toString()
    }

    /** The code points XML 1.0 allows. */
    fun isXmlCodePoint(cp: Int): Boolean =
        cp == 0x9 || cp == 0xA || cp == 0xD ||
            (cp in 0x20..0xD7FF) || (cp in 0xE000..0xFFFD) || (cp in 0x10000..0x10FFFF)
}

/**
 * A ZIP package written the way the XLSX writer writes one: entries in the order given, every timestamp the ZIP epoch (plus two
 * seconds, so the JDK writes no extra time field), so the same entries give the same bytes on any machine.
 *
 * An entry may be [Entry.stored]: not compressed. EPUB needs its `mimetype` entry stored and first.
 */
internal object OfficeZip {
    private val EPOCH: LocalDateTime = LocalDateTime.of(1980, 1, 1, 0, 0, 2)

    class Entry(val name: String, val bytes: ByteArray, val stored: Boolean = false)

    fun write(entries: List<Entry>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.setLevel(Deflater.DEFAULT_COMPRESSION)
            for (entry in entries) {
                val zipEntry = ZipEntry(entry.name)
                zipEntry.timeLocal = EPOCH
                if (entry.stored) {
                    val crc = CRC32()
                    crc.update(entry.bytes)
                    zipEntry.method = ZipEntry.STORED
                    zipEntry.size = entry.bytes.size.toLong()
                    zipEntry.compressedSize = entry.bytes.size.toLong()
                    zipEntry.crc = crc.value
                }
                zip.putNextEntry(zipEntry)
                zip.write(entry.bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    fun utf8(name: String, text: String): Entry = Entry(name, text.toByteArray(Charsets.UTF_8))
}

/**
 * A PNG file from raw pixels (M5 5.3): the figures a DOCX, PPTX or EPUB carries are cropped from the page render, and this writes
 * them without an image library, which Android does not have on the JVM the writers run on.
 *
 * Eight bits a channel, colour type 2 (RGB), no filter but "none" on every row, zlib-compressed. The alpha channel is dropped: a
 * page render is over white paper, so every pixel is opaque.
 */
object PngEncoder {
    private val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    /** A PNG of [width] by [height] pixels from [rgba], four bytes a pixel, rows from the top. */
    fun encodeRgba(width: Int, height: Int, rgba: ByteArray): ByteArray {
        require(width > 0 && height > 0) { "A picture has a size" }
        require(rgba.size.toLong() == width.toLong() * height * 4) { "${width}x$height needs ${width * height * 4} bytes" }
        val rowBytes = width * 3
        val raw = ByteArray((rowBytes + 1) * height)
        for (y in 0 until height) {
            val rowStart = y * (rowBytes + 1)
            raw[rowStart] = 0
            var o = rowStart + 1
            var i = y * width * 4
            for (x in 0 until width) {
                raw[o] = rgba[i]
                raw[o + 1] = rgba[i + 1]
                raw[o + 2] = rgba[i + 2]
                o += 3
                i += 4
            }
        }
        val out = ByteArrayOutputStream()
        out.write(SIGNATURE)
        val header = ByteArrayOutputStream()
        writeInt(header, width)
        writeInt(header, height)
        header.write(8) // bit depth
        header.write(2) // colour type: RGB
        header.write(0) // compression
        header.write(0) // filter method
        header.write(0) // no interlace
        chunk(out, "IHDR", header.toByteArray())
        chunk(out, "IDAT", deflate(raw))
        chunk(out, "IEND", ByteArray(0))
        return out.toByteArray()
    }

    private fun deflate(raw: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
        val out = ByteArrayOutputStream()
        try {
            deflater.setInput(raw)
            deflater.finish()
            val buffer = ByteArray(BUFFER)
            while (!deflater.finished()) {
                val n = deflater.deflate(buffer)
                out.write(buffer, 0, n)
            }
        } finally {
            deflater.end()
        }
        return out.toByteArray()
    }

    private fun chunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
        val name = type.toByteArray(Charsets.US_ASCII)
        writeInt(out, data.size)
        out.write(name)
        out.write(data)
        val crc = CRC32()
        crc.update(name)
        crc.update(data)
        writeInt(out, crc.value.toInt())
    }

    private fun writeInt(out: ByteArrayOutputStream, value: Int) {
        out.write(value ushr 24)
        out.write(value ushr 16)
        out.write(value ushr 8)
        out.write(value)
    }

    private const val BUFFER = 8192
}
