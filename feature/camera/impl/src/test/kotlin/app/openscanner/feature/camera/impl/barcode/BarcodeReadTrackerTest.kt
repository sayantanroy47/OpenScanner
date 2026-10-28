// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.barcode

import app.openscanner.engine.barcode.BarcodeValue
import app.openscanner.engine.barcode.Symbology
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** A code is read once, when it has really been in front of the camera (M1 1.7-08). */
class BarcodeReadTrackerTest {
    private var now = 0L
    private val tracker = BarcodeReadTracker(nowMillis = { now })

    private fun code(text: String, symbology: Symbology = Symbology.QR_CODE) =
        BarcodeValue(text, text.toByteArray(), symbology, FloatArray(8))

    private fun frame(vararg codes: BarcodeValue): BarcodeValue? {
        now += 80
        return tracker.onFrame(codes.toList())
    }

    @Test
    fun a_single_glimpse_is_not_a_read() {
        assertThat(frame(code("a"))).isNull()
        assertThat(frame()).isNull()
        assertThat(frame(code("a"))).isNull()
    }

    @Test
    fun the_second_frame_in_a_row_confirms_it() {
        frame(code("a"))

        assertThat(frame(code("a"))?.text).isEqualTo("a")
    }

    @Test
    fun a_code_is_reported_once_while_it_stays_in_view() {
        frame(code("a"))
        assertThat(frame(code("a"))).isNotNull()

        repeat(20) { assertThat(frame(code("a"))).isNull() }
    }

    @Test
    fun a_code_that_leaves_and_returns_straight_away_is_still_the_same_read() {
        frame(code("a"))
        frame(code("a"))
        frame()
        frame(code("a"))

        assertThat(frame(code("a"))).isNull()
    }

    @Test
    fun a_code_that_returns_after_being_forgotten_is_read_again() {
        frame(code("a"))
        frame(code("a"))
        now += BarcodeReadTracker.DEFAULT_FORGET_MILLIS + 1
        frame(code("a"))

        assertThat(frame(code("a"))?.text).isEqualTo("a")
    }

    @Test
    fun after_the_sheet_is_closed_the_same_code_in_view_is_read_again() {
        frame(code("a"))
        assertThat(frame(code("a"))).isNotNull()
        tracker.dismissed()

        // A moment to move the phone away: the code still in view does not reopen the sheet at once.
        assertThat(frame(code("a"))).isNull()
        assertThat(frame(code("a"))).isNull()
        now += BarcodeReadTracker.DEFAULT_REARM_MILLIS
        frame(code("a"))
        assertThat(frame(code("a"))?.text).isEqualTo("a")
    }

    @Test
    fun the_same_text_as_a_different_symbology_is_a_different_code() {
        frame(code("123456789012", Symbology.EAN_13))
        frame(code("123456789012", Symbology.EAN_13))

        frame(code("123456789012", Symbology.QR_CODE))
        assertThat(frame(code("123456789012", Symbology.QR_CODE))).isNotNull()
    }

    @Test
    fun a_flickering_code_never_confirms() {
        repeat(10) {
            assertThat(frame(code("a"))).isNull()
            assertThat(frame()).isNull()
        }
    }

    @Test
    fun two_codes_in_view_are_reported_one_after_the_other() {
        frame(code("a"), code("b"))
        val first = frame(code("a"), code("b"))
        val second = frame(code("a"), code("b"))

        assertThat(first?.text).isEqualTo("a")
        assertThat(second?.text).isEqualTo("b")
        assertThat(frame(code("a"), code("b"))).isNull()
    }

    @Test
    fun the_same_code_twice_in_one_frame_is_one_sighting() {
        assertThat(frame(code("a"), code("a"))).isNull()

        assertThat(frame(code("a"))?.text).isEqualTo("a")
    }

    @Test
    fun a_reset_forgets_what_was_read() {
        frame(code("a"))
        frame(code("a"))
        tracker.reset()

        frame(code("a"))
        assertThat(frame(code("a"))).isNotNull()
    }
}
