// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import app.openscanner.core.security.EgressHttp
import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.security.EgressResult
import app.openscanner.core.security.HttpCall

/**
 * The app's [WebTransport]: every request goes through [EgressHttp] as [EgressPurpose.WEB_PAGE_IMPORT], approved by the person (FR-CNV-011).
 *
 * The approval is passed for each request, because the person typed the address and tapped to import it. So the request reaches the egress
 * log with its destination and byte counts, and it is not made from a background job, which cannot pass that approval.
 */
class EgressWebTransport(
    private val http: EgressHttp,
) : WebTransport {
    override suspend fun get(url: String, accept: String, maxBytes: Int): WebReply =
        when (val result = http.send(
            purpose = EgressPurpose.WEB_PAGE_IMPORT,
            call = HttpCall("GET", url, headers = mapOf("Accept" to accept)),
            maxReplyBytes = maxBytes,
            personApproved = true,
        )) {
            is EgressResult.Sent -> {
                val reply = result.value
                if (reply.isSuccess) {
                    WebReply.Ok(reply.body, reply.header("content-type") ?: "")
                } else {
                    WebReply.Failed("HTTP ${reply.code}")
                }
            }

            is EgressResult.Blocked -> WebReply.Refused
            is EgressResult.Failed -> WebReply.Failed(result.cause.javaClass.simpleName)
        }
}
