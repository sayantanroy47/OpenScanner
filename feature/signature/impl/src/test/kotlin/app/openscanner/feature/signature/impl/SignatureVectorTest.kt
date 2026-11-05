// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.impl

import app.openscanner.engine.signature.InkShapes
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SignatureVectorTest {
    private val pngSignature = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    /** A PNG of only its signature and its end chunk. The shapes do not read the picture's own data, so none is needed. */
    private val bare = pngSignature + byteArrayOf(0, 0, 0, 0) + "IEND".toByteArray() + byteArrayOf(0xAE.toByte(), 0x42, 0x60, 0x82.toByte())

    private val shapes = InkShapes(
        colour = 0x1B2A4A,
        polygons = listOf(
            floatArrayOf(0f, 0f, 1f, 0f, 0.5f, 1f),
            floatArrayOf(0.25f, 0.25f, 0.75f, 0.25f, 0.75f, 0.75f, 0.25f, 0.75f),
        ),
    )

    @Test
    fun shapes_written_into_a_picture_are_read_back_to_the_same_coordinates() {
        val read = SignatureVector.read(SignatureVector.embed(bare, shapes))!!
        assertThat(read.colour).isEqualTo(0x1B2A4A)
        assertThat(read.polygons).hasSize(2)
        for ((written, back) in shapes.polygons.zip(read.polygons)) {
            assertThat(back.size).isEqualTo(written.size)
            for (i in written.indices) {
                // A coordinate is kept to one part in 65535 of the box.
                assertThat(back[i]).isWithin(1f / 65535f).of(written[i])
            }
        }
    }

    @Test
    fun the_picture_still_ends_with_its_own_end_chunk() {
        val written = SignatureVector.embed(bare, shapes)
        val end = written.copyOfRange(written.size - 12, written.size)
        assertThat(end.contentEquals(bare.copyOfRange(bare.size - 12, bare.size))).isTrue()
    }

    @Test
    fun a_picture_without_the_chunk_has_no_shapes() {
        assertThat(SignatureVector.read(bare)).isNull()
        assertThat(SignatureVector.read(byteArrayOf(1, 2, 3))).isNull()
    }

    @Test
    fun embedding_into_something_that_is_not_a_picture_changes_nothing() {
        val notPicture = byteArrayOf(1, 2, 3)
        assertThat(SignatureVector.embed(notPicture, shapes).contentEquals(notPicture)).isTrue()
    }

    @Test
    fun a_damaged_chunk_is_not_read_so_the_picture_is_placed_as_a_picture() {
        val written = SignatureVector.embed(bare, shapes)
        // The chunk's last data byte sits just before its four checksum bytes and the twelve bytes of the end chunk.
        val at = written.size - 12 - 4 - 1
        val damaged = written.copyOf()
        damaged[at] = (damaged[at] + 1).toByte()
        assertThat(SignatureVector.read(damaged)).isNull()
    }
}
