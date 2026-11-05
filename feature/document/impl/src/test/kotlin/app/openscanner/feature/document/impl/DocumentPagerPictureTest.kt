// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The large page shows the render only: the uncropped original is never the page (A8-009). */
class DocumentPagerPictureTest {
    private fun page(renderPath: String?) = Page(
        id = PageId("p1"),
        documentId = DocumentId("d1"),
        index = 0,
        originalPath = "/docs/d1/pages/p1/original.jpg",
        engineVersion = "CAPTURE_ONLY",
        renderPath = renderPath,
    )

    @Test
    fun `a page with no render has no picture, so the skeleton shows and not the original`() {
        assertThat(largePagePicture(page(renderPath = null))).isNull()
    }

    @Test
    fun `a page with a render shows the render`() {
        assertThat(largePagePicture(page(renderPath = "/docs/d1/pages/p1/render.jpg")))
            .isEqualTo("/docs/d1/pages/p1/render.jpg")
    }
}
