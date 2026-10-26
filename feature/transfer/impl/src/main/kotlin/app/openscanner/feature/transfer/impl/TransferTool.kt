// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.transfer.impl

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.navigation.ToolDescriptor
import app.openscanner.core.navigation.ToolGroup
import app.openscanner.core.navigation.TransferRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.ElementsIntoSet
import dev.zacsweers.metro.Provides

/**
 * "Send to a computer" in the Tools hub (FR-SND-016). It works on documents the person picks on its own screen, several at once,
 * so it does not ask the hub for one first.
 */
class TransferTool : ToolDescriptor {
    override val id: String = "transfer.computer"
    override val group: ToolGroup = ToolGroup.SHARE
    override val titleRes: Int = R.string.os_feature_transfer_impl_tool_title
    override val subtitleRes: Int = R.string.os_feature_transfer_impl_tool_subtitle
    override val icon: ImageVector = OsIcons.Computer
    override val order: Int = 70
    override val needsDocument: Boolean = false

    override fun routeFor(documentId: String?): NavKey = TransferRoute()
}

/**
 * The tool is contributed only when [TransferPolicy] allows it, so a device whose organisation turned Wi-Fi transfer off, or the
 * offline build, never lists it (ROADMAP §2.1: a tool that cannot work is hidden, not shown dead). [ToolDescriptor] has no
 * visibility of its own, so the choice is made where the hub's set is assembled: this contributes an empty set or a set of one.
 */
@ContributesTo(AppScope::class)
interface TransferToolBindings {
    @Provides
    @ElementsIntoSet
    fun transferTools(policy: TransferPolicy): Set<ToolDescriptor> =
        if (runCatching { policy.allowed() }.getOrDefault(false)) setOf(TransferTool()) else emptySet()
}
