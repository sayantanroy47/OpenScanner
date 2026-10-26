// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.transfer.impl

import app.openscanner.core.navigation.DocumentAction
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** "Send to a computer" is offered on a document only when the policy allows Wi-Fi transfer, as the Tools hub's tool is. */
class TransferDocumentActionTest {
    private val bindings = object : TransferActionBindings {}

    @Test
    fun `the document action is offered when the policy allows transfer`() {
        assertThat(bindings.transferActions { true }).containsExactly(TransferDocumentAction)
    }

    @Test
    fun `the document action is hidden when the policy refuses transfer`() {
        assertThat(bindings.transferActions { false }).isEmpty()
    }

    @Test
    fun `a policy that fails is treated as refusing transfer, never as allowing it`() {
        assertThat(bindings.transferActions { error("managed configuration unreadable") }).isEmpty()
    }

    @Test
    fun `the document action keeps its own id, apart from the tool's`() {
        assertThat(TransferDocumentAction.id).isNotEqualTo(TransferTool().id)
        val action: DocumentAction = TransferDocumentAction
        assertThat(action.order).isEqualTo(70)
    }
}
