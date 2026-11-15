// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.search.impl

import app.openscanner.core.data.document.pdfPageIndexId
import app.openscanner.core.model.DocumentId
import app.openscanner.core.navigation.PageViewerRoute
import app.openscanner.core.navigation.ViewerRoute
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** A search hit opens on the page it is on (DT2-024): page 1 of a PDF is index 0, which the viewer must be told, not left to guess. */
class HitRouteTest {
    private val pdf = DocumentId("doc-pdf")

    @Test
    fun a_pdf_hit_on_page_one_opens_the_viewer_on_page_zero_with_the_words() {
        val route = hitRoute(pdf.value, pdfPageIndexId(pdf, 0), "Cider")

        // Not null: a null page means "where the viewer would", which opened page 2 of a two-page PDF.
        assertThat(route).isEqualTo(ViewerRoute(pdf.value, page = 0, query = "Cider"))
    }

    @Test
    fun a_pdf_hit_on_a_later_page_opens_on_that_page() {
        val route = hitRoute(pdf.value, pdfPageIndexId(pdf, 1), "Cider")

        assertThat(route).isEqualTo(ViewerRoute(pdf.value, page = 1, query = "Cider"))
    }

    @Test
    fun a_scan_hit_opens_the_page_viewer_on_its_page() {
        val route = hitRoute("doc-scan", "page-7", "Cider")

        assertThat(route).isEqualTo(PageViewerRoute("doc-scan", "page-7", "Cider"))
    }
}
