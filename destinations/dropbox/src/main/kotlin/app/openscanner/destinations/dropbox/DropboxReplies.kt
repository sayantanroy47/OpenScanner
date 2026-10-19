// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.dropbox

import app.openscanner.core.security.HttpReply
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Reading Dropbox's JSON replies without a schema per endpoint: every field this module reads is a string or a number.
 */
internal object DropboxJson {
    /** The reply as an object, or an empty one when it is not JSON (a proxy's HTML error page, an empty 200). */
    fun objectOf(reply: HttpReply): JsonObject =
        runCatching { Json.parseToJsonElement(reply.text) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap())

    fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

    /** Dropbox sends integers as JSON numbers; a string holding one is read too. */
    fun JsonObject.long(name: String): Long? = string(name)?.toLongOrNull()

    fun JsonObject.obj(name: String): JsonObject? = this[name] as? JsonObject

    /**
     * Dropbox's one-line description of an error, such as `path/conflict/file/...` or `incorrect_offset/...`. Empty when the
     * reply carries none.
     */
    fun errorSummary(reply: HttpReply): String = objectOf(reply).string("error_summary").orEmpty()

    /** The offset an upload session is really at, from an `incorrect_offset` error (`error.correct_offset`). */
    fun correctOffset(reply: HttpReply): Long? = objectOf(reply).obj("error")?.long("correct_offset")

    /** `Retry-After` in seconds, as milliseconds. An HTTP-date form is ignored and the queue's own backoff applies. */
    fun retryAfterMillis(reply: HttpReply): Long? =
        reply.header("Retry-After")?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.times(MILLIS_PER_SECOND)

    private const val MILLIS_PER_SECOND = 1_000L
}
