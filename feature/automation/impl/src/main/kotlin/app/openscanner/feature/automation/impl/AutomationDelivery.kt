// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.automation.impl

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.FileProvider
import java.io.File

/**
 * How an automation's answers leave the app (M7 7.5, decision D10).
 *
 * A broadcast goes to explicit packages only, so nothing reaches an app that was not named. A file goes one of two ways: into the
 * output folder the person chose, through the Storage Access Framework, or as a copy in the app's cache that the reply app is granted
 * one read of. Nothing is left readable by default.
 */
internal object AutomationBroadcasts {
    /**
     * Sends [action] with [extras] to each of [packages], by package, so the system delivers it to nothing else.
     *
     * @param grant a content URI the receiver is also given a read of, through the intent's clip data, or null.
     */
    fun send(context: Context, action: String, extras: Map<String, Any>, packages: Collection<String>, grant: Uri?) {
        packages.distinct().forEach { packageName ->
            val intent = Intent(action).setPackage(packageName)
            extras.forEach { (key, value) ->
                when (value) {
                    is String -> intent.putExtra(key, value)
                    is Boolean -> intent.putExtra(key, value)
                    is Int -> intent.putExtra(key, value)
                    is Long -> intent.putExtra(key, value)
                    else -> Unit
                }
            }
            if (grant != null) {
                intent.clipData = ClipData.newRawUri("", grant)
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.sendBroadcast(intent)
        }
    }
}

/** Puts an export where the person asked for it (M7 7.5). */
internal class AutomationDelivery(private val context: Context) {
    private val resolver get() = context.contentResolver

    /**
     * Writes [source] as a new file called [displayName] inside the tree [folder], which the person chose and granted.
     *
     * Returns the new document's URI, or null when the folder cannot be written. A file that fails part way is removed again.
     */
    fun saveToFolder(folder: Uri, source: File, displayName: String, mime: String): Uri? {
        val treeRoot = DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
        val created = runCatching { DocumentsContract.createDocument(resolver, treeRoot, mime, displayName) }.getOrNull() ?: return null
        val written = runCatching {
            resolver.openOutputStream(created)?.use { output -> source.inputStream().use { it.copyTo(output) } } != null
        }.getOrDefault(false)
        if (written) return created
        runCatching { DocumentsContract.deleteDocument(resolver, created) }
        return null
    }

    /**
     * Copies [source] into the app's `automation/` cache folder and returns its content URI, for the reply app to read once.
     *
     * The folder is emptied first, so only the last export stays in the cache. The grant is given to [replyPackage] alone.
     */
    fun shareWithReply(source: File, displayName: String, replyPackage: String): Uri? = runCatching {
        val folder = File(context.cacheDir, AUTOMATION_FOLDER).apply { mkdirs() }
        folder.listFiles()?.forEach { it.delete() }
        val target = File(folder, safeName(displayName))
        source.copyTo(target, overwrite = true)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.automation.files", target)
        context.grantUriPermission(replyPackage, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        uri
    }.getOrNull()

    private fun safeName(displayName: String): String =
        displayName.replace(Regex("[^A-Za-z0-9._ -]"), "_").take(MAX_NAME_CHARS).ifBlank { "export" }

    private companion object {
        const val AUTOMATION_FOLDER = "automation"
        const val MAX_NAME_CHARS = 120
    }
}
