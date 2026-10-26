// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Which mode owns the header, and the progress a whole-document change reports (R.14d2). */
class ViewerModeTest {
    @Test
    fun reading_has_no_mode() {
        assertThat(modeOf(PdfViewerState())).isNull()
    }

    @Test
    fun annotate_and_fill_and_sign_are_modes_and_annotate_wins() {
        assertThat(modeOf(PdfViewerState(annotate = AnnotateUi(active = true)))).isEqualTo(ViewerMode.ANNOTATE)
        assertThat(modeOf(PdfViewerState(fill = FillSignUi(active = true)))).isEqualTo(ViewerMode.FILL_SIGN)
        assertThat(modeOf(PdfViewerState(annotate = AnnotateUi(active = true), fill = FillSignUi(active = true))))
            .isEqualTo(ViewerMode.ANNOTATE)
    }

    @Test
    fun work_reports_a_real_fraction() {
        assertThat(AnnotateWork(AnnotateWorkKind.REMOVING, done = 3, total = 12).fraction).isWithin(1e-6f).of(0.25f)
        assertThat(AnnotateWork(AnnotateWorkKind.IMPORTING, done = 0, total = 0).fraction).isEqualTo(0f)
        assertThat(AnnotateWork(AnnotateWorkKind.IMPORTING, done = 9, total = 4).fraction).isEqualTo(1f)
    }
}
