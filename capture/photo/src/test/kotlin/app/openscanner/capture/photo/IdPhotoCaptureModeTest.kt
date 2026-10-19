// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.photo

import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.Quad
import app.openscanner.core.model.SourceMode
import app.openscanner.core.testing.FakeCaptureContext
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The ID photo mode (M1 1.20-02). */
class IdPhotoCaptureModeTest {
    private val mode = IdPhotoCaptureMode()

    @Test
    fun the_whole_picture_is_kept_with_its_colours_and_goes_to_the_maker() = runTest {
        val context = FakeCaptureContext(mode = SourceMode.ID_PHOTO)

        assertThat(mode.onCaptured(context, 0)).isTrue()

        val page = context.lastPageId()
        assertThat(context.crops[page]).isEqualTo(Quad.FULL)
        assertThat(context.filters[page]).isEqualTo(FilterIds.ORIGINAL)
        assertThat(context.docType).isEqualTo(DocumentType.PHOTO)
        assertThat(mode.opensIdPhotoMaker).isTrue()
        assertThat(mode.promptKey(0)).isEqualTo("idphoto")
    }

    @Test
    fun other_modes_go_to_review() {
        assertThat(PhotoCaptureMode().opensIdPhotoMaker).isFalse()
    }
}
