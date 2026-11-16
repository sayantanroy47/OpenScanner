// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.drive

import android.content.Context
import androidx.compose.ui.graphics.vector.ImageVector
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.UploadDestination
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/**
 * The tables of a document as a Google Sheet (FR-SND-014), in the Drive sign-in.
 *
 * Every table of every page goes into the one sheet, one after another with a blank row between them (see [GoogleSheetBody]);
 * a CSV holds one table, so this is the choice that keeps all of them. A document with no table is not sent: the upload fails
 * with [DriveReasons.SHEETS_NO_TABLE].
 */
@ContributesIntoSet(AppScope::class, binding<UploadDestination>())
@SingleIn(AppScope::class)
class GoogleSheetsDestination
    @Inject
    constructor(
        drive: DriveDestination,
        content: DocumentContent,
    ) : GoogleConvertedDestination(drive, content) {
        override val id: String = DestinationIds.GOOGLE_SHEETS

        override val order: Int = ORDER

        override val icon: ImageVector get() = OsIcons.Share

        override fun label(context: Context): String = context.getString(R.string.os_destinations_drive_google_sheets_label)

        override val convertedMimeType: String = SHEET_MIME

        override val bodyMimeType: String = "text/csv"

        override val noContentReason: String = DriveReasons.SHEETS_NO_TABLE

        override suspend fun bodyOf(id: DocumentId, document: Document): ByteArray? {
            val tables = content.pageTables(id).flatten()
                .filter { table -> table.rows > 0 && table.columns > 0 }
            if (tables.isEmpty()) return null
            return GoogleSheetBody.csv(tables.map { table -> table.grid() }).toByteArray(Charsets.UTF_8)
        }

        private companion object {
            const val ORDER = 32
            const val SHEET_MIME = "application/vnd.google-apps.spreadsheet"
        }
    }
