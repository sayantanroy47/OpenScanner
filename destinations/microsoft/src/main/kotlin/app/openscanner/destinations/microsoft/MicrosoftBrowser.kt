// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.microsoft

import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.security.HttpCall
import app.openscanner.destinations.microsoft.MicrosoftJson.string
import app.openscanner.feature.sendto.api.UploadResult
import kotlinx.serialization.json.JsonObject

/** What a picker's listing came to: the items, or the result that stopped it, which the picker words. */
internal sealed interface Browse<out T> {
    class Items<T>(val items: List<T>) : Browse<T>

    class Stopped(val result: UploadResult) : Browse<Nothing>
}

/**
 * The lists the pickers show, read from Graph (FR-SND-009, FR-SND-014): sites matching a search, the document libraries
 * of a site,
 * and the OneNote sections of the person's notebooks. A picker's choice is kept by [MicrosoftChoices], not here.
 */
internal class MicrosoftBrowser(private val graph: MicrosoftGraph) {
    /** Sites whose name or content matches [query] (`GET /sites?search=`). */
    suspend fun sites(query: String): Browse<MicrosoftPick> = listing(
        url = UrlCodec.url("${graph.base}/sites", listOf("search" to query)),
    ) { obj -> pick(obj, nameKey = "displayName") }

    /**
     * The document libraries of [siteId] (`GET /sites/{id}/drives`). Each library's id is the drive id uploads address.
     */
    suspend fun libraries(siteId: String): Browse<MicrosoftPick> =
        listing(url = "${graph.base}/sites/${UrlCodec.encode(siteId)}/drives") { obj -> pick(obj, nameKey = "name") }

    /** The person's OneNote sections (`GET /me/onenote/sections`). */
    suspend fun sections(): Browse<MicrosoftPick> = listing(
        url = UrlCodec.url("${graph.base}/me/onenote/sections", listOf("\$select" to "id,displayName")),
    ) { obj -> pick(obj, nameKey = "displayName") }

    /**
     * Every page of a listing, following `@odata.nextLink` so a long list is not cut at its first page, and the site or library or section
     * the person wants is in it. The pages are bounded, so a listing that never ends cannot hold the picker forever.
     */
    private suspend fun <T> listing(url: String, read: (JsonObject) -> T?): Browse<T> {
        val items = mutableListOf<T>()
        var next: String? = url
        var pages = 0
        while (next != null && pages < MAX_PAGES) {
            val target = next
            pages++
            val exchange = graph.send(EgressPurpose.DESTINATION_UPLOAD) { token ->
                HttpCall(method = "GET", url = target, headers = graph.authorized(token))
            }
            when (exchange) {
                is GraphExchange.Stop -> {
                    return Browse.Stopped(exchange.result)
                }

                is GraphExchange.Lost -> {
                    return Browse.Stopped(UploadResult.Retry(MicrosoftReasons.NETWORK))
                }

                is GraphExchange.Reply -> {
                    if (!exchange.reply.isSuccess) return Browse.Stopped(graph.failureFor(exchange.reply))
                    items += MicrosoftJson.collectionOf(exchange.reply).mapNotNull(read)
                    // The next page is followed only on Graph's own address: the sign-in's bearer token is sent to it.
                    next = MicrosoftJson.objectOf(exchange.reply).string("@odata.nextLink")?.takeIf { it.startsWith(graph.base) }
                }
            }
        }
        return Browse.Items(items)
    }

    private fun pick(obj: JsonObject, nameKey: String): MicrosoftPick? {
        val id = obj.string("id") ?: return null
        val name = obj.string(nameKey) ?: obj.string("name") ?: return null
        return MicrosoftPick(id, name)
    }
}

/** The most pages one picker listing reads: far more than a person scrolls through, and a bound on a listing that never ends. */
private const val MAX_PAGES = 10
