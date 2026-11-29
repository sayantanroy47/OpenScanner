// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.notion

import app.openscanner.core.model.findAllIn

/**
 * A Notion page id, from a page link or as typed (FR-SND-014).
 *
 * A link ends in the page's 32-digit hex id, after a slug and a dash (`https://www.notion.so/Receipts-0123…abcd?pvs=4`), or it is
 * the id itself, with or without dashes. Notion takes both forms, and this returns the dashed lower-case form.
 */
internal object NotionIds {
    private val HEX_ID = Regex("(?<![0-9a-fA-F])[0-9a-fA-F]{32}(?![0-9a-fA-F])")
    private val DASHED_ID = Regex(
        "(?<![0-9a-fA-F])[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}(?![0-9a-fA-F])",
    )

    /** The page id in [text] as a dashed lower-case UUID, or null when the text carries none. The query and fragment are ignored. */
    fun pageIdOf(text: String): String? {
        val path = text.trim().substringBefore('?').substringBefore('#')
        DASHED_ID.findAllIn(path).lastOrNull()?.let { return it.value.lowercase() }
        val hex = HEX_ID.findAllIn(path).lastOrNull()?.value?.lowercase() ?: return null
        return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20)}"
    }

    /** Two ids are the same when they differ only in dashes and case. */
    fun same(a: String, b: String): Boolean = a.replace("-", "").equals(b.replace("-", ""), ignoreCase = true)
}
