// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.PdfOpenResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

class UnlockViewModelTest {
    private val id = DocumentId("doc")
    private lateinit var tools: FakePdfToolApi

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        tools = FakePdfToolApi().apply { add(testDocument("doc", "Locked form")) }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `an encrypted document opens and offers to remove its restrictions`() {
        tools.inspectAnswer = { _, _ -> PdfOpenResult.Opened(testInfo(2, encrypted = true)) }

        val model = UnlockViewModel(id, tools)

        assertThat(model.state.value.status).isEqualTo(OrganizeStatus.READY)
        assertThat(model.state.value.encrypted).isTrue()
    }

    @Test
    fun `a document with no password says there is nothing to remove`() {
        tools.inspectAnswer = { _, _ -> PdfOpenResult.Opened(testInfo(2, encrypted = false)) }

        val model = UnlockViewModel(id, tools)

        assertThat(model.state.value.encrypted).isFalse()
    }

    @Test
    fun `removing the restrictions writes a copy with the password the file was opened with`() {
        tools.inspectAnswer = { _, password ->
            if (password == "pw") PdfOpenResult.Opened(testInfo(2, encrypted = true)) else PdfOpenResult.PasswordRequired
        }
        val model = UnlockViewModel(id, tools)
        model.onAction(UnlockAction.Unlock("pw"))

        model.onAction(UnlockAction.RemoveRestrictions)

        assertThat(tools.unlockCalls).containsExactly(id to "pw")
        assertThat(model.state.value.resultDocumentId).isEqualTo("unlocked")
    }

    @Test
    fun `a failed copy shows its reason and offers the action again`() {
        tools.unlockResult = OsResult.failure(OsError.Failed("pdf_write_failed"))
        tools.inspectAnswer = { _, _ -> PdfOpenResult.Opened(testInfo(2, encrypted = true)) }
        val model = UnlockViewModel(id, tools)

        model.onAction(UnlockAction.RemoveRestrictions)

        assertThat(model.state.value.errorKey).isEqualTo("pdf_write_failed")
        assertThat(model.state.value.resultDocumentId).isNull()
        assertThat(model.state.value.busy).isFalse()
    }

    @Test
    fun `removing restrictions before the file is open does nothing`() {
        tools.inspectAnswer = { _, _ -> PdfOpenResult.PasswordRequired }
        val model = UnlockViewModel(id, tools)

        model.onAction(UnlockAction.RemoveRestrictions)

        assertThat(tools.unlockCalls).isEmpty()
    }

    @Test
    fun `a wrong password keeps the file closed and says so`() {
        tools.inspectAnswer = { _, _ -> PdfOpenResult.WrongPassword }
        val model = UnlockViewModel(id, tools)

        assertThat(model.state.value.status).isEqualTo(OrganizeStatus.WRONG_PASSWORD)
        model.onAction(UnlockAction.RemoveRestrictions)
        assertThat(tools.unlockCalls).isEmpty()
    }

    @Test
    fun `a dismissed message clears the error`() {
        tools.unlockResult = OsResult.failure(OsError.Failed("pdf_write_failed"))
        tools.inspectAnswer = { _, _ -> PdfOpenResult.Opened(testInfo(2, encrypted = true)) }
        val model = UnlockViewModel(id, tools)
        model.onAction(UnlockAction.RemoveRestrictions)

        model.onAction(UnlockAction.DismissMessage)

        assertThat(model.state.value.errorKey).isNull()
    }
}
