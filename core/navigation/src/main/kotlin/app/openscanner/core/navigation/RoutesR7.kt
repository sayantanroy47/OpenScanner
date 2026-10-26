// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/*
 * The automation routes (Milestone R, phase R.7, pick A2): one list of automations, one sentence-builder editor, one log, and the
 * "another app asks" trigger's own screens. The Tools stop and Settings › Library and naming link to [AutomationsRoute].
 */

/**
 * Every automation, each written as a sentence. With [documentIds] (chosen in the Library, or the document being shared), the
 * "I tap Run" automations offer to run on those documents.
 */
@Serializable
data class AutomationsRoute(val documentIds: List<String> = emptyList()) : NavKey

/**
 * The sentence builder: the automation [automationId], or a new one when it is null. A new one started with [runByHand] begins
 * as "When I tap Run".
 */
@Serializable
data class AutomationEditRoute(val automationId: String? = null, val runByHand: Boolean = false) : NavKey

/** The one log: what every automation changed (with Undo and the held matches) and every run that made copies. */
@Serializable
data object AutomationLogRoute : NavKey

/** The "another app asks" trigger: the switch, the apps told of events, the key, and the way to Advanced. */
@Serializable
data object AutomationOtherAppsRoute : NavKey

/** The "another app asks" trigger's Advanced page: the technical names, the output folder and the recognised-text choice. */
@Serializable
data object AutomationOtherAppsAdvancedRoute : NavKey
