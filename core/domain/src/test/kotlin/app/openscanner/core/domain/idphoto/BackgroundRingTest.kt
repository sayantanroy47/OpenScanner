// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.idphoto

import app.openscanner.engine.imaging.PixelImage
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.abs

/** A12c-313: the pixel just outside the subject takes the subject's colour in the blend, not the old wall's. */
class BackgroundRingTest {
    @Test
    fun the_old_wall_colour_is_not_left_as_a_ring_around_the_subject() {
        // A grey wall (200) behind a dark grey block (60). On a 600 px picture the feather is 2 px, the case that left the ring.
        val width = 600
        val height = 800
        val rgb = ByteArray(width * height * PixelImage.CHANNELS)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val level = if (x in 200 until 400 && y in 200 until 700) 60 else 200
                val at = (y * width + x) * PixelImage.CHANNELS
                rgb[at] = level.toByte()
                rgb[at + 1] = level.toByte()
                rgb[at + 2] = level.toByte()
            }
        }

        val result = BackgroundReplacer.replace(PixelImage(width, height, rgb), 0x0000FF)

        val out = (result as BackgroundReplacer.Result.Replaced).image
        // One pixel outside the subject: a fifth of the subject's grey and four fifths of the new blue.
        assertThat(abs(out.red(199, 400) - 12)).isAtMost(2)
        assertThat(abs(out.green(199, 400) - 12)).isAtMost(2)
        assertThat(abs(out.blue(199, 400) - 216)).isAtMost(2)
        // Well away from the subject, the wall is the new background.
        assertThat(out.red(5, 5)).isEqualTo(0)
        assertThat(out.blue(5, 5)).isEqualTo(255)
    }
}
