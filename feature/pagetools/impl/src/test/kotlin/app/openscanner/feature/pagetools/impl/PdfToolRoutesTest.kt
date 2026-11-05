// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import app.openscanner.core.domain.pdf.PdfToolActions
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.engine.pdf.PdfOpenResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

class PdfToolRoutesTest {
    private val id = DocumentId("doc")

    @Test
    fun `a document that is not in the library cannot be opened for a tool`() = runTest {
        val tools = FakePdfToolApi()

        assertThat(tools.openForTool(id, password = null)).isEqualTo(OpenState.Failed(PdfToolActions.REASON_MISSING))
    }

    @Test
    fun `a scan is asked for its PDF copy, not reported as a missing file`() = runTest {
        val tools = FakePdfToolApi().apply {
            add(testDocument("doc", "Receipt").copy(kind = DocumentKind.SCAN))
        }

        assertThat(tools.openForTool(id, password = null)).isEqualTo(OpenState.Failed(PdfToolActions.REASON_NEEDS_COPY))
    }

    @Test
    fun `an opened file carries the title and the password it was opened with`() = runTest {
        val tools = FakePdfToolApi().apply {
            add(testDocument("doc", "Invoice"))
            inspectAnswer = { _, _ -> PdfOpenResult.Opened(testInfo(3)) }
        }

        val state = tools.openForTool(id, password = "pw") as OpenState.Ready

        assertThat(state.opened.title).isEqualTo("Invoice")
        assertThat(state.opened.info.pageCount).isEqualTo(3)
        assertThat(state.opened.password).isEqualTo("pw")
    }

    @Test
    fun `an encrypted file that needs a password maps to password required`() = runTest {
        val tools = FakePdfToolApi().apply {
            add(testDocument("doc"))
            inspectAnswer = { _, _ -> PdfOpenResult.PasswordRequired }
        }

        assertThat(tools.openForTool(id, password = null)).isEqualTo(OpenState.PasswordRequired)
    }

    @Test
    fun `a password that does not open the file maps to wrong password`() = runTest {
        val tools = FakePdfToolApi().apply {
            add(testDocument("doc"))
            inspectAnswer = { _, _ -> PdfOpenResult.WrongPassword }
        }

        assertThat(tools.openForTool(id, password = "x")).isEqualTo(OpenState.WrongPassword)
    }

    @Test
    fun `a file that cannot be read keeps the reason the editor gave`() = runTest {
        val tools = FakePdfToolApi().apply {
            add(testDocument("doc"))
            inspectAnswer = { _, _ -> PdfOpenResult.Unreadable("pdf_unreadable") }
        }

        assertThat(tools.openForTool(id, password = null)).isEqualTo(OpenState.Failed("pdf_unreadable"))
    }

    @Test
    fun `the document id travels in the creation extras under its own key`() {
        val extras = id.asPdfExtras()

        assertThat(extras[PDF_DOCUMENT_ID]).isEqualTo(id)
    }
}
