// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.tiff

/**
 * Where a TIFF is written.
 *
 * Random access is needed for one thing only: each page's directory is written after its picture, and the directory before it
 * has to be pointed at the new one. [overwrite] changes bytes that were already written, and nothing else is ever rewritten.
 */
interface TiffSink {
    /** The offset the next [write] lands at, counted from the start of the file. */
    val position: Long

    /** Appends [bytes] at [position]. */
    fun write(bytes: ByteArray)

    /** Replaces bytes already written, starting at [at]. [at] + `bytes.size` must not pass [position]. */
    fun overwrite(at: Long, bytes: ByteArray)
}

/** A [TiffSink] held in memory, for tests and for pictures small enough to keep. */
class ByteArrayTiffSink : TiffSink {
    private var buffer = ByteArray(INITIAL_CAPACITY)
    private var size = 0

    override val position: Long get() = size.toLong()

    override fun write(bytes: ByteArray) {
        ensure(size + bytes.size)
        bytes.copyInto(buffer, size)
        size += bytes.size
    }

    override fun overwrite(at: Long, bytes: ByteArray) {
        require(at >= 0 && at + bytes.size <= size) { "cannot overwrite $at..${at + bytes.size} of $size bytes" }
        bytes.copyInto(buffer, at.toInt())
    }

    /** Everything written so far. */
    fun toByteArray(): ByteArray = buffer.copyOf(size)

    private fun ensure(capacity: Int) {
        if (capacity <= buffer.size) return
        var next = buffer.size * 2
        while (next < capacity) next *= 2
        buffer = buffer.copyOf(next)
    }

    private companion object {
        const val INITIAL_CAPACITY = 4096
    }
}
