// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.passport

import app.openscanner.core.model.SourceMode
import app.openscanner.core.testing.FakeCaptureContext
import app.openscanner.engine.imaging.LumaImage
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Whether a shot shows the machine-readable zone (M1 1.14). */
class ZoneCheckTest {
    private val w = 800
    private val h = 560

    /** A drawn data page: short field lines at the top and, when [zoneLines] > 0, that many zone lines along the bottom. */
    private fun page(zoneLines: Int, glareOverZone: Boolean = false): LumaImage {
        val pixels = ByteArray(w * h) { PAPER }
        fun mark(x0: Int, y0: Int, width: Int, height: Int) {
            for (y in y0 until y0 + height) for (x in x0 until x0 + width) pixels[y * w + x] = INK
        }
        // Fields: a label and a value, each a dozen letters, well short of the page's width.
        for (line in 0 until 8) {
            val y = 60 + line * 36
            for (c in 0 until 12) mark(300 + c * 12, y, 7, 12)
        }
        // The zone: 44 characters a line, filled to the end, so a line has no gap.
        for (line in 0 until zoneLines) {
            val y = 430 + line * 30
            for (c in 0 until 44) mark(80 + c * 14, y, 8, 16)
        }
        if (glareOverZone) {
            // A reflection across the middle of the zone: a wide white band breaks both lines.
            for (y in 420 until h) for (x in 300 until 480) pixels[y * w + x] = WHITE
        }
        return LumaImage(w, h, pixels)
    }

    @Test
    fun two_zone_lines_are_seen() {
        assertThat(ZoneCheck.seen(page(zoneLines = 2))).isTrue()
        assertThat(ZoneCheck.seen(page(zoneLines = 3))).isTrue()
    }

    @Test
    fun a_shot_that_cut_the_zone_off_or_has_glare_across_it_is_not() {
        assertThat(ZoneCheck.seen(page(zoneLines = 0))).isFalse()
        assertThat(ZoneCheck.seen(page(zoneLines = 1))).isFalse()
        assertThat(ZoneCheck.seen(page(zoneLines = 2, glareOverZone = true))).isFalse()
        assertThat(ZoneCheck.seen(LumaImage(w, h, ByteArray(w * h) { PAPER }))).isFalse()
    }

    @Test
    fun ink_that_is_pure_black_is_still_read_as_ink() {
        // The darkest level of this picture is 0, the case the darkest-level search has to get right.
        val black = page(zoneLines = 2)
        val pixels = black.luminance.copyOf()
        for (i in pixels.indices) if (pixels[i] == INK) pixels[i] = 0
        assertThat(ZoneCheck.seen(LumaImage(w, h, pixels))).isTrue()
    }

    @Test
    fun the_mode_says_so_when_the_zone_is_missing_and_keeps_the_shot() = runTest {
        val mode = PassportCaptureMode()
        val missing = FakeCaptureContext(mode = SourceMode.PASSPORT).apply { luma = page(zoneLines = 0) }
        val whole = FakeCaptureContext(mode = SourceMode.PASSPORT).apply { luma = page(zoneLines = 2) }

        assertThat(mode.onCaptured(missing, 0)).isTrue()
        assertThat(mode.onCaptured(whole, 0)).isTrue()

        assertThat(missing.notes).containsExactly(PassportCaptureMode.NOTE_NO_ZONE)
        assertThat(whole.notes).isEmpty()
    }

    private companion object {
        const val PAPER: Byte = 0xE6.toByte()
        const val INK: Byte = 0x28
        const val WHITE: Byte = -1
    }
}
