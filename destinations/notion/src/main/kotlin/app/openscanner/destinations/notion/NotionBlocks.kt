// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.notion

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * The Notion blocks a document page is made of (FR-SND-014). Pure functions, so the page's shape is tested on the host.
 *
 * A page is created in one request of at most [MAX_CHILDREN] blocks: the file, a line of facts, then the recognised text. A
 * paragraph block holds up to [MAX_RICH_TEXT_ITEMS] rich-text items of [CHUNK_CHARS] characters each, so the text is packed into
 * the blocks that are left instead of being appended in a second request. A text longer than what one block holds is cut at
 * that point, and the file itself is complete.
 */
internal object NotionBlocks {
    const val MAX_CHILDREN = 100
    const val CHUNK_CHARS = 2000
    const val MAX_RICH_TEXT_ITEMS = 100

    /**
     * The most recognised text one page takes. Notion refuses a request whose body is over 500 KB, so a longer text is cut here: the
     * page is still made with its file and the start of the text, rather than refused as a whole.
     */
    const val MAX_TEXT_CHARS = 200_000

    /** The page title: the document's name without its extension, within Notion's limit for a title. */
    fun titleOf(displayName: String): String {
        val stem = displayName.substringBeforeLast('.', displayName).trim()
        return stem.ifEmpty { displayName.trim() }.take(CHUNK_CHARS).ifEmpty { "Scan" }
    }

    /** The file block that shows the uploaded file on the page, with a download link. */
    fun fileBlock(uploadId: String): JsonObject = buildJsonObject {
        put("object", "block")
        put("type", "file")
        putJsonObject("file") {
            put("type", "file_upload")
            putJsonObject("file_upload") { put("id", uploadId) }
        }
    }

    /** A paragraph of [text]. Long text is split into rich-text items; a single block takes at most [MAX_RICH_TEXT_ITEMS] of them. */
    fun paragraph(text: String): JsonObject = buildJsonObject {
        put("object", "block")
        put("type", "paragraph")
        putJsonObject("paragraph") {
            putJsonArray("rich_text") {
                for (chunk in chunks(text).take(MAX_RICH_TEXT_ITEMS)) add(richText(chunk))
            }
        }
    }

    /** One rich-text item of plain text. */
    fun richText(content: String): JsonObject = buildJsonObject {
        put("type", "text")
        putJsonObject("text") { put("content", content) }
    }

    /**
     * The recognised text as at most [slots] paragraph blocks. Non-blank lines each get a paragraph; when there are more lines than
     * slots, the last slot takes the rest, joined by line breaks, so no text is dropped for lack of blocks.
     */
    fun textBlocks(text: String, slots: Int): List<JsonObject> {
        if (slots <= 0) return emptyList()
        val lines = text.take(MAX_TEXT_CHARS).lines().map(String::trimEnd).filter(String::isNotBlank)
        if (lines.isEmpty()) return emptyList()
        val grouped = if (lines.size <= slots) {
            lines
        } else {
            lines.take(slots - 1) + lines.drop(slots - 1).joinToString("\n")
        }
        // A line, or the joined tail, longer than one paragraph block holds is cut into further blocks here, at the chunk boundaries. A
        // paragraph block takes at most MAX_RICH_TEXT_ITEMS items, so cutting inside paragraph() would drop the end of a long text.
        val blockSized = grouped.flatMap { line -> chunks(line).chunked(MAX_RICH_TEXT_ITEMS) { it.joinToString("") } }
        return blockSized.take(slots).map(::paragraph)
    }

    /**
     * The reference a page carries for the file with [contentHash]: a paragraph under the file, which a retry finds in the page's
     * content. Matching on it, rather than on the title, keeps two documents with the same title apart. Notion has no hidden
     * attribute to carry it, so it is written as a short footer a person reads as where the scan came from.
     */
    fun referenceOf(contentHash: String): String = "Scanned with OpenScanner · " + contentHash.take(REFERENCE_HASH_CHARS)

    /** Twelve hex digits: enough to tell apart the few same-titled pages a day can hold, short enough to read as a footer. */
    private const val REFERENCE_HASH_CHARS = 12

    /** A line of what the document is: its type, its page count and its tags. Null when there is nothing to say. */
    fun factsLine(docType: String?, pages: Int, tags: List<String>): String? {
        val parts = buildList {
            docType?.takeIf { it.isNotBlank() && it != "unknown" }?.let { add("Type: " + it.replace('_', ' ')) }
            if (pages > 0) add(if (pages == 1) "1 page" else "$pages pages")
            if (tags.isNotEmpty()) add("Tags: " + tags.joinToString(", "))
        }
        return if (parts.isEmpty()) null else parts.joinToString(" · ")
    }

    /** Splits [text] into pieces of at most [CHUNK_CHARS] characters, never between the two halves of a surrogate pair. */
    fun chunks(text: String): List<String> {
        val pieces = mutableListOf<String>()
        var start = 0
        while (start < text.length) {
            var end = minOf(text.length, start + CHUNK_CHARS)
            if (end < text.length && text[end - 1].isHighSurrogate()) end -= 1
            pieces += text.substring(start, end)
            start = end
        }
        return pieces
    }
}
