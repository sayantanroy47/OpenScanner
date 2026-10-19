// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.table

import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.model.SourceMode
import app.openscanner.core.testing.FakeCaptureContext
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

class TableCaptureModeTest {
    private val mode = TableCaptureMode()

    @Test
    fun a_captured_table_keeps_its_lines_its_shape_and_is_typed_a_table() = runTest {
        val context = FakeCaptureContext(mode = SourceMode.TABLE)

        mode.onCaptured(context, 0)

        assertThat(context.filters[context.lastPageId()]).isEqualTo(FilterIds.MAGIC_COLOR)
        assertThat(context.docType).isEqualTo(DocumentType.TABLE)
        assertThat(context.pageSize?.preset).isEqualTo(PaperPreset.AUTO)
    }

    @Test
    fun it_asks_for_the_whole_table_flat_and_in_view() {
        assertThat(mode.promptKey(0)).isEqualTo("table_flat")
        assertThat(mode.id).isEqualTo(SourceMode.TABLE.id)
        assertThat(mode.info.supportsAutoCapture).isTrue()
    }
}
