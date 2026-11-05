// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The annotations of a library document that have not been saved to its file, kept in the app's own storage so that they survive
 * the viewer closing with a failed save (A7-011) or the process being killed before a save (A7b-014).
 *
 * One copy per document: a new one replaces the old. A copy is made against one version of the file (see [fileVersionOf]); once
 * the file has changed, the copy is not read back, because its annotations were made against another version of the page. The copy
 * holds the annotation's place, text, colour and reply, as an exchange file does; the picture of an image stamp and the audio of a
 * voice comment are not in it.
 */
interface AnnotationRecovery {
    /** Keeps [xfdf] as the unsaved annotations of [documentId], made against [version] of its file. False when it could not be written. */
    fun write(documentId: String, version: String, xfdf: String): Boolean

    /**
     * The kept copy of [documentId] when it was made against [version] of the file, or null when there is none, it cannot be read, or
     * the file has changed since.
     */
    fun read(documentId: String, version: String): String?

    /** True when [documentId] has a kept copy that was made against [version] of the file. */
    fun has(documentId: String, version: String): Boolean = read(documentId, version) != null

    /** Forgets the kept copy of [documentId], if there is one. */
    fun delete(documentId: String)
}

/**
 * What a copy is made against: the size and the time the file was last written. A save or any other change to the file changes one
 * of them, so a copy of an earlier version of the file is not offered back.
 */
fun fileVersionOf(file: File): String = "${file.length()}-${file.lastModified()}"

/**
 * The copies as files under [directory], one "<document id>.xfdf" each. The first line is the version of the file the copy was made
 * against, and the rest is the XFDF. A copy is written beside its name and then moved over it, so a write that stops part way never
 * leaves a file that is read back as a short copy.
 */
class FileAnnotationRecovery(private val directory: File) : AnnotationRecovery {
    override fun write(documentId: String, version: String, xfdf: String): Boolean {
        val target = fileOf(documentId) ?: return false
        if (version.isEmpty() || version.contains('\n')) return false
        return try {
            directory.mkdirs()
            val temporary = File(directory, "${target.name}.part")
            temporary.writeText("$version\n$xfdf", Charsets.UTF_8)
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            true
        } catch (failed: IOException) {
            false
        }
    }

    override fun read(documentId: String, version: String): String? {
        val file = fileOf(documentId)?.takeIf { it.isFile } ?: return null
        val text = try {
            file.readText(Charsets.UTF_8)
        } catch (failed: IOException) {
            return null
        }
        val end = text.indexOf('\n')
        if (end < 0 || text.substring(0, end) != version) return null
        return text.substring(end + 1)
    }

    override fun delete(documentId: String) {
        fileOf(documentId)?.delete()
    }

    /** The file of [documentId], or null for an id that cannot be a file name. */
    private fun fileOf(documentId: String): File? =
        if (SAFE_ID.matches(documentId)) File(directory, "$documentId.xfdf") else null

    private companion object {
        /** Document ids are ids the library made; anything else is refused rather than written under a name it does not own. */
        val SAFE_ID = Regex("[A-Za-z0-9_-]{1,128}")
    }
}

/** The kept copies in the app's own storage, under its files folder. */
@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class ContentAnnotationRecovery(context: Context) :
    AnnotationRecovery by FileAnnotationRecovery(File(context.filesDir, DIRECTORY))

private const val DIRECTORY = "recovery"
