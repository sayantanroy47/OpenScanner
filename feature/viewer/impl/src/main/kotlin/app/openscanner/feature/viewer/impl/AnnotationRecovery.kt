// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import android.content.Context
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfAttachment
import app.openscanner.engine.pdf.annot.PdfImage
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The annotations of a library document that have not been saved to its file, kept in the app's own storage so that they survive
 * the viewer closing with a failed save (A7-011) or the process being killed before a save (A7b-014).
 *
 * One copy per document: a new one replaces the old. A copy is made against one version of the file (see [fileVersionOf]); once
 * the file has changed, the copy is not read back, because its annotations were made against another version of the page. The copy
 * holds the annotations as XFDF, and beside it the parts XFDF does not carry: the picture of an image stamp and the audio of a voice
 * comment ([KeptParts]). Both are written in one file, so a copy is never read back without its parts.
 */
interface AnnotationRecovery {
    /**
     * Keeps [xfdf] as the unsaved annotations of [documentId], made against [version] of its file, with [parts] beside it. False when it
     * could not be written; the copy it replaces then stays as it was.
     */
    fun write(documentId: String, version: String, xfdf: String, parts: KeptParts = KeptParts.NONE): Boolean

    /**
     * The kept copy of [documentId] when it was made against [version] of the file, or null when there is none, it cannot be read, or
     * the file has changed since.
     */
    fun read(documentId: String, version: String): String?

    /** The parts kept with the copy of [documentId] made against [version]; none when there is no such copy. */
    fun readParts(documentId: String, version: String): KeptParts = KeptParts.NONE

    /** True when [documentId] has a kept copy that was made against [version] of the file. */
    fun has(documentId: String, version: String): Boolean = read(documentId, version) != null

    /** Forgets the kept copy of [documentId], if there is one. */
    fun delete(documentId: String)
}

/**
 * The parts of kept annotations that their XFDF text does not carry, by the object number the XFDF names each annotation with: the
 * picture of an image stamp, and the audio of a voice comment. An annotation without an object number has no part.
 */
class KeptParts(
    val images: Map<Int, PdfImage> = emptyMap(),
    val attachments: Map<Int, PdfAttachment> = emptyMap(),
) {
    /** [annotations] with each part put back on the annotation it belongs to. An annotation with no part is returned as it is. */
    fun applyTo(annotations: List<PdfAnnotation>): List<PdfAnnotation> = annotations.map { annotation ->
        val picture = images[annotation.id]
        val attachment = attachments[annotation.id]
        if (picture == null && attachment == null) {
            annotation
        } else {
            annotation.copy(image = picture ?: annotation.image, attachment = attachment ?: annotation.attachment)
        }
    }

    companion object {
        val NONE: KeptParts = KeptParts()

        /** The parts of [annotations] that have an object number, ready to be kept with their XFDF. */
        fun of(annotations: List<PdfAnnotation>): KeptParts = KeptParts(
            images = annotations.mapNotNull { a -> if (a.id > 0) a.image?.let { a.id to it } else null }.toMap(),
            attachments = annotations.mapNotNull { a -> if (a.id > 0) a.attachment?.let { a.id to it } else null }.toMap(),
        )
    }
}

/**
 * What a copy is made against: the size and the time the file was last written. A save or any other change to the file changes one
 * of them, so a copy of an earlier version of the file is not offered back.
 */
fun fileVersionOf(file: File): String = "${file.length()}-${file.lastModified()}"

/**
 * The copies as files under [directory], one "<document id>.kept" each. The file holds the version of the file the copy was made
 * against, the XFDF, and the parts, each length-prefixed. A copy is written beside its name and then moved over it, so a write that
 * stops part way never leaves a file that is read back as a short copy.
 */
class FileAnnotationRecovery(private val directory: File) : AnnotationRecovery {
    override fun write(documentId: String, version: String, xfdf: String, parts: KeptParts): Boolean {
        val target = fileOf(documentId) ?: return false
        if (version.isEmpty() || version.contains('\n')) return false
        val temporary = File(directory, "${target.name}.part")
        return try {
            directory.mkdirs()
            // A recording is read through its accessor, which reads a deferred one from its document. One that gives no bytes is not kept:
            // an empty recording cannot be put back as an attachment, so the annotation keeps what the file gives it.
            val recordings = parts.attachments.mapNotNull { (id, attachment) ->
                val bytes = attachment.bytes
                if (bytes.isEmpty()) null else Triple(id, attachment, bytes)
            }
            DataOutputStream(BufferedOutputStream(FileOutputStream(temporary))).use { out ->
                out.writeUTF(version)
                writeBytes(out, xfdf.toByteArray(Charsets.UTF_8))
                out.writeInt(parts.images.size)
                for ((id, picture) in parts.images) {
                    out.writeInt(id)
                    out.writeFloat(picture.aspect)
                    writeBytes(out, picture.jpeg)
                }
                out.writeInt(recordings.size)
                for ((id, attachment, bytes) in recordings) {
                    out.writeInt(id)
                    out.writeUTF(attachment.name)
                    out.writeUTF(attachment.mimeType)
                    writeBytes(out, bytes)
                }
            }
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            // A copy made by an earlier version of the app is replaced by this one, so it is not left to be read by mistake.
            File(directory, "$documentId.xfdf").delete()
            true
        } catch (failed: IOException) {
            temporary.delete()
            false
        }
    }

    override fun read(documentId: String, version: String): String? = parse(documentId, version)?.xfdf

    override fun readParts(documentId: String, version: String): KeptParts = parse(documentId, version)?.parts ?: KeptParts.NONE

    override fun delete(documentId: String) {
        fileOf(documentId)?.delete()
        fileOf(documentId)?.let { File(directory, "${it.name}.part").delete() }
        File(directory, "$documentId.xfdf").delete()
    }

    private class Parsed(val xfdf: String, val parts: KeptParts)

    /** The copy of [documentId] when it was made against [version]; null when there is none, it cannot be read, or it is damaged. */
    private fun parse(documentId: String, version: String): Parsed? {
        val file = fileOf(documentId)?.takeIf { it.isFile } ?: return null
        // A length can never be larger than the file that holds it, so a damaged length is refused before anything is allocated for it.
        val limit = file.length()
        return try {
            DataInputStream(BufferedInputStream(FileInputStream(file))).use { input ->
                if (input.readUTF() != version) return null
                val xfdf = String(readBytes(input, limit), Charsets.UTF_8)
                val images = HashMap<Int, PdfImage>()
                repeat(readCount(input, limit)) {
                    val id = input.readInt()
                    val aspect = input.readFloat()
                    images[id] = PdfImage(readBytes(input, limit), aspect)
                }
                val attachments = HashMap<Int, PdfAttachment>()
                repeat(readCount(input, limit)) {
                    val id = input.readInt()
                    val name = input.readUTF()
                    val mimeType = input.readUTF()
                    val bytes = readBytes(input, limit)
                    // An attachment must hold bytes, so an entry with none (written by a copy whose recording could not be read) is not put back.
                    if (bytes.isNotEmpty()) attachments[id] = PdfAttachment(name = name, mimeType = mimeType, bytes = bytes)
                }
                Parsed(xfdf, KeptParts(images, attachments))
            }
        } catch (failed: IOException) {
            null
        }
    }

    private fun writeBytes(out: DataOutputStream, bytes: ByteArray) {
        out.writeInt(bytes.size)
        out.write(bytes)
    }

    private fun readBytes(input: DataInputStream, limit: Long): ByteArray {
        val size = input.readInt()
        if (size < 0 || size > limit) throw IOException("a kept length is larger than the copy")
        return ByteArray(size).also { input.readFully(it) }
    }

    private fun readCount(input: DataInputStream, limit: Long): Int {
        val count = input.readInt()
        if (count < 0 || count > limit) throw IOException("a kept count is larger than the copy")
        return count
    }

    /** The file of [documentId], or null for an id that cannot be a file name. */
    private fun fileOf(documentId: String): File? =
        if (SAFE_ID.matches(documentId)) File(directory, "$documentId.kept") else null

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
