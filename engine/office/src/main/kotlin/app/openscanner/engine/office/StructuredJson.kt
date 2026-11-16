// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import app.openscanner.engine.ocr.layout.BlockKind
import app.openscanner.engine.ocr.layout.LayoutBlock
import app.openscanner.engine.ocr.layout.LayoutBox
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The structured text of a document as JSON (M5 5.3, FR-CNV-009): every block of every page, with its type, its box, its text and
 * its lines, for a program that wants the document's structure rather than a file to read.
 *
 * The schema is versioned: [SCHEMA] names it and [VERSION] counts its changes. A reader checks both and stops at a version it does not
 * know. Version 1 holds:
 * - `schema`, `version`, `title`, `language` (BCP 47, `und` when unknown), `created` (ISO-8601), `pageCount`;
 * - `pages`: one object per page, in order, with `page` (counted from 1), `width` and `height` in points, `columns`, and `blocks`;
 * - each block has `type` (`paragraph`, `heading`, `list_item`, `table`, `figure`, `header`, `footer`), `column` (from 0), `bbox`
 *   (`[left, top, right, bottom]` as page fractions from the top-left corner), `text` (lines joined by a space), and `lines`, one per
 *   line with its `text`, `bold` and `bbox`;
 * - a heading has `level` (1 to 3); a list item has `level` (from 0) and `ordered`; a table has `rows`, an array of arrays of cell text.
 *
 * Headers and footers are kept with their type, so a reader can skip them. Pictures are not in the JSON; a figure has its box and its text.
 */
object StructuredJson {
    const val SCHEMA = "openscanner.structured-text"
    const val VERSION = 1

    private val PRETTY = Json { prettyPrint = true }

    fun write(document: OfficeDocument): String {
        val root = JsonObject(
            mapOf(
                "schema" to JsonPrimitive(SCHEMA),
                "version" to JsonPrimitive(VERSION),
                "title" to JsonPrimitive(document.title),
                "language" to JsonPrimitive(document.language),
                "created" to JsonPrimitive(document.created),
                "pageCount" to JsonPrimitive(document.pages.size),
                "pages" to JsonArray(document.pages.map { page(it) }),
            ),
        )
        return PRETTY.encodeToString(JsonObject.serializer(), root) + "\n"
    }

    private fun page(page: OfficePage): JsonElement = JsonObject(
        mapOf(
            "page" to JsonPrimitive(page.index + 1),
            "width" to JsonPrimitive(page.widthPt),
            "height" to JsonPrimitive(page.heightPt),
            "columns" to JsonPrimitive(page.layout.columns),
            "blocks" to JsonArray(page.layout.blocks.map { block(it) }),
        ),
    )

    private fun block(block: LayoutBlock): JsonElement {
        val entries = LinkedHashMap<String, JsonElement>()
        entries["type"] = JsonPrimitive(typeName(block.kind))
        entries["column"] = JsonPrimitive(block.column)
        val box = block.box ?: boundsOf(block.lines.map { LayoutBox(it.left, it.top, it.right, it.bottom) })
        entries["bbox"] = bbox(box)
        when (block.kind) {
            BlockKind.HEADING -> {
                entries["level"] = JsonPrimitive(OfficeText.headingLevel(block.level))
            }

            BlockKind.LIST_ITEM -> {
                entries["level"] = JsonPrimitive(OfficeText.listLevel(block.level))
                entries["ordered"] = JsonPrimitive(OfficeText.isOrdered(block))
            }

            BlockKind.TABLE -> {
                entries["rows"] = JsonArray(
                    block.rows.map { row -> JsonArray(row.map { JsonPrimitive(it) }) },
                )
            }

            else -> {
                Unit
            }
        }
        entries["text"] = JsonPrimitive(OfficeText.plainText(block))
        entries["lines"] = JsonArray(
            block.lines.map { line ->
                JsonObject(
                    mapOf(
                        "text" to JsonPrimitive(line.text),
                        "bold" to JsonPrimitive(line.bold),
                        "bbox" to bbox(LayoutBox(line.left, line.top, line.right, line.bottom)),
                    ),
                )
            },
        )
        return JsonObject(entries)
    }

    private fun bbox(box: LayoutBox): JsonElement = JsonArray(
        listOf(JsonPrimitive(box.left), JsonPrimitive(box.top), JsonPrimitive(box.right), JsonPrimitive(box.bottom)),
    )

    private fun boundsOf(boxes: List<LayoutBox>): LayoutBox =
        if (boxes.isEmpty()) {
            LayoutBox(0f, 0f, 0f, 0f)
        } else {
            LayoutBox(
                left = boxes.minOf { it.left },
                top = boxes.minOf { it.top },
                right = boxes.maxOf { it.right },
                bottom = boxes.maxOf { it.bottom },
            )
        }

    private fun typeName(kind: BlockKind): String = when (kind) {
        BlockKind.PARAGRAPH -> "paragraph"
        BlockKind.HEADING -> "heading"
        BlockKind.LIST_ITEM -> "list_item"
        BlockKind.TABLE -> "table"
        BlockKind.FIGURE -> "figure"
        BlockKind.HEADER -> "header"
        BlockKind.FOOTER -> "footer"
    }
}
