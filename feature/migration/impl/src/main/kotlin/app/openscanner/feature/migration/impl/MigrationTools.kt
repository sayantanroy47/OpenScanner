// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.LibraryExportRoute
import app.openscanner.core.navigation.MigrationImportRoute
import app.openscanner.core.navigation.ToolDescriptor
import app.openscanner.core.navigation.ToolGroup
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/** Brings scans in from CamScanner, Adobe Scan, Genius Scan or Lens, from a folder or a ZIP (FR-LIB-018). */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class MigrationImportTool : ToolDescriptor {
    override val id: String = "organize.import-other-app"
    override val group: ToolGroup = ToolGroup.START
    override val titleRes: Int = R.string.os_feature_migration_impl_tool_import_title
    override val subtitleRes: Int = R.string.os_feature_migration_impl_tool_import_subtitle
    override val icon: ImageVector = OsIcons.Download
    override val order: Int = 90
    override val advancedOf: String? = "scan.import"

    override fun routeFor(documentId: String?): NavKey? = MigrationImportRoute
}

/** Saves the whole library as PDFs, page pictures, text and JSON that any app can read, without this one (FR-LIB-019). */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class LibraryExportTool : ToolDescriptor {
    override val id: String = "organize.export-library"
    override val group: ToolGroup = ToolGroup.SHARE
    override val titleRes: Int = R.string.os_feature_migration_impl_tool_export_title
    override val subtitleRes: Int = R.string.os_feature_migration_impl_tool_export_subtitle
    override val icon: ImageVector = OsIcons.Folder
    override val order: Int = 100

    override fun routeFor(documentId: String?): NavKey? = LibraryExportRoute
}

/** The two screens the migration tools open (ADR-0014). Only the navigator comes in; the screens read their own state. */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class MigrationEntries(
    private val navigator: AppNavigator,
) : EntryInstaller {
    override val order: Int = 216

    override fun EntryProviderScope<NavKey>.install() {
        entry<MigrationImportRoute> {
            MigrationImportScreen(onBack = { navigator.back() })
        }
        entry<LibraryExportRoute> {
            LibraryExportScreen(onBack = { navigator.back() })
        }
    }
}
