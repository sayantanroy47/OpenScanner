// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.nio.ByteBuffer

class LumaFramesTest {
    /** A 4 wide, 3 tall plane padded to a stride of 6, whose pixel at (x, y) is 10 * y + x. */
    private fun paddedPlane(): ByteBuffer {
        val stride = 6
        val data = ByteArray(stride * 3) { 99 }
        for (y in 0 until 3) for (x in 0 until 4) data[y * stride + x] = (10 * y + x).toByte()
        return ByteBuffer.wrap(data)
    }

    private fun copy(rotation: Int, crop: CropRect = CropRect(0, 0, 4, 3)) =
        LumaFrames.copyUpright(paddedPlane(), 4, 3, 6, 1, crop, rotation, LumaBuffer())

    private fun LumaImage.rows(): List<List<Int>> =
        (0 until height).map { y -> (0 until width).map { x -> this[x, y] } }

    @Test
    fun padding_is_dropped_and_rows_stay_in_order() {
        val frame = copy(0)
        assertThat(frame.width).isEqualTo(4)
        assertThat(frame.rows()).containsExactly(
            listOf(0, 1, 2, 3),
            listOf(10, 11, 12, 13),
            listOf(20, 21, 22, 23),
        ).inOrder()
    }

    @Test
    fun a_quarter_turn_clockwise_puts_the_left_column_on_top() {
        val frame = copy(90)
        assertThat(frame.width).isEqualTo(3)
        assertThat(frame.height).isEqualTo(4)
        assertThat(frame.rows()).containsExactly(
            listOf(20, 10, 0),
            listOf(21, 11, 1),
            listOf(22, 12, 2),
            listOf(23, 13, 3),
        ).inOrder()
    }

    @Test
    fun a_half_turn_reverses_both_axes() {
        assertThat(copy(180).rows().first()).containsExactly(23, 22, 21, 20).inOrder()
        assertThat(copy(180).rows().last()).containsExactly(3, 2, 1, 0).inOrder()
    }

    @Test
    fun three_quarters_turn_puts_the_right_column_on_top() {
        val frame = copy(270)
        assertThat(frame.rows().first()).containsExactly(3, 13, 23).inOrder()
        assertThat(frame.rows().last()).containsExactly(0, 10, 20).inOrder()
    }

    @Test
    fun the_crop_is_applied_before_the_turn() {
        val frame = copy(0, CropRect(1, 1, 3, 3))
        assertThat(frame.rows()).containsExactly(listOf(11, 12), listOf(21, 22)).inOrder()
        val turned = copy(90, CropRect(1, 1, 3, 3))
        assertThat(turned.rows()).containsExactly(listOf(21, 11), listOf(22, 12)).inOrder()
    }

    @Test
    fun a_pixel_stride_of_two_reads_every_other_byte() {
        val interleaved = ByteBuffer.wrap(byteArrayOf(1, 0, 2, 0, 3, 0, 4, 0))
        val frame = LumaFrames.copyUpright(interleaved, 4, 1, 8, 2, CropRect(0, 0, 4, 1), 0, LumaBuffer())
        assertThat(frame.rows()).containsExactly(listOf(1, 2, 3, 4))
    }

    @Test
    fun a_pool_runs_dry_and_refills_when_a_frame_is_released() {
        val pool = LumaPool(2)
        val a = pool.acquire()!!
        val b = pool.acquire()!!
        assertThat(pool.acquire()).isNull()
        val frame = LumaFrames.copyUpright(paddedPlane(), 4, 3, 6, 1, CropRect(0, 0, 4, 3), 0, a)
        pool.release(frame)
        assertThat(pool.acquire()).isSameInstanceAs(a)
        assertThat(b).isNotSameInstanceAs(a)
    }

    @Test(expected = IllegalArgumentException::class)
    fun a_crop_outside_the_plane_is_refused() {
        copy(0, CropRect(0, 0, 5, 3))
    }
}
