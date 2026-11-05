// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import app.openscanner.core.domain.pdf.PdfPasswords
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfPermissions
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

class ProtectViewModelTest {
    private val id = DocumentId("doc")
    private lateinit var tools: FakePdfToolApi

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        tools = FakePdfToolApi().apply {
            add(testDocument("doc", "Tax return"))
            inspectAnswer = { _, _ -> PdfOpenResult.Opened(testInfo(2)) }
        }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `nothing can be protected until a user password is typed and repeated`() {
        val model = ProtectViewModel(id, tools)
        assertThat(model.state.value.canProtect).isFalse()

        model.onAction(ProtectAction.SetUserPassword("secret"))
        assertThat(model.state.value.canProtect).isFalse()

        model.onAction(ProtectAction.SetConfirmation("secret"))
        assertThat(model.state.value.canProtect).isTrue()
    }

    @Test
    fun `a confirmation that differs keeps the file from being protected and says why`() {
        val model = ProtectViewModel(id, tools)
        model.onAction(ProtectAction.SetUserPassword("secret"))
        model.onAction(ProtectAction.SetConfirmation("secrat"))

        assertThat(model.state.value.problem).isEqualTo(PdfPasswords.REASON_MISMATCH)
        assertThat(model.state.value.canProtect).isFalse()
    }

    @Test
    fun `a password without its repeat is a rule not yet met, though the screen waits to show it`() {
        val model = ProtectViewModel(id, tools)
        model.onAction(ProtectAction.SetUserPassword("secret"))

        assertThat(model.state.value.problem).isEqualTo(PdfPasswords.REASON_MISMATCH)
        assertThat(model.state.value.confirmation).isEmpty()
        assertThat(model.state.value.canProtect).isFalse()
    }

    @Test
    fun `a password longer than the writer allows is refused`() {
        val model = ProtectViewModel(id, tools)
        val long = "x".repeat(PdfPasswords.MAX_BYTES + 1)
        model.onAction(ProtectAction.SetUserPassword(long))
        model.onAction(ProtectAction.SetConfirmation(long))

        assertThat(model.state.value.problem).isEqualTo(PdfPasswords.REASON_TOO_LONG)
        assertThat(model.state.value.canProtect).isFalse()
    }

    @Test
    fun `protecting passes both passwords and the permissions the person set`() {
        val model = ProtectViewModel(id, tools)
        model.onAction(ProtectAction.SetUserPassword("open"))
        model.onAction(ProtectAction.SetConfirmation("open"))
        model.onAction(ProtectAction.SetOwnerPassword("owner"))
        model.onAction(ProtectAction.SetPermission(PermissionSwitch.PRINT, allowed = false))
        model.onAction(ProtectAction.SetPermission(PermissionSwitch.COPY, allowed = false))

        model.onAction(ProtectAction.Protect)

        val call = tools.protectCalls.single()
        assertThat(call.userPassword).isEqualTo("open")
        assertThat(call.ownerPassword).isEqualTo("owner")
        assertThat(call.permissions.print).isFalse()
        assertThat(call.permissions.copy).isFalse()
        assertThat(call.permissions.modify).isTrue()
        assertThat(model.state.value.resultDocumentId).isEqualTo("protected")
    }

    @Test
    fun `an empty owner password is passed on, for the domain to default`() {
        val model = ProtectViewModel(id, tools)
        model.onAction(ProtectAction.SetUserPassword("open"))
        model.onAction(ProtectAction.SetConfirmation("open"))

        model.onAction(ProtectAction.Protect)

        assertThat(tools.protectCalls.single().ownerPassword).isEmpty()
    }

    @Test
    fun `the passwords leave the screen once the protected copy is written`() {
        val model = ProtectViewModel(id, tools)
        model.onAction(ProtectAction.SetUserPassword("open"))
        model.onAction(ProtectAction.SetConfirmation("open"))

        model.onAction(ProtectAction.Protect)

        assertThat(model.state.value.resultDocumentId).isEqualTo("protected")
        assertThat(model.state.value.userPassword).isEmpty()
        assertThat(model.state.value.confirmation).isEmpty()
    }

    @Test
    fun `protect does nothing while the rules are not met`() {
        val model = ProtectViewModel(id, tools)
        model.onAction(ProtectAction.SetUserPassword("open"))

        model.onAction(ProtectAction.Protect)

        assertThat(tools.protectCalls).isEmpty()
    }

    @Test
    fun `each permission switch changes only its own permission`() {
        val changed = ProtectViewModel.withSwitch(PdfPermissions.ALL, PermissionSwitch.ASSEMBLE, allowed = false)

        assertThat(changed.assemble).isFalse()
        assertThat(changed.copy(assemble = true)).isEqualTo(PdfPermissions.ALL)
    }

    @Test
    fun `every permission switch maps to the permission of the same name`() {
        for (switch in PermissionSwitch.entries) {
            val off = ProtectViewModel.withSwitch(PdfPermissions.ALL, switch, allowed = false)
            val on = ProtectViewModel.withSwitch(off, switch, allowed = true)
            assertThat(off).isNotEqualTo(PdfPermissions.ALL)
            assertThat(on).isEqualTo(PdfPermissions.ALL)
        }
    }

    @Test
    fun `a locked document opens with its password before it can be protected`() {
        tools.inspectAnswer = { _, password -> if (password == "pw") PdfOpenResult.Opened(testInfo(2)) else PdfOpenResult.PasswordRequired }
        val model = ProtectViewModel(id, tools)

        model.onAction(ProtectAction.Unlock("pw"))
        model.onAction(ProtectAction.SetUserPassword("new"))
        model.onAction(ProtectAction.SetConfirmation("new"))
        model.onAction(ProtectAction.Protect)

        assertThat(model.state.value.status).isEqualTo(OrganizeStatus.READY)
        assertThat(tools.protectCalls.single().password).isEqualTo("pw")
    }
}
