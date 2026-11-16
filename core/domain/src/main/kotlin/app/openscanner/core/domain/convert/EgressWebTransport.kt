// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import app.openscanner.core.security.EgressHttp
import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.security.EgressResult
import app.openscanner.core.security.HttpCall
import java.net.URI

/**
 * The app's [WebTransport]: every request goes through [EgressHttp] as [EgressPurpose.WEB_PAGE_IMPORT], approved by the person (FR-CNV-011).
 *
 * The approval is passed for each request, because the person typed the address and tapped to import it. So the request reaches the egress
 * log with its destination and byte counts, and it is not made from a background job, which cannot pass that approval.
 *
 * [EgressHttp] does not follow a redirect, so this does: each hop is a request of its own, with the same approval,
 * and a hop must be https. A page that moved from one address to another is the page the person asked for; a redirect
 * to a plain address is not followed.
 */
class EgressWebTransport(
    private val http: EgressHttp,
) : WebTransport {
    override suspend fun get(url: String, accept: String, maxBytes: Int): WebReply {
        var address = url
        repeat(MAX_REDIRECTS + 1) {
            val reply = when (
                val result = http.send(
                    purpose = EgressPurpose.WEB_PAGE_IMPORT,
                    call = HttpCall("GET", address, headers = mapOf("Accept" to accept)),
                    maxReplyBytes = maxBytes,
                    personApproved = true,
                )
            ) {
                is EgressResult.Sent -> result.value
                is EgressResult.Blocked -> return WebReply.Refused
                is EgressResult.Failed -> return WebReply.Failed(result.cause.javaClass.simpleName)
            }
            if (reply.code !in REDIRECT_CODES) {
                return if (reply.isSuccess) {
                    WebReply.Ok(reply.body, reply.header("content-type") ?: "", finalUrl = address)
                } else {
                    WebReply.Failed("HTTP ${reply.code}")
                }
            }
            address = redirectTarget(address, reply.header("location")) ?: return WebReply.Failed("HTTP ${reply.code}")
        }
        return WebReply.Failed("too many redirects")
    }

    private companion object {
        /** The redirects a GET may be sent through; 300 and 304 do not name a new address. */
        val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

        /** Enough for the shortened and canonical addresses a page is reached through; a longer chain is not a page. */
        const val MAX_REDIRECTS = 5
    }
}

/** Where a redirect's `Location` points, as an absolute https address, or null when it names none or a plain-http one. */
private fun redirectTarget(from: String, location: String?): String? {
    val target = location?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val next = runCatching { URI(from).resolve(target).toString() }.getOrNull() ?: return null
    return next.takeIf { it.startsWith("https://", ignoreCase = true) }
}
