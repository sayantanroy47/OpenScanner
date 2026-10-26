// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/*
 * The Settings routes of Milestone R (R.13, pick S2): the five rooms, the search across every setting, and the Sheets and labels
 * screen that the Scanning room links to. The old section route (`SettingsSectionRoute`, in Routes.kt) stays for saved stacks.
 */

/**
 * One of the five rooms of Settings (D13): its page, opened from a tile, a search result or Find. [groupId] is the room's name
 * (`SettingsGroup.name`). With [highlightEntryId] the page scrolls to the row and marks it for a moment.
 */
@Serializable
data class SettingsGroupRoute(val groupId: String, val highlightEntryId: String? = null) : NavKey

/** Search across every setting by its name or a synonym. [query] is what was typed, so Back returns to it. */
@Serializable
data class SettingsSearchRoute(val query: String = "") : NavKey

/** Sheets and labels (R.13): the separator sheet and the numbered labels, printed from one screen. Linked from the Scanning room. */
@Serializable
data object SheetsAndLabelsRoute : NavKey

/**
 * One room's Advanced page (R.13b, W2): the expert rows of [groupId] (`SettingsGroup.name`), behind the room's one Advanced row. With
 * [highlightEntryId] the page scrolls to the row and marks it, as the room page does.
 */
@Serializable
data class SettingsAdvancedRoute(val groupId: String, val highlightEntryId: String? = null) : NavKey

/**
 * The Network page (R.13b): every consent that lets OpenScanner use the network, each owned by the module it belongs to and composed
 * here, and [highlightEntryId] lights the row a search result named. The old places in Sending and Scanning show one read-only line and open this page.
 */
@Serializable
data class SettingsNetworkRoute(val highlightEntryId: String? = null) : NavKey
