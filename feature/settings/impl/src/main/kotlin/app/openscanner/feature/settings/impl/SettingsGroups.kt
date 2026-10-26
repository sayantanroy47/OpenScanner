// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.annotation.StringRes
import app.openscanner.core.ui.SettingsGroup
import app.openscanner.core.ui.SettingsSection

/*
 * The five rooms of Settings (Milestone R, R.13, pick S2): their names, their order and the lines the tiles and pages show.
 * A room is a set of sections, so a section that is contributed later lands in its room without this file changing.
 */

/** The room's name, as the tile and the page title show it. */
@StringRes
internal fun SettingsGroup.titleRes(): Int = when (this) {
    SettingsGroup.SCANNING -> R.string.os_feature_settings_impl_group_scanning
    SettingsGroup.LIBRARY -> R.string.os_feature_settings_impl_group_library
    SettingsGroup.SENDING -> R.string.os_feature_settings_impl_group_sending
    SettingsGroup.PRIVACY -> R.string.os_feature_settings_impl_group_privacy
    SettingsGroup.LOOK -> R.string.os_feature_settings_impl_group_look
}

/** The sections of [group], in the order each one asks for. */
internal fun List<SettingsSection>.inGroup(group: SettingsGroup): List<SettingsSection> =
    filter { it.group == group }.sortedBy { it.order }

/** The room a route names (`SettingsGroupRoute.groupId` is the room's `name`), or null for a name no room has. */
internal fun settingsGroupNamed(groupId: String): SettingsGroup? =
    SettingsGroup.entries.firstOrNull { it.name == groupId }

/** The separator between the status lines a room gathers, one per section that has something to say. */
internal const val STATUS_SEPARATOR: String = " · "
