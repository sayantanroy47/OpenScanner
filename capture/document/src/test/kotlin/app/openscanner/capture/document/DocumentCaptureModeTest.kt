// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.document

import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.SourceMode
import app.openscanner.core.testing.FakeCaptureContext
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

class DocumentCaptureModeTest {
    private val mode = DocumentCaptureMode()

    @Test
    fun the_default_mode_chooses_the_filter_per_page_and_accepts_every_capture() = runTest {
        assertThat(mode.info.defaultFilterId).isEqualTo(FilterIds.AUTO)
        assertThat(mode.onCaptured(FakeCaptureContext(), 0)).isTrue()
    }

    @Test
    fun it_has_no_shape_prior_and_asks_for_one_page_per_item() {
        assertThat(mode.preferredAspectRatio).isNull()
        assertThat(mode.pagesPerItem).isEqualTo(1)
        assertThat(mode.info.supportsAutoCapture).isTrue()
    }

    @Test
    fun its_id_matches_the_source_mode() {
        assertThat(mode.id).isEqualTo(SourceMode.DOCUMENT.id)
    }
}
