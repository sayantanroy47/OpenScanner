// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.passport

import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.model.SourceMode
import app.openscanner.core.testing.FakeCaptureContext
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

class PassportCaptureModeTest {
    private val mode = PassportCaptureMode()

    @Test
    fun a_captured_data_page_is_typed_a_passport_and_keeps_its_shape_and_colour() = runTest {
        val context = FakeCaptureContext(mode = SourceMode.PASSPORT)

        mode.onCaptured(context, 0)

        assertThat(context.filters[context.lastPageId()]).isEqualTo(FilterIds.ID_CARD)
        assertThat(context.docType).isEqualTo(DocumentType.PASSPORT)
        assertThat(context.pageSize?.preset).isEqualTo(PaperPreset.AUTO)
    }

    @Test
    fun the_aspect_prior_is_the_booklet_data_page() {
        assertThat(mode.preferredAspectRatio!!).isWithin(1e-4f).of(125f / 88f)
        // An identity card of either size is inside the spread, so the same mode takes a TD1 or TD2 card.
        val prior = mode.preferredAspectRatio!!
        assertThat(prior * mode.aspectSpread).isAtLeast(1.58f)
        assertThat(prior / mode.aspectSpread).isAtMost(1.42f)
    }

    @Test
    fun glare_is_not_tolerated_because_it_falls_across_the_zone_and_auto_capture_stays_on() {
        assertThat(mode.toleratesGlare).isFalse()
        assertThat(mode.info.supportsAutoCapture).isTrue()
        assertThat(mode.id).isEqualTo(SourceMode.PASSPORT.id)
    }
}
