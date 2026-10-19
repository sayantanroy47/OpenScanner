// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.receipt

import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.model.SourceMode
import app.openscanner.core.testing.FakeCaptureContext
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The Long mode (M1 1.18-02): overlapping pieces, joined when the person finishes. */
class LongCaptureModeTest {
    private val mode = LongCaptureMode()

    @Test
    fun the_prompts_say_where_to_start_and_how_to_go_on() {
        assertThat(mode.promptKey(0)).isEqualTo("long_first")
        assertThat(mode.promptKey(3)).isEqualTo("long_next")
        assertThat(mode.joinsPieces).isTrue()
        assertThat(mode.info.supportsAutoCapture).isFalse()
        assertThat(mode.id).isEqualTo(SourceMode.LONG.id)
    }

    @Test
    fun a_piece_is_read_as_a_receipt_and_keeps_its_own_shape() = runTest {
        val context = FakeCaptureContext(mode = SourceMode.LONG)

        mode.onCaptured(context, 0)

        assertThat(context.filters[context.lastPageId()]).isEqualTo(FilterIds.RECEIPT)
        assertThat(context.pageSize?.preset).isEqualTo(PaperPreset.AUTO)
    }

    @Test
    fun finishing_joins_this_sessions_pieces_and_leaves_a_lone_piece_alone() = runTest {
        val context = FakeCaptureContext(mode = SourceMode.LONG, initialPages = 3)
        val pieces = context.pageIds()

        mode.onSessionFinished(context)

        assertThat(context.stitches).containsExactly(pieces)
        assertThat(context.pageCount).isEqualTo(1)

        val single = FakeCaptureContext(mode = SourceMode.LONG, initialPages = 1)
        mode.onSessionFinished(single)
        assertThat(single.stitches).isEmpty()
    }

    @Test
    fun pieces_that_will_not_join_stay_as_pages() = runTest {
        val context = FakeCaptureContext(mode = SourceMode.LONG, initialPages = 3).apply { canStitch = false }

        mode.onSessionFinished(context)

        assertThat(context.pageCount).isEqualTo(3)
    }
}
