// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.slack

import app.openscanner.core.security.EgressHttp
import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.security.EgressResult
import app.openscanner.core.security.HttpBody
import app.openscanner.core.security.HttpCall
import app.openscanner.core.security.HttpReply
import app.openscanner.feature.sendto.api.ReasonKeys
import app.openscanner.feature.sendto.api.UploadResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import java.io.File

/** What one Slack Web API call answered. */
internal sealed interface Answer {
    /** `ok: true`. The reply's JSON. */
    class Ok(val json: JsonObject) : Answer

    /** `ok: false`, or an HTTP error: the error string Slack gave (or `http_<code>`), and the wait it asked for. */
    class Refused(val error: String, val status: Int, val retryAfterMillis: Long?) : Answer

    /** The call never got an answer: the person did not allow it, or the network failed. */
    class Unreached(val result: UploadResult) : Answer
}

/**
 * Slack's Web API, as much of it as the upload uses (FR-SND-014).
 *
 * Every call is a POST of form fields to `https://slack.com/api/<method>` with the bot token in `Authorization`, through
 * [EgressHttp], so it is in the ledger. Slack answers an error with HTTP 200 and `ok: false`; both forms are read here, so the
 * caller sees one [Answer] type.
 *
 * The bytes of a file go to the `upload_url` Slack returns. That URL is accepted only on Slack's own file host ([uploadHosts]), so
 * a reply that points anywhere else cannot make the app send the file elsewhere.
 */
internal class SlackClient(
    private val http: EgressHttp,
    private val apiBase: String = API_BASE,
    val uploadHosts: Set<String> = setOf(FILE_HOST),
    val uploadScheme: String = "https",
) {
    /** One POST of form fields, with the bot token. */
    suspend fun call(purpose: EgressPurpose, token: String, method: String, form: Map<String, String>): Answer =
        answer(http.send(purpose, post(token, method, form)))

    /** One GET with query parameters, with the bot token (`conversations.info` is documented as a GET). */
    suspend fun query(purpose: EgressPurpose, token: String, method: String, params: Map<String, String>): Answer {
        val url = apiBase + "/" + method + formString(params).let { if (it.isEmpty()) "" else "?$it" }
        val call = HttpCall(method = "GET", url = url, headers = authorized(token))
        return answer(http.send(purpose, call))
    }

    /** The raw bytes of [file] to a URL Slack returned for them, after the URL is checked. */
    suspend fun sendBytes(purpose: EgressPurpose, target: String, mimeType: String, file: File): EgressResult<HttpReply> {
        val call = HttpCall(
            method = "POST",
            url = target,
            body = HttpBody.fileRange(mimeType, file, 0, file.length()),
        )
        return http.send(purpose, call)
    }

    /** Whether [url] names a host this client may send file bytes to: the configured scheme and one of [uploadHosts], exactly. */
    fun trusts(url: String): Boolean = isTrustedUpload(url, uploadHosts, uploadScheme)

    private fun post(token: String, method: String, form: Map<String, String>): HttpCall {
        val body = formString(form).toByteArray(Charsets.UTF_8)
        return HttpCall(
            method = "POST",
            url = "$apiBase/$method",
            headers = authorized(token),
            body = HttpBody(FORM_TYPE, body.size.toLong()) { out -> out.write(body) },
        )
    }

    private fun authorized(token: String): Map<String, String> = mapOf(
        "Authorization" to "Bearer $token",
        "Accept" to "application/json",
    )

    private fun answer(sent: EgressResult<HttpReply>): Answer = when (sent) {
        is EgressResult.Blocked -> {
            Answer.Unreached(UploadResult.Failed(ReasonKeys.EGRESS_BLOCKED))
        }

        is EgressResult.Failed -> {
            Answer.Unreached(UploadResult.Retry(SlackReasons.NETWORK))
        }

        is EgressResult.Sent -> {
            val reply = sent.value
            val json = objectOf(reply)
            val error = json.string("error")
            when {
                reply.code == HTTP_TOO_MANY_REQUESTS -> Answer.Refused(error ?: "ratelimited", reply.code, retryAfterMillis(reply))
                (json["ok"] as? JsonPrimitive)?.booleanOrNull == true -> Answer.Ok(json)
                else -> Answer.Refused(error ?: "http_${reply.code}", reply.code, retryAfterMillis(reply))
            }
        }
    }

    companion object {
        const val API_BASE = "https://slack.com/api"
        const val FILE_HOST = "files.slack.com"
        const val FORM_TYPE = "application/x-www-form-urlencoded; charset=utf-8"
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private const val MILLIS_PER_SECOND = 1_000L

        /** `a=b&c=d`, percent-encoded, in the order given. */
        internal fun formString(params: Map<String, String>): String =
            params.entries.joinToString("&") { (key, value) -> percentEncode(key) + "=" + percentEncode(value) }
    }
}

/**
 * Whether [url] is an address on one of [hosts] with [scheme]. The host is read exactly: a host that only starts with a trusted one
 * (`files.slack.com.example`), or a user part before it (`files.slack.com@example`), is not trusted.
 */
internal fun isTrustedUpload(url: String, hosts: Set<String>, scheme: String): Boolean {
    val prefix = "$scheme://"
    if (!url.startsWith(prefix, ignoreCase = true)) return false
    val authority = url.substring(prefix.length).substringBefore('/').substringBefore('?').substringBefore('#')
    return authority.lowercase() in hosts.map { it.lowercase() }
}

/** Slack's error strings, mapped to what the queue does (Slack's documented `ok: false` errors). */
internal object SlackErrors {
    /** The token is no longer valid for this workspace. The person connects again. */
    val SIGN_IN = setOf("invalid_auth", "not_authed", "token_revoked", "token_expired", "account_inactive")
    private val TRANSIENT = setOf("ratelimited", "request_timeout", "service_unavailable", "internal_error", "fatal_error")

    /** The queue's result for a refused call. Anything this app does not name is logged by its error string and failed. */
    fun result(error: String, status: Int, retryAfterMillis: Long?, log: (String) -> Unit): UploadResult = when {
        error in SIGN_IN -> {
            UploadResult.NeedsSignIn
        }

        error == "ratelimited" || status == HTTP_TOO_MANY_REQUESTS -> {
            UploadResult.Retry(SlackReasons.RATE_LIMITED, retryAfterMillis)
        }

        error in TRANSIENT || status >= HTTP_SERVER_ERROR -> {
            UploadResult.Retry(SlackReasons.UNAVAILABLE, retryAfterMillis)
        }

        error == "missing_scope" -> {
            UploadResult.Failed(SlackReasons.MISSING_SCOPE)
        }

        error == "not_in_channel" || error == "channel_not_found" -> {
            UploadResult.Failed(SlackReasons.CHANNEL)
        }

        error == "storage_limit_reached" -> {
            UploadResult.Failed(SlackReasons.STORAGE_FULL)
        }

        error == "file_upload_size_restricted" || error == "file_type_not_allowed" -> {
            UploadResult.Failed(SlackReasons.REJECTED)
        }

        else -> {
            log("Slack refused the upload: $error")
            UploadResult.Failed(SlackReasons.REFUSED)
        }
    }

    private const val HTTP_TOO_MANY_REQUESTS = 429
    private const val HTTP_SERVER_ERROR = 500
}

/** The reply's JSON object, or an empty one when it is not JSON. */
internal fun objectOf(reply: HttpReply): JsonObject =
    runCatching { Json.parseToJsonElement(reply.text) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap())

internal fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

internal fun JsonObject.obj(name: String): JsonObject? = this[name] as? JsonObject

/** The `Retry-After` header in seconds, as milliseconds. */
internal fun retryAfterMillis(reply: HttpReply): Long? =
    reply.header("Retry-After")?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.times(1_000L)

/** RFC 3986 percent-encoding of UTF-8 bytes; a space is `%20`. */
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
