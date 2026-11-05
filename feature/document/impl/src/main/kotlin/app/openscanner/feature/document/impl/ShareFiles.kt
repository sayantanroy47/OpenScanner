// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import app.openscanner.core.domain.extract.ContactDraft
import app.openscanner.core.ui.share.SaveToPhone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Hands a small text file to another app: a business card as a vCard, a due date as an iCalendar file (FR-SND-017).
 *
 * The file is written to the export cache, the folder the app's FileProvider exposes, and it is shared through a content URI with a
 * read grant for that file only, the same rule every other share keeps. Nothing is saved here: the receiving app shows the contact or
 * the event and saves it only when the person says so (NFR-AI-003).
 */
internal object ShareFiles {
    private const val AUTHORITY_SUFFIX = ".fileprovider"
    private const val EXPORT_FOLDER = "export"
    private const val MAX_BASE_LENGTH = 60

    /** The vCard of [draft] as the share sheet's file, named for the person on the card. */
    suspend fun vCard(context: Context, draft: ContactDraft): Intent {
        val text = VCardWriter.write(draft, note = context.getString(R.string.os_feature_document_impl_vcard_note))
        return chooser(
            context = context,
            fileName = fileName(draft.name.ifBlank { draft.company }.ifBlank { DEFAULT_BASE }, VCARD_EXTENSION),
            mimeType = VCARD_MIME,
            text = text,
            chooserTitle = context.getString(R.string.os_feature_document_impl_vcard_chooser),
        )
    }

    /** The share sheet for [text] as a file called [fileName] of [mimeType]. The file is written on the IO dispatcher. */
    suspend fun chooser(
        context: Context,
        fileName: String,
        mimeType: String,
        text: String,
        chooserTitle: String,
    ): Intent = withContext(Dispatchers.IO) {
        val folder = File(context.cacheDir, EXPORT_FOLDER).apply { mkdirs() }
        val file = File(folder, fileName)
        file.writeText(text, Charsets.UTF_8)
        val uri = FileProvider.getUriForFile(context, context.packageName + AUTHORITY_SUFFIX, file)
        SaveToPhone.withAction(
            Intent.createChooser(sendIntent(uri, mimeType, file.name), chooserTitle),
            context,
            uri,
            mimeType,
            file.name,
        )
    }

    /**
     * A send of [uri] as [mimeType]. The read grant lasts as long as the share; the clip data carries the URI too, for a receiver that
     * reads only the clip.
     */
    fun sendIntent(uri: Uri, mimeType: String, displayName: String): Intent = Intent(Intent.ACTION_SEND)
        .setType(mimeType)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_TITLE, displayName)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        .apply { clipData = ClipData.newRawUri(displayName, uri) }

    /**
     * A file name a person can read, from [base] (the card's name, the event's title): letters, digits and a few marks are kept and
     * anything else becomes an underscore, so the name is safe on any file system.
     */
    fun fileName(base: String, extension: String): String {
        val safe = base.map { character ->
            if (character.isLetterOrDigit() || character in SAFE_MARKS) character else '_'
        }.joinToString("").trim().take(MAX_BASE_LENGTH).ifEmpty { DEFAULT_BASE }
        return "$safe.$extension"
    }

    private const val SAFE_MARKS = " -_.()"
    private const val DEFAULT_BASE = "OpenScanner"
    private const val VCARD_EXTENSION = "vcf"
    private const val VCARD_MIME = "text/vcard"
}
