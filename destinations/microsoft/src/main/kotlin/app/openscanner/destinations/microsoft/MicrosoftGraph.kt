// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.microsoft

import app.openscanner.core.security.EgressHttp
import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.security.EgressResult
import app.openscanner.core.security.HttpCall
import app.openscanner.core.security.HttpReply
import app.openscanner.destinations.microsoft.MicrosoftJson.string
import app.openscanner.feature.sendto.api.UploadResult

/**
 * One Graph exchange as the callers see it: a reply (of any status), a request that never got one, or a stop that needs
 * no request.
 */
internal sealed interface GraphExchange {
    class Reply(val reply: HttpReply) : GraphExchange

    class Lost(val cause: Throwable) : GraphExchange

    class Stop(val result: UploadResult) : GraphExchange
}

/**
 * Microsoft Graph, as much of it as the three destinations and their pickers call (FR-SND-009, FR-SND-014).
 *
 * [send] adds the access token and handles a 401 the way Drive does: the token is refreshed once and the request tried
 * again, and a
 * second 401 means the sign-in no longer works. [raw] is for a request that carries its own authority, an upload
 * session's address,
 * which Microsoft issues pre-authenticated and which must not be sent a bearer token.
 *
 * Every request goes through [EgressHttp], so each one is in the egress ledger under the purpose its caller names.
 */
internal class MicrosoftGraph(
    private val http: EgressHttp,
    private val auth: MicrosoftAuth,
    /** The Graph base address, `https://graph.microsoft.com/v1.0` in the app. */
    val base: String,
) {
    /** Sends the call [build] makes with the current access token. */
    suspend fun send(purpose: EgressPurpose, build: (accessToken: String) -> HttpCall): GraphExchange {
        var forceRefresh = false
        var rejected: String? = null
        for (attempt in 1..2) {
            val token = when (val granted = auth.token(forceRefresh, rejected)) {
                is MicrosoftToken.Granted -> granted.value
                is MicrosoftToken.Refused -> return GraphExchange.Stop(granted.result)
            }
            when (val result = http.send(purpose, build(token))) {
                is EgressResult.Blocked -> {
                    return GraphExchange.Stop(UploadResult.Failed(MicrosoftReasons.EGRESS_BLOCKED))
                }

                is EgressResult.Failed -> {
                    return GraphExchange.Lost(result.cause)
                }

                is EgressResult.Sent -> {
                    if (result.value.code != HTTP_UNAUTHORIZED) return GraphExchange.Reply(result.value)
                }
            }
            forceRefresh = true
            rejected = token
        }
        return GraphExchange.Stop(UploadResult.NeedsSignIn)
    }

    /**
     * Sends [call] as it is: no bearer token is added, and the call's own headers are the only authority it carries.
     */
    suspend fun raw(purpose: EgressPurpose, call: HttpCall): GraphExchange =
        when (val result = http.send(purpose, call)) {
            is EgressResult.Blocked -> GraphExchange.Stop(UploadResult.Failed(MicrosoftReasons.EGRESS_BLOCKED))
            is EgressResult.Failed -> GraphExchange.Lost(result.cause)
            is EgressResult.Sent -> GraphExchange.Reply(result.value)
        }

    /** The account's sign-in name, `userPrincipalName` or `mail`, from `GET /me`. Null when Graph does not say. */
    suspend fun accountName(): String? {
        val exchange = send(EgressPurpose.DESTINATION_AUTH) { token ->
            HttpCall(
                method = "GET",
                url = UrlCodec.url("$base/me", listOf("\$select" to "userPrincipalName,mail")),
                headers = authorized(token),
            )
        }
        val reply = (exchange as? GraphExchange.Reply)?.reply ?: return null
        if (!reply.isSuccess) return null
        val json = MicrosoftJson.objectOf(reply)
        return json.string("userPrincipalName") ?: json.string("mail")
    }

    /**
     * What a refusal means for the queue, from Graph's status codes. A 401 never reaches here: [send] has already
     * refreshed for it.
     */
    fun failureFor(reply: HttpReply): UploadResult = when {
        reply.code == HTTP_INSUFFICIENT_STORAGE -> {
            UploadResult.Failed(MicrosoftReasons.STORAGE_FULL)
        }

        reply.code == HTTP_TOO_MANY_REQUESTS -> {
            UploadResult.Retry(MicrosoftReasons.RATE_LIMITED, MicrosoftJson.retryAfterMillis(reply))
        }

        reply.code >= HTTP_SERVER_ERROR -> {
            UploadResult.Retry(MicrosoftReasons.UNAVAILABLE, MicrosoftJson.retryAfterMillis(reply))
        }

        else -> {
            UploadResult.Failed(MicrosoftReasons.REFUSED)
        }
    }

    fun authorized(token: String): Map<String, String> =
        mapOf("Authorization" to "Bearer $token", "Accept" to "application/json")

    private companion object {
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_TOO_MANY_REQUESTS = 429
        const val HTTP_SERVER_ERROR = 500
        const val HTTP_INSUFFICIENT_STORAGE = 507
    }
}
