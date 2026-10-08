// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.whiteboard

import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.SourceMode
import app.openscanner.core.testing.FakeCaptureContext
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

class WhiteboardCaptureModeTest {
    private val mode = WhiteboardCaptureMode()

    @Test
    fun a_captured_board_gets_the_whiteboard_filter_and_type() = runTest {
        val context = FakeCaptureContext(mode = SourceMode.WHITEBOARD)

        mode.onCaptured(context, 0)

        assertThat(context.filters[context.lastPageId()]).isEqualTo(FilterIds.WHITEBOARD)
        assertThat(context.docType).isEqualTo(DocumentType.WHITEBOARD)
    }

    @Test
    fun it_tolerates_the_glare_of_a_glossy_board_and_expects_a_wide_page() {
        assertThat(mode.toleratesGlare).isTrue()
        assertThat(mode.preferredAspectRatio).isGreaterThan(1f)
        assertThat(mode.aspectSpread).isGreaterThan(1.5f)
    }

    @Test
    fun its_id_matches_the_source_mode() {
        assertThat(mode.id).isEqualTo(SourceMode.WHITEBOARD.id)
    }
}
