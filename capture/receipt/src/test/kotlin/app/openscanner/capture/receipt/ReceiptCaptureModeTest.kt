// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.receipt

import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.model.SourceMode
import app.openscanner.core.testing.FakeCaptureContext
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

class ReceiptCaptureModeTest {
    private val mode = ReceiptCaptureMode()

    @Test
    fun a_captured_receipt_gets_its_filter_type_and_keeps_its_own_shape() = runTest {
        val context = FakeCaptureContext(mode = SourceMode.RECEIPT)

        mode.onCaptured(context, 0)

        assertThat(context.filters[context.lastPageId()]).isEqualTo(FilterIds.RECEIPT)
        assertThat(context.docType).isEqualTo(DocumentType.RECEIPT)
        assertThat(context.pageSize?.preset).isEqualTo(PaperPreset.AUTO)
    }

    @Test
    fun the_aspect_prior_accepts_a_card_slip_and_a_till_roll() {
        val prior = mode.preferredAspectRatio!!
        val spread = mode.aspectSpread
        // 1:1.5 to 1:6, the range of a receipt.
        assertThat(prior / spread).isAtMost(1.5f)
        assertThat(prior * spread).isAtLeast(6f)
    }

    @Test
    fun it_keeps_auto_capture_on_and_says_to_keep_the_whole_receipt_in_view() {
        assertThat(mode.info.supportsAutoCapture).isTrue()
        assertThat(mode.promptKey(0)).isEqualTo("receipt_whole")
    }

    @Test
    fun its_id_matches_the_source_mode() {
        assertThat(mode.id).isEqualTo(SourceMode.RECEIPT.id)
    }
}
