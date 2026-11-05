// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import app.openscanner.core.domain.export.ExportArtifact
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.ui.share.SaveToPhone
import java.io.File

/**
 * Handing a file to another app (FR-SND-001, ARD 15.3).
 *
 * Two rules, both about not leaking anything:
 *
 * - the file is shared as a `FileProvider` content URI with a **temporary** read grant, never as a
 *   `file://` path, so the receiving app can read exactly this one file and nothing else;
 * - `ClipData` is set alongside `EXTRA_STREAM`, because a receiver that only reads the clip data
 *   would otherwise get nothing and some apps show an empty preview.
 *
 * `Intent.createChooser` is used deliberately rather than a custom sheet: the system chooser knows the
 * user's recent targets and their Direct Share shortcuts, which is the whole point of FR-SND-002.
 */
object ShareIntents {
    /** The authority the app's `FileProvider` is declared with in the manifest. */
    private const val AUTHORITY_SUFFIX = ".fileprovider"

    /** The request code of the chooser's report, which only this one PendingIntent uses. */
    private const val REQUEST_CHOSEN = 0x5c9

    /**
     * Builds the share intent for [artifact].
     *
     * @param filePaths every file to share. A JPG export produces one per page; the caller passes them
     *   all, because a user sharing "three pages as images" expects three images.
     */
    fun forArtifact(
        context: Context,
        artifact: ExportArtifact,
        filePaths: List<String>,
    ): Intent {
        val uris = filePaths.map { path -> uriFor(context, File(path)) }
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = artifact.mimeType
                putExtra(Intent.EXTRA_STREAM, uris.first())
                clipData = android.content.ClipData.newRawUri(artifact.displayName, uris.first())
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = artifact.mimeType
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                clipData = android.content.ClipData.newRawUri(artifact.displayName, uris.first())
                uris.drop(1).forEach { uri ->
                    clipData?.addItem(android.content.ClipData.Item(uri))
                }
            }
        }
        return intent.apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            putExtra(Intent.EXTRA_TITLE, artifact.displayName)
        }
    }

    /**
     * The system chooser, which reports the app the person picked to [ShareChoiceReceiver] (Milestone R, R.9, D8), so the app can list it
     * under "Recent". It has no `FLAG_ACTIVITY_NEW_TASK`: a share always starts from the screen that offers it, and adding the flag would
     * break the back stack.
     */
    fun chooserRecording(context: Context, artifact: ExportArtifact, filePaths: List<String>): Intent {
        // The system fills the chosen component into the broadcast it sends, which needs a mutable PendingIntent. The receiver is named
        // explicitly, so nothing but this app's own chooser can reach it.
        val report = PendingIntent.getBroadcast(
            context,
            REQUEST_CHOSEN,
            Intent(context, ShareChoiceReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        val chooser = Intent.createChooser(forArtifact(context, artifact, filePaths), null, report.intentSender)
        // One file also gets "Save to phone" in the chooser (DF1-024). Several pictures are not saved one by one from it.
        return if (filePaths.size == 1) {
            SaveToPhone.withAction(chooser, context, uriFor(context, File(filePaths.single())), artifact.mimeType, artifact.displayName)
        } else {
            chooser
        }
    }

    /** The share aimed at one app the person has shared to before, as "Recent" lists it: the same file, with no chooser in between. */
    fun forComponent(context: Context, artifact: ExportArtifact, filePaths: List<String>, component: ComponentName): Intent =
        forArtifact(context, artifact, filePaths).setComponent(component)

    /** A content URI the receiver may read for as long as the grant lasts. */
    fun uriFor(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, context.packageName + AUTHORITY_SUFFIX, file)

    /**
     * Every file a JPG export produced, in page order, or the single artifact for other formats.
     *
     * A single file is handed over as a copy named for the document ("Invoice March.pdf"): the cached export's own name is a
     * key, and most receiving apps take the name from the shared address, so the person's contact would otherwise get
     * `d01M4…_721e….pdf`. The copy sits in the export cache beside it, under a folder of its own, and is replaced each time.
     */
    fun filesOf(artifact: ExportArtifact): List<String> {
        val root = File(artifact.path)
        return if (root.isDirectory) {
            partFilesOf(root).map { it.absolutePath }
        } else {
            listOf(namedCopy(root, artifact.displayName)?.absolutePath ?: artifact.path)
        }
    }

    /**
     * The files a folder export holds, in the order they were written. The names differ only in their numbers ("(2 of 10)" and
     * "(10 of 10)", or "_002" and "_010"), so the shorter name is the earlier one: name length, then name, is page order.
     */
    fun partFilesOf(folder: File): List<File> = folder.listFiles().orEmpty()
        .filter { it.isFile }
        .sortedWith(compareBy<File> { it.name.length }.thenBy { it.name })

    private fun namedCopy(file: File, displayName: String): File? = runCatching {
        if (displayName.isBlank() || file.name == displayName) return@runCatching file
        // One folder per export, named by its cache key: two documents with the same title must not overwrite each other's copy while
        // the receiving app may still be reading the first one.
        val folder = File(File(file.parentFile, "named"), file.nameWithoutExtension).apply { mkdirs() }
        File(folder, displayName.replace('/', '-')).also { copy ->
            // A copy of the same export is reused, not copied again on every share: it is the same bytes while the export keeps its size
            // and time. The copy's own time is when it was made, so it is never older than the export it came from.
            if (!copy.isFile || copy.length() != file.length() || copy.lastModified() < file.lastModified()) {
                file.copyTo(copy, overwrite = true)
            }
        }
    }.getOrNull()

    /** True when at least one app can receive this format (FR-SND-001). */
    fun hasReceiver(context: Context, artifact: ExportArtifact, filePaths: List<String>): Boolean {
        // Nothing to hand over is nothing a receiver can take; forArtifact needs at least one URI to build the clip from.
        if (filePaths.isEmpty()) return false
        // The same intent the chooser will send: several pictures go as one multiple share typed as their own picture type, anything else as its own type.
        val share = if (filePaths.size > 1) {
            Intent(Intent.ACTION_SEND_MULTIPLE).setType(artifact.mimeType)
        } else {
            Intent(Intent.ACTION_SEND).setType(artifact.mimeType)
        }
        return context.packageManager.queryIntentActivities(share, 0).isNotEmpty()
    }
}

/** The MIME type a format is shared as; ZIP and PDF differ from the images. */
internal fun ExportFormat.shareMimeType(): String = mimeType
