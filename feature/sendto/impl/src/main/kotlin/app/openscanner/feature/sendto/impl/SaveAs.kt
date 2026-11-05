// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.app.Activity
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import app.openscanner.core.domain.export.ExportArtifact
import java.io.File
import java.io.InputStream

/** The type a file is saved as when its export names none. */
internal const val DEFAULT_SAVE_MIME = "application/octet-stream"

/**
 * Where "Save to phone" puts a file (F2): into the folder the person chose, through the system's "Save as" screen, or into a folder the
 * person picks for several files.
 */
enum class SaveRoute {
    /** The chosen folder can be written to: the file is written there, as before. */
    CHOSEN_FOLDER,

    /** No usable folder and one file: the system's "Save as" screen takes it, where the person names it and picks the place. */
    ASK_WHERE,

    /** No usable folder and several files (a picture per page, or a PDF in parts): the folder picker takes all of them. */
    PICK_FOLDER,
}

/** The rule that picks a [SaveRoute]. A pure function, so the choice is stated and tested without a device. */
object SaveRoutes {
    /**
     * The route for a save. [folderUsable] is true when the person chose a folder and its write grant is still held. [singleFile] is true
     * for an export that is one file. "Save as" takes one file, so several files go to the folder picker.
     */
    fun choose(folderUsable: Boolean, singleFile: Boolean): SaveRoute = when {
        folderUsable -> SaveRoute.CHOSEN_FOLDER
        singleFile -> SaveRoute.ASK_WHERE
        else -> SaveRoute.PICK_FOLDER
    }
}

/** True when a finished export is one file. A picture per page, or a PDF cut into parts, is a folder of files. */
fun ExportArtifact.isSingleFile(): Boolean = parts == 1 && !File(path).isDirectory

/** What [CreateSaveFile] starts the "Save as" screen with: the file's type, and the name it is offered under. */
data class SaveFileRequest(val mimeType: String, val name: String)

/**
 * The system's "Save as" screen for one new file (ACTION_CREATE_DOCUMENT). The person picks the place, which can be a folder inside
 * Download, and the name. The screen returns the new file's address, or null when the person backs out.
 */
class CreateSaveFile : ActivityResultContract<SaveFileRequest, Uri?>() {
    override fun createIntent(context: Context, input: SaveFileRequest): Intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE)
        .setType(input.mimeType)
        .putExtra(Intent.EXTRA_TITLE, input.name)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
        if (resultCode == Activity.RESULT_OK) intent?.data else null
}

/** Copies bytes into the file a "Save as" screen made. Shared by the share sheet and the chooser's "Save to phone". */
object SaveAsWriter {
    /**
     * Copies what [open] gives into [destination] and returns true when the whole copy is written. False when either side cannot be
     * opened, or the copy stops part way. A file that was made and not filled is removed, so no half-written file is left under the
     * name the person gave it.
     */
    fun write(resolver: ContentResolver, destination: Uri, open: () -> InputStream?): Boolean {
        val written = runCatching {
            val input = open() ?: return@runCatching false
            input.use { from ->
                val output = resolver.openOutputStream(destination, "w") ?: return@runCatching false
                output.use { to -> from.copyTo(to) }
            }
            true
        }.getOrDefault(false)
        if (!written) runCatching { DocumentsContract.deleteDocument(resolver, destination) }
        return written
    }
}

/** The document id prefix the device's own storage gives its files, which names the path inside it. */
private const val PRIMARY_STORAGE_PREFIX = "primary:"

/**
 * The words a save's confirmation says: where the file went, as the provider names its place ("Download/OpenScanner/Name.pdf") when
 * the provider names one, and the file's name otherwise.
 */
fun saveConfirmation(context: Context, destination: Uri, name: String): String {
    val place = runCatching { DocumentsContract.getDocumentId(destination) }.getOrNull()
        ?.takeIf { it.startsWith(PRIMARY_STORAGE_PREFIX) }
        ?.removePrefix(PRIMARY_STORAGE_PREFIX)
        ?.takeIf { it.isNotBlank() }
    return if (place != null) {
        context.getString(R.string.os_feature_sendto_impl_saved_to_path, place)
    } else {
        context.getString(R.string.os_feature_sendto_impl_saved_as_name, name)
    }
}

/**
 * A file the "Save as" screen is to write: its export, the name it is offered under and its type. It is kept in the saved state, so a
 * rotation while the screen is up does not lose the file.
 */
internal data class PendingSave(val path: String, val name: String, val mimeType: String)

/** How [PendingSave] is kept in the saved state. */
internal val PendingSaveSaver: Saver<PendingSave?, Any> = listSaver<PendingSave?, Any>(
    save = { pending -> pending?.let { listOf<Any>(it.path, it.name, it.mimeType) }.orEmpty() },
    restore = { saved ->
        if (saved.size == 3) PendingSave(saved[0] as String, saved[1] as String, saved[2] as String) else null
    },
)
