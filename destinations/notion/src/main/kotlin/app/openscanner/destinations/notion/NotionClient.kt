// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.notion

import app.openscanner.core.security.EgressHttp
import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.security.EgressResult
import app.openscanner.core.security.HttpBody
import app.openscanner.core.security.HttpCall
import app.openscanner.core.security.HttpReply
import app.openscanner.feature.sendto.api.ReasonKeys
import app.openscanner.feature.sendto.api.UploadResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** What one step of an upload produced: the value it needs for the next step, or the result the whole upload stops with. */
internal sealed interface Outcome<out T> {
    data class Value<out T>(val value: T) : Outcome<T>

    data class Stop(val result: UploadResult) : Outcome<Nothing>
}

/**
 * Notion's REST API, as much of it as this destination uses (FR-SND-014).
 *
 * Every request goes through [EgressHttp], so it is in the egress ledger, and carries the integration token in `Authorization`.
 * The token is never written to a log or to a reply the person sees. Notion's API version is pinned here: the endpoints and
 * shapes below are the ones documented for [NOTION_VERSION].
 */
internal class NotionClient(
    private val http: EgressHttp,
    private val apiBase: String = API_BASE,
) {
    /** One request. A body is either [json] (serialised) or a ready [body] (a file part). */
    suspend fun send(
        purpose: EgressPurpose,
        token: String,
        method: String,
        path: String,
        query: Map<String, String> = emptyMap(),
        json: JsonObject? = null,
        body: HttpBody? = null,
    ): EgressResult<HttpReply> {
        val headers = mapOf(
            "Authorization" to "Bearer $token",
            "Notion-Version" to NOTION_VERSION,
            "Accept" to "application/json",
        )
        val payload = body ?: json?.let { HttpBody.bytes(JSON_TYPE, it.toString().toByteArray(Charsets.UTF_8)) }
        val url = apiBase + path + queryString(query)
        return http.send(purpose, HttpCall(method = method, url = url, headers = headers, body = payload))
    }

    /** [send] as a step of an upload: a success is handed on as its JSON object, anything else stops the upload. */
    suspend fun step(
        purpose: EgressPurpose,
        token: String,
        method: String,
        path: String,
        query: Map<String, String> = emptyMap(),
        json: JsonObject? = null,
    ): Outcome<JsonObject> = settle(send(purpose, token, method, path, query, json)) { reply ->
        if (reply.isSuccess) Outcome.Value(objectOf(reply)) else Outcome.Stop(failureFor(reply))
    }

    companion object {
        const val API_BASE = "https://api.notion.com/v1"

        /** The version the request and reply shapes in this file are documented for (checked 2026-10-19). */
        const val NOTION_VERSION = "2026-03-11"
        const val JSON_TYPE = "application/json; charset=utf-8"

        /** Notion's single-part upload limit. Larger files are sent in parts. */
        const val SINGLE_PART_MAX_BYTES = 20L * 1024 * 1024

        /** Parts of a multi-part upload: each is between 5 and 20 MiB, except the last (Notion's guide recommends 10 MiB). */
        const val PART_BYTES = 10L * 1024 * 1024
    }
}

/** Turns an egress result into the step's outcome: a request the person did not allow, or one that never got a reply, stops it. */
internal fun <T> settle(sent: EgressResult<HttpReply>, onReply: (HttpReply) -> Outcome<T>): Outcome<T> = when (sent) {
    is EgressResult.Blocked -> Outcome.Stop(UploadResult.Failed(ReasonKeys.EGRESS_BLOCKED))
    is EgressResult.Failed -> Outcome.Stop(UploadResult.Retry(NotionReasons.NETWORK))
    is EgressResult.Sent -> onReply(sent.value)
}

/**
 * What a refusal means for the queue. Notion's documented codes: 401 is a bad token, 429 is rate limiting (its `Retry-After`
 * is used when it sends one), 403 and 404 are a page the integration cannot see, 400 is a request it will not take, and a
 * server error is retried.
 */
internal fun failureFor(reply: HttpReply): UploadResult = when (reply.code) {
    HTTP_UNAUTHORIZED -> UploadResult.NeedsSignIn
    HTTP_TOO_MANY_REQUESTS -> UploadResult.Retry(NotionReasons.RATE_LIMITED, retryAfterMillis(reply))
    HTTP_FORBIDDEN, HTTP_NOT_FOUND -> UploadResult.Failed(NotionReasons.PAGE_NOT_SHARED)
    HTTP_BAD_REQUEST -> UploadResult.Failed(NotionReasons.REJECTED)
    HTTP_CONFLICT -> UploadResult.Retry(NotionReasons.UNAVAILABLE, retryAfterMillis(reply))
    in HTTP_SERVER_ERROR..HTTP_MAX -> UploadResult.Retry(NotionReasons.UNAVAILABLE, retryAfterMillis(reply))
    else -> UploadResult.Failed(NotionReasons.REFUSED)
}

/** `Retry-After` in seconds, as milliseconds. A date form is ignored, and the queue's own backoff applies. */
internal fun retryAfterMillis(reply: HttpReply): Long? =
    reply.header("Retry-After")?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.times(MILLIS_PER_SECOND)

/** The reply as a JSON object, or an empty one when it is not JSON (a proxy's page, an empty reply). */
internal fun objectOf(reply: HttpReply): JsonObject =
    runCatching { Json.parseToJsonElement(reply.text) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap())

internal fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

internal fun JsonObject.obj(name: String): JsonObject? = this[name] as? JsonObject

internal fun JsonObject.array(name: String): JsonArray? = this[name] as? JsonArray

internal fun JsonObject.bool(name: String): Boolean? = (this[name] as? JsonPrimitive)?.booleanOrNull

/** `a=b&c=d`, percent-encoded, or the empty string for no parameters. */
internal fun queryString(params: Map<String, String>): String =
    if (params.isEmpty()) "" else "?" + params.entries.joinToString("&") { (key, value) -> percentEncode(key) + "=" + percentEncode(value) }

/** RFC 3986 percent-encoding of UTF-8 bytes. Unreserved characters stay as they are, and a space is `%20`, never `+`. */
internal fun percentEncode(value: String): String {
    val out = StringBuilder()
    for (byte in value.toByteArray(Charsets.UTF_8)) {
        val code = byte.toInt() and 0xff
        val c = code.toChar()
        if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-' || c == '.' || c == '_' || c == '~') {
            out.append(c)
        } else {
            out.append('%').append("%02X".format(code))
        }
    }
    return out.toString()
}

private const val HTTP_BAD_REQUEST = 400
private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_FORBIDDEN = 403
private const val HTTP_NOT_FOUND = 404
private const val HTTP_CONFLICT = 409
private const val HTTP_TOO_MANY_REQUESTS = 429
private const val HTTP_SERVER_ERROR = 500
private const val HTTP_MAX = 599
private const val MILLIS_PER_SECOND = 1_000L
