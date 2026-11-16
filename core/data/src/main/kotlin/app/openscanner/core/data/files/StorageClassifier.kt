// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.files

import app.openscanner.core.model.StorageBreakdown
import java.io.File

/**
 * Sorts the files of a document into the kinds the storage manager shows (FR-LIB-013).
 *
 * The rule is the file layout `FileStore` writes (ARD 7.3), read back by name, so the manager never needs a second record of
 * what is on disk. Paths are relative to one document's folder, with `/` separators; `<page>` is a page's folder and `<name>` any
 * file name.
 *
 * - [Kind.ORIGINAL]: `pages/<page>/original.<ext>`, the immutable captures. Never cleared by the manager.
 * - [Kind.CACHE]: `pages/<page>/render_<size>` and `pages/<page>/thumb_<rev>.webp`. Made again on demand, so clearing loses nothing.
 * - [Kind.TEXT]: `pages/<page>/ocr.json` and `pages/<page>/table.json`, the words and cells the person can search and correct.
 * - [Kind.VERSION]: `versions/<name>`, the snapshots undo and the evidence record rely on.
 * - [Kind.AUDIO]: `notes/<name>`, voice notes.
 * - [Kind.OTHER]: everything else, including a recipe and any `.tmp` file a crash left.
 */
object StorageClassifier {
    enum class Kind { ORIGINAL, CACHE, TEXT, VERSION, AUDIO, OTHER }

    /** The kind of one file, by its path relative to the document's folder. */
    fun kindOf(relativePath: String): Kind {
        val parts = relativePath.replace('\\', '/').split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return Kind.OTHER
        return when {
            parts.first() == "versions" -> Kind.VERSION
            parts.first() == "notes" -> Kind.AUDIO
            parts.size == PAGE_FILE_DEPTH && parts[0] == "pages" -> kindOfPageFile(parts[2])
            else -> Kind.OTHER
        }
    }

    private fun kindOfPageFile(name: String): Kind = when {
        // A scratch file a crash left behind keeps the name of the file it was making, so it is checked first.
        name.endsWith(".tmp") -> Kind.OTHER

        name.startsWith("original.") -> Kind.ORIGINAL

        isRenderName(name) || isThumbName(name) -> Kind.CACHE

        name == "ocr.json" || name == "table.json" -> Kind.TEXT

        else -> Kind.OTHER
    }

    /** Adds [bytes] to the field of [breakdown] that [kind] names. */
    fun add(breakdown: StorageBreakdown, kind: Kind, bytes: Long): StorageBreakdown = when (kind) {
        Kind.ORIGINAL -> breakdown.copy(originalBytes = breakdown.originalBytes + bytes)
        Kind.CACHE -> breakdown.copy(cacheBytes = breakdown.cacheBytes + bytes)
        Kind.TEXT -> breakdown.copy(textBytes = breakdown.textBytes + bytes)
        Kind.VERSION -> breakdown.copy(versionBytes = breakdown.versionBytes + bytes)
        Kind.AUDIO -> breakdown.copy(audioBytes = breakdown.audioBytes + bytes)
        Kind.OTHER -> breakdown.copy(otherBytes = breakdown.otherBytes + bytes)
    }

    /**
     * What every file under [documentDir] takes, sorted by kind. A missing folder is empty, not an error: a document with no
     * files yet, or one whose folder a purge removed a moment ago, takes nothing.
     */
    fun tally(documentDir: File): StorageBreakdown {
        if (!documentDir.isDirectory) return StorageBreakdown.Empty
        return documentDir.walkTopDown()
            .filter { it.isFile }
            .fold(StorageBreakdown.Empty) { acc, file ->
                val relative = file.relativeTo(documentDir).invariantSeparatorsPath
                add(acc, kindOf(relative), file.length())
            }
    }

    /** Total bytes of every file under [dir], or zero when it does not exist. */
    fun bytesIn(dir: File): Long {
        if (!dir.isDirectory) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    /** Whether a file is one the render cache wrote, and so one the manager may clear: a render, not a thumbnail. */
    fun isRenderCache(file: File): Boolean = file.isFile && isRenderName(file.name)

    /**
     * A render the cache keeps by name: a full render (`render_…`) or a partial one, which is kept under its own name so that no cache
     * lookup matches it (`partial-render_…`). A scratch file of a render still being written (`….tmp`) is not one: deleting it fails
     * the write that owns it, and that write is not the cache's to end.
     */
    fun isRenderName(name: String): Boolean =
        !name.endsWith(".tmp") && (name.startsWith("render_") || name.startsWith(PARTIAL_RENDER_PREFIX))

    private const val PARTIAL_RENDER_PREFIX = "partial-render_"

    /** Pages are `pages/{pageId}/{file}`, which is three segments. */
    private const val PAGE_FILE_DEPTH = 3
}
