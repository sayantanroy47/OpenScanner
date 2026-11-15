// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.net.Uri
import android.provider.DocumentsContract

/**
 * Where the system's folder picker opens. Without a start it opens where it was last, often Download, and Android 11 and later do
 * not let an app be given Download itself: the picker says "Can't use this folder" and the save goes nowhere (DT6-A4). Documents can
 * be chosen, and a folder inside it or anywhere else is one tap away. A phone without this folder ignores the start.
 */
internal object FolderPickerStart {
    val uri: Uri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Documents")
}
