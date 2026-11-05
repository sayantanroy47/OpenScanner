// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import app.openscanner.core.model.DocumentId
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PdfLibraryTest {
    @Test
    fun `every PDF and every scan is offered`() {
        val offered = pickableDocuments(listOf(testDocument("p", "Report"), testScan("s", "Receipt")))

        assertThat(offered.map { it.id.value }).containsExactly("p", "s").inOrder()
    }

    @Test
    fun `a PDF copy is not offered while its scan is in the library, since the scan stands for it`() {
        val copy = testDocument("c", "Receipt (PDF)").copy(pdfCopyOf = DocumentId("s"))

        val offered = pickableDocuments(listOf(testScan("s", "Receipt"), copy))

        assertThat(offered.map { it.id.value }).containsExactly("s")
    }

    @Test
    fun `a copy whose scan has gone is offered as a PDF of its own`() {
        val copy = testDocument("c", "Receipt (PDF)").copy(pdfCopyOf = DocumentId("gone"))

        val offered = pickableDocuments(listOf(copy))

        assertThat(offered.map { it.id.value }).containsExactly("c")
    }

    @Test
    fun `an empty library offers nothing`() {
        assertThat(pickableDocuments(emptyList())).isEmpty()
    }
}
