// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.notion

import app.openscanner.core.security.EgressPurpose
import app.openscanner.feature.sendto.api.UploadResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.time.Instant

/**
 * The pages a send makes under the parent page: one page per document, found again on a retry (FR-SND-014, NFR-REL-003).
 *
 * Notion has no content hash to look up, so the duplicate check is the title and the creator: a child page with the same title,
 * made by this integration within [DUPLICATE_WINDOW_MILLIS], is the send that already happened, and it is reported as stored.
 */
internal class NotionPages(
    private val client: NotionClient,
    private val now: () -> Long,
) {
    /** The id of a page this integration made under [parent] with [title] in the last day, or null when there is none. */
    suspend fun recent(token: String, parent: String, title: String, botId: String): Outcome<String?> {
        var cursor: String? = null
        for (page in 0 until MAX_LISTING_PAGES) {
            val query = HashMap<String, String>()
            query["page_size"] = LISTING_PAGE_SIZE.toString()
            cursor?.let { query["start_cursor"] = it }
            val listing = when (val step = client.step(EgressPurpose.DESTINATION_UPLOAD, token, "GET", "/blocks/$parent/children", query)) {
                is Outcome.Value -> step.value
                is Outcome.Stop -> return Outcome.Stop(step.result)
            }
            for (item in listing.array("results").orEmpty()) {
                val block = item as? JsonObject ?: continue
                if (block.string("type") != "child_page") continue
                if (block.obj("child_page")?.string("title") != title) continue
                val creator = block.obj("created_by")?.string("id") ?: continue
                if (!NotionIds.same(creator, botId)) continue
                val created = block.string("created_time")?.let(::epochMillisOf) ?: continue
                if (now() - created < DUPLICATE_WINDOW_MILLIS) {
                    block.string("id")?.let { return Outcome.Value(it) }
                }
            }
            if (listing.bool("has_more") != true) break
            cursor = listing.string("next_cursor") ?: break
        }
        return Outcome.Value(null)
    }

    /** Creates the page with its first children; Notion takes at most [NotionBlocks.MAX_CHILDREN] in one request. */
    suspend fun create(token: String, parent: String, title: String, children: List<JsonObject>): Outcome<String> {
        val body = buildJsonObject {
            putJsonObject("parent") {
                put("type", "page_id")
                put("page_id", parent)
            }
            putJsonObject("properties") {
                putJsonObject("title") {
                    putJsonArray("title") { add(NotionBlocks.richText(title)) }
                }
            }
            putJsonArray("children") {
                for (child in children) add(child)
            }
        }
        return when (val step = client.step(EgressPurpose.DESTINATION_UPLOAD, token, "POST", "/pages", json = body)) {
            is Outcome.Stop -> Outcome.Stop(step.result)
            is Outcome.Value -> {
                val id = step.value.string("id")
                if (id == null) Outcome.Stop(UploadResult.Retry(NotionReasons.BAD_REPLY)) else Outcome.Value(id)
            }
        }
    }

    private fun epochMillisOf(text: String): Long? = runCatching { Instant.parse(text).toEpochMilliseconds() }.getOrNull()

    companion object {
        const val DUPLICATE_WINDOW_MILLIS = 24L * 60 * 60 * 1000
        private const val LISTING_PAGE_SIZE = 100
        private const val MAX_LISTING_PAGES = 20
    }
}
