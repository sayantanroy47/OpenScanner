// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.impl

import app.openscanner.engine.signature.InkShapes
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import kotlin.math.roundToInt

/**
 * The strokes of a drawn signature, kept inside its sealed PNG as filled shapes (A12a-011), so that a signature placed in a PDF is written
 * as vector paths and stays sharp at any zoom.
 *
 * The shapes travel in a private PNG chunk written just before the picture's end. A PNG reader skips a chunk it does not know, so the
 * picture still reads, draws and recolours as before. A picture from before this, and a typed or photographed signature, carries no chunk
 * and is placed as a picture. The chunk holds each coordinate to one part in 65535 of the box, and the whole is deflated.
 */
object SignatureVector {
    /**
     * The chunk's type. Its first letter is lower case (ancillary: a reader may skip it), the second lower case (private), the third upper
     * case (the reserved bit is clear, as PNG requires) and the fourth lower case (safe to copy through an edit).
     */
    private const val CHUNK_TYPE = "osSi"
    private const val END_TYPE = "IEND"
    private const val FORMAT = 1
    private const val MAX_SHAPES = 200_000
    private const val MAX_POINTS = 10_000
    private const val MAX_TOTAL_POINTS = 2_000_000
    private const val COORDINATE_STEPS = 65535f
    private const val PNG_SIGNATURE_SIZE = 8
    private const val CHUNK_OVERHEAD = 12
    private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    /** The PNG with [shapes] written in just before its end chunk. [png] is returned unchanged when it is not a PNG. */
    fun embed(png: ByteArray, shapes: InkShapes): ByteArray {
        val end = endChunkAt(png) ?: return png
        val type = CHUNK_TYPE.toByteArray(Charsets.US_ASCII)
        val payload = encode(shapes)
        val crc = CRC32().apply {
            update(type)
            update(payload)
        }.value
        val chunk = ByteArrayOutputStream(payload.size + CHUNK_OVERHEAD)
        DataOutputStream(chunk).use { data ->
            data.writeInt(payload.size)
            data.write(type)
            data.write(payload)
            data.writeInt(crc.toInt())
        }
        return png.copyOfRange(0, end) + chunk.toByteArray() + png.copyOfRange(end, png.size)
    }

    /** The shapes a PNG carries, or null when it carries none, or the chunk is damaged (the picture is then placed as a picture). */
    fun read(png: ByteArray): InkShapes? {
        if (!hasSignature(png)) return null
        var at = PNG_SIGNATURE_SIZE
        while (at <= png.size - CHUNK_OVERHEAD) {
            val length = readInt(png, at)
            if (length < 0 || length > png.size - at - CHUNK_OVERHEAD) return null
            val type = String(png, at + 4, 4, Charsets.US_ASCII)
            if (type == END_TYPE) return null
            if (type == CHUNK_TYPE) return chunkShapes(png, at, length)
            at += CHUNK_OVERHEAD + length
        }
        return null
    }

    /** The shapes in the chunk at [at], after its checksum is confirmed; null when the checksum or the data is wrong. */
    private fun chunkShapes(png: ByteArray, at: Int, length: Int): InkShapes? {
        val type = CHUNK_TYPE.toByteArray(Charsets.US_ASCII)
        val payload = png.copyOfRange(at + 8, at + 8 + length)
        val crc = CRC32().apply {
            update(type)
            update(payload)
        }.value
        val stored = readInt(png, at + 8 + length).toLong() and 0xFFFFFFFFL
        if (stored != crc) return null
        return try {
            decode(payload)
        } catch (malformed: IOException) {
            null
        } catch (malformed: IllegalArgumentException) {
            null
        }
    }

    private fun encode(shapes: InkShapes): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(DeflaterOutputStream(out)).use { data ->
            data.writeByte(FORMAT)
            data.writeInt(shapes.colour)
            data.writeInt(shapes.polygons.size)
            for (polygon in shapes.polygons) {
                data.writeInt(polygon.size / 2)
                for (value in polygon) {
                    data.writeShort((value.coerceIn(0f, 1f) * COORDINATE_STEPS).roundToInt())
                }
            }
        }
        return out.toByteArray()
    }

    /** Reads the shapes back. Throws [IOException] or [IllegalArgumentException] for data that is not a chunk this code wrote. */
    private fun decode(payload: ByteArray): InkShapes {
        DataInputStream(InflaterInputStream(payload.inputStream())).use { data ->
            val format = data.readUnsignedByte()
            if (format != FORMAT) throw IOException("A shape chunk of format $format is not read")
            val colour = data.readInt()
            val count = data.readInt()
            if (count !in 0..MAX_SHAPES) throw IOException("A shape count of $count is not plausible")
            var total = 0
            val polygons = List(count) {
                val points = data.readInt()
                if (points !in 3..MAX_POINTS) throw IOException("A shape of $points points is not plausible")
                total += points
                if (total > MAX_TOTAL_POINTS) throw IOException("The shapes hold too many points")
                FloatArray(points * 2) { data.readUnsignedShort() / COORDINATE_STEPS }
            }
            return InkShapes(colour = colour, polygons = polygons)
        }
    }

    /** The offset of the PNG's end chunk, or null when [png] is not a PNG whose chunks run to it. */
    private fun endChunkAt(png: ByteArray): Int? {
        if (!hasSignature(png)) return null
        var at = PNG_SIGNATURE_SIZE
        while (at <= png.size - CHUNK_OVERHEAD) {
            val length = readInt(png, at)
            if (length < 0 || length > png.size - at - CHUNK_OVERHEAD) return null
            if (String(png, at + 4, 4, Charsets.US_ASCII) == END_TYPE) return at
            at += CHUNK_OVERHEAD + length
        }
        return null
    }

    private fun hasSignature(png: ByteArray): Boolean =
        png.size >= PNG_SIGNATURE_SIZE && PNG_SIGNATURE.indices.all { png[it] == PNG_SIGNATURE[it] }

    /** A big-endian four-byte integer at [at]. */
    private fun readInt(bytes: ByteArray, at: Int): Int =
        ((bytes[at].toInt() and 0xFF) shl 24) or
            ((bytes[at + 1].toInt() and 0xFF) shl 16) or
            ((bytes[at + 2].toInt() and 0xFF) shl 8) or
            (bytes[at + 3].toInt() and 0xFF)
}
