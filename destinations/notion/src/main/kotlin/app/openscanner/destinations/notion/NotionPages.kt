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
 * A child page with the same title, made by this integration within [DUPLICATE_WINDOW_MILLIS], is a candidate only: the send that
 * already happened is the candidate whose content holds the file's reference (see [NotionBlocks.referenceOf]). A second document
 * with the same title and other content is another page.
 */
internal class NotionPages(
    private val client: NotionClient,
    private val now: () -> Long,
) {
    /**
     * The id of the page that is this send, under [parent]: a page of [title] that this integration made in the last 30 days and whose
     * content holds [reference]. With a null [reference] (a Skip policy) the first such page of that title is the send. Null when
     * there is none.
     */
    suspend fun recent(token: String, parent: String, title: String, botId: String, reference: String?): Outcome<String?> {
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
                    val id = block.string("id") ?: continue
                    if (reference == null) return Outcome.Value(id)
                    when (val held = holdsReference(token, id, reference)) {
                        is Outcome.Stop -> return Outcome.Stop(held.result)
                        is Outcome.Value -> if (held.value) return Outcome.Value(id)
                    }
                }
            }
            if (listing.bool("has_more") != true) break
            cursor = listing.string("next_cursor") ?: break
        }
        return Outcome.Value(null)
    }

    /** Whether the page [page] holds [reference] among its first content blocks, where the file's reference is written. */
    private suspend fun holdsReference(token: String, page: String, reference: String): Outcome<Boolean> {
        val query = HashMap<String, String>()
        query["page_size"] = REFERENCE_LOOKUP_SIZE.toString()
        val children = when (val step = client.step(EgressPurpose.DESTINATION_UPLOAD, token, "GET", "/blocks/$page/children", query)) {
            is Outcome.Value -> step.value
            is Outcome.Stop -> return Outcome.Stop(step.result)
        }
        return Outcome.Value(children.array("results").orEmpty().any { it.toString().contains(reference) })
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
            is Outcome.Stop -> {
                Outcome.Stop(step.result)
            }

            is Outcome.Value -> {
                val id = step.value.string("id")
                if (id == null) Outcome.Stop(UploadResult.Retry(NotionReasons.BAD_REPLY)) else Outcome.Value(id)
            }
        }
    }

    private fun epochMillisOf(text: String): Long? = runCatching { Instant.parse(text).toEpochMilliseconds() }.getOrNull()

    companion object {
        /**
         * How far back a page of the same title is looked at. Long enough that a retry after a lost reply, which the queue spaces out
         * over hours, still finds its page; the search is narrowed by title, so the window costs little.
         */
        const val DUPLICATE_WINDOW_MILLIS = 30L * 24 * 60 * 60 * 1000

        /** The first content blocks a reference is looked for in: the file, then the reference, so a small page is enough. */
        private const val REFERENCE_LOOKUP_SIZE = 20
        private const val LISTING_PAGE_SIZE = 100
        private const val MAX_LISTING_PAGES = 20
    }
}
