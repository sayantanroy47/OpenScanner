// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.formdesigner.impl

import app.openscanner.core.designsystem.component.A4_ASPECT
import app.openscanner.engine.pdf.viewer.PdfSize
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PageAspectTest {
    @Test
    fun `the page keeps the PDF's own shape`() {
        assertThat(pageAspectOf(PdfSize(612f, 792f))).isWithin(1e-4f).of(612f / 792f)
    }

    @Test
    fun `until the page size is known the desk shows an A4 page`() {
        assertThat(pageAspectOf(null)).isWithin(1e-6f).of(A4_ASPECT)
    }

    @Test
    fun `a page with no height falls back to A4 rather than dividing by zero`() {
        assertThat(pageAspectOf(PdfSize(595f, 0f))).isWithin(1e-6f).of(A4_ASPECT)
    }
}
