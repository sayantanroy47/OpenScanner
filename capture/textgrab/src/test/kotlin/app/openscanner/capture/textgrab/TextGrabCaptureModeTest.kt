// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.textgrab

import app.openscanner.core.model.SourceMode
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TextGrabCaptureModeTest {
    private val mode = TextGrabCaptureMode()

    @Test
    fun it_keeps_nothing_and_does_not_fire_on_its_own() {
        assertThat(mode.createsDocument).isFalse()
        assertThat(mode.info.supportsAutoCapture).isFalse()
    }

    @Test
    fun it_reads_pictures_and_not_codes_and_its_id_is_the_source_modes() {
        assertThat(mode.readsBarcodes).isFalse()
        assertThat(mode.id).isEqualTo(SourceMode.TEXT_GRAB.id)
        assertThat(mode.pagesPerItem).isEqualTo(1)
    }

    @Test
    fun it_tells_the_person_to_point_at_the_text() {
        assertThat(mode.promptKey(0)).isEqualTo("textgrab_point")
    }
}
