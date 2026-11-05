// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PdfErrorTextTest {
    @Test
    fun `each reason a tool can report has its own message, not the generic one`() {
        val generic = errorTextRes("a reason no screen knows")

        listOf(
            "pdf_needs_copy",
            "pdf_copy_failed",
            "pdf_edit_failed",
            "pdf_restore_failed",
            "pdf_engine_unavailable",
            "export_format_unavailable",
            "export_pdf_document_format",
        ).forEach { reason ->
            assertThat(errorTextRes(reason)).isNotEqualTo(generic)
        }
    }
}
