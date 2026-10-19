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

    private suspend fun <T> listing(url: String, read: (JsonObject) -> T?): Browse<T> {
        val exchange = graph.send(EgressPurpose.DESTINATION_UPLOAD) { token ->
            HttpCall(method = "GET", url = url, headers = graph.authorized(token))
        }
        return when (exchange) {
            is GraphExchange.Stop -> Browse.Stopped(exchange.result)
            is GraphExchange.Lost -> Browse.Stopped(UploadResult.Retry(MicrosoftReasons.NETWORK))
            is GraphExchange.Reply -> if (exchange.reply.isSuccess) {
                Browse.Items(MicrosoftJson.collectionOf(exchange.reply).mapNotNull(read))
            } else {
                Browse.Stopped(graph.failureFor(exchange.reply))
            }
        }
    }

    private fun pick(obj: JsonObject, nameKey: String): MicrosoftPick? {
        val id = obj.string("id") ?: return null
        val name = obj.string(nameKey) ?: obj.string("name") ?: return null
        return MicrosoftPick(id, name)
    }
}
