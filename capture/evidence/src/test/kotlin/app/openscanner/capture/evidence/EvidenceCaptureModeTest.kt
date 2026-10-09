// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.evidence

import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.RecipeOpIds
import app.openscanner.core.model.SourceMode
import app.openscanner.core.testing.FakeCaptureContext
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

class EvidenceCaptureModeTest {
    private val mode = EvidenceCaptureMode()

    @Test
    fun a_captured_page_is_kept_as_taken_typed_as_evidence_and_noted_for_the_record() = runTest {
        val context = FakeCaptureContext(mode = SourceMode.EVIDENCE)

        mode.onCaptured(context, 0)

        assertThat(context.filters[context.lastPageId()]).isEqualTo(FilterIds.ORIGINAL)
        assertThat(context.docType).isEqualTo(DocumentType.EVIDENCE)
        assertThat(context.evidenceNotes).isEqualTo(1)
        assertThat(context.ops[context.lastPageId()]).isNull()
    }

    @Test
    fun when_a_stamp_is_wanted_the_page_gets_a_stamp_operation_with_the_hosts_text() = runTest {
        val context = FakeCaptureContext(mode = SourceMode.EVIDENCE).apply { evidenceStamp = "2026-10-09 09:41:07 UTC" }

        mode.onCaptured(context, 0)

        val op = context.ops.getValue(context.lastPageId()).single()
        assertThat(op.op).isEqualTo(RecipeOpIds.STAMP)
        assertThat(op.parameters["text"]).isEqualTo("2026-10-09 09:41:07 UTC")
    }

    @Test
    fun it_names_itself_by_its_source_mode_id_and_asks_for_the_scene_to_be_held_still() {
        assertThat(mode.id).isEqualTo(SourceMode.EVIDENCE.id)
        assertThat(mode.promptKey(0)).isEqualTo("evidence_hold")
    }
}
