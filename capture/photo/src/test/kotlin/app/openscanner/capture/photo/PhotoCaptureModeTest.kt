// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.photo

import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.SourceMode
import app.openscanner.core.testing.FakeCaptureContext
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

class PhotoCaptureModeTest {
    private val mode = PhotoCaptureMode()

    @Test
    fun the_prompts_walk_through_the_shots() {
        assertThat(mode.promptKey(0)).isEqualTo("photo_first")
        assertThat(mode.promptKey(1)).isEqualTo("photo_tilt")
        assertThat(mode.promptKey(2)).isEqualTo("photo_tilt")
        assertThat(mode.promptKey(3)).isEqualTo("photo_done")
    }

    @Test
    fun a_shot_is_typed_a_photo_and_keeps_its_colours() = runTest {
        val context = FakeCaptureContext(mode = SourceMode.PHOTO)

        mode.onCaptured(context, 0)

        assertThat(context.filters[context.lastPageId()]).isEqualTo(FilterIds.ORIGINAL)
        assertThat(context.docType).isEqualTo(DocumentType.PHOTO)
        assertThat(mode.toleratesGlare).isTrue()
    }

    @Test
    fun finishing_combines_the_shots_taken_in_this_session() = runTest {
        val context = FakeCaptureContext(mode = SourceMode.PHOTO, initialPages = 3)
        val shots = context.pageIds()

        mode.onSessionFinished(context)

        assertThat(context.fusions).containsExactly(shots)
        assertThat(context.pageCount).isEqualTo(1)
    }

    @Test
    fun pages_the_document_already_had_are_not_combined_with_the_new_shots() = runTest {
        val context = FakeCaptureContext(mode = SourceMode.PHOTO, initialPages = 4)
        val old = context.pageIds().first()
        context.baseline += old

        mode.onSessionFinished(context)

        assertThat(context.fusions.single()).doesNotContain(old)
        assertThat(context.fusions.single()).hasSize(3)
    }

    @Test
    fun one_shot_is_left_alone_and_a_failed_combination_keeps_the_shots() = runTest {
        val single = FakeCaptureContext(mode = SourceMode.PHOTO, initialPages = 1)
        mode.onSessionFinished(single)
        assertThat(single.fusions).isEmpty()

        val failing = FakeCaptureContext(mode = SourceMode.PHOTO, initialPages = 3).apply { canFuse = false }
        mode.onSessionFinished(failing)
        assertThat(failing.pageCount).isEqualTo(3)
    }

    @Test
    fun no_more_than_four_shots_are_combined() = runTest {
        val context = FakeCaptureContext(mode = SourceMode.PHOTO, initialPages = 6)

        mode.onSessionFinished(context)

        assertThat(context.fusions.single()).hasSize(PhotoCaptureMode.MAX_SHOTS)
    }
}
