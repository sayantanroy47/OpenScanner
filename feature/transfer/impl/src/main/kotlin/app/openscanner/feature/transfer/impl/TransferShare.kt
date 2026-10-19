// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.transfer.impl

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/**
 * Phone to phone: the chosen PDFs handed to the system share sheet, where Quick Share and the other nearby-sharing apps live
 * (FR-SND-016).
 *
 * It follows the share sheet's own rules (`ShareIntents` in the send feature, which this module may not depend on): each file is a
 * `FileProvider` content URI with a temporary read grant, never a path, and `ClipData` carries the same URIs for receivers that
 * read only the clip. The files sit in the export cache, the one folder the provider exposes.
 */
internal object TransferShare {
    private const val AUTHORITY_SUFFIX = ".fileprovider"
    private const val PDF = "application/pdf"

    fun chooser(context: Context, files: List<File>, title: String): Intent? {
        if (files.isEmpty()) return null
        val uris = files.map { FileProvider.getUriForFile(context, context.packageName + AUTHORITY_SUFFIX, it) }
        val send = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = PDF
                putExtra(Intent.EXTRA_STREAM, uris.first())
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = PDF
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            }
        }
        send.clipData = ClipData.newRawUri(files.first().name, uris.first()).apply {
            uris.drop(1).forEach { addItem(ClipData.Item(it)) }
        }
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.putExtra(Intent.EXTRA_TITLE, title)
        // No FLAG_ACTIVITY_NEW_TASK: the share starts from this screen, and the back stack should come back to it.
        return Intent.createChooser(send, title)
    }
}
