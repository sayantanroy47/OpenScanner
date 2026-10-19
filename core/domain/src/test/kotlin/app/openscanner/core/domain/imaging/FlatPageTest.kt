// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.imaging

import app.openscanner.engine.imaging.LumaImage
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** M1 1.12-06: a picture that is already a page is imported as it is. */
class FlatPageTest {
    private fun picture(w: Int, h: Int, at: (Int, Int) -> Int) =
        LumaImage(w, h, ByteArray(w * h) { i -> at(i % w, i / w).toByte() })

    @Test
    fun a_scan_with_white_margins_and_text_inside_fills_its_frame() {
        val scan = picture(200, 280) { x, y -> if (x in 40..160 && y % 20 < 3 && y in 40..240) 20 else 250 }
        assertThat(FlatPage.fillsFrame(scan)).isTrue()
    }

    @Test
    fun a_page_photographed_on_a_desk_does_not() {
        val photo = picture(200, 280) { x, y -> if (x in 30..170 && y in 30..250) 240 else 90 }
        assertThat(FlatPage.fillsFrame(photo)).isFalse()
    }

    @Test
    fun a_page_with_a_shadow_along_one_edge_does_not() {
        val shadow = picture(200, 280) { x, _ -> if (x < 8) 60 else 245 }
        assertThat(FlatPage.fillsFrame(shadow)).isFalse()
    }
}
