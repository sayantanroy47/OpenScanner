// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import android.content.Context

/**
 * The migration's own words, from this module's string resources. The app's exporters' names are brand names and are used as
 * they are; every other word is translated here (D8).
 */
class ResourceMigrationLabels(private val context: Context) : MigrationLabels {
    /** "Lens scan 2025-10-12"; an app whose name already ends in "Scan" is not followed by the word again ("Adobe Scan 2025-10-12"). */
    override fun fallbackTitle(app: ScanApp, date: String): String = if (app.label.endsWith("Scan", ignoreCase = true)) {
        context.getString(R.string.os_feature_migration_impl_fallback_title_named, app.label, date)
    } else {
        context.getString(R.string.os_feature_migration_impl_fallback_title, app.label, date)
    }

    override fun plainTitle(): String = context.getString(R.string.os_feature_migration_impl_plain_title)

    /** The name of the folder a migration puts its documents in: "<App> import", or "Imported scans" for a name no app wrote. */
    fun folderName(app: ScanApp): String = if (app == ScanApp.UNKNOWN) {
        context.getString(R.string.os_feature_migration_impl_folder_generic)
    } else {
        context.getString(R.string.os_feature_migration_impl_folder_name, app.label)
    }
}
