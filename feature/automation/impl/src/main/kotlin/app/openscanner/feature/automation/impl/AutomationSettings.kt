// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.automation.impl

import kotlinx.serialization.Serializable

/**
 * What the person chose for automation, in Settings (M7 7.5, decision D10). Its file is `settings/automation.json`.
 *
 * The key is not here: it is a vault secret, so a settings file copied off the device carries nothing that opens the commands.
 */
@Serializable
data class AutomationSettings(
    /** The Automation switch. Off, every command from another app is ignored. */
    val enabled: Boolean = false,
    /** The packages that are told of events (a scan finished, its text read). Only packages the person ticked. */
    val eventPackages: List<String> = emptyList(),
    /** True when events and search results may carry recognised text. Off by default. */
    val includeText: Boolean = false,
    /** The tree the person chose for exports, as a document URI string, or null when exports are only sent back. */
    val outputFolder: String? = null,
) {
    /** These settings with [packageName] ticked or unticked, and nothing else changed. */
    fun withEventPackage(packageName: String, on: Boolean): AutomationSettings {
        val without = eventPackages.filter { it != packageName }
        return copy(eventPackages = if (on) without + packageName else without)
    }

    companion object {
        val Default = AutomationSettings()
    }
}

/** The automation apps OpenScanner knows by package name (M7 7.5). The settings list shows the ones that are installed. */
object KnownAutomationApps {
    const val TASKER = "net.dinglisch.android.taskerm"
    const val MACRODROID = "com.arlosoft.macrodroid"
    const val AUTOMATE = "com.llamalab.automate"

    /** Every known package, in the order the settings list shows them. */
    val packages: List<String> = listOf(TASKER, MACRODROID, AUTOMATE)
}
