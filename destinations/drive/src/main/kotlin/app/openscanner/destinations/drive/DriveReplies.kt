// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.drive

import app.openscanner.core.security.HttpReply
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Reading Google's JSON replies without a schema per endpoint: every field this module reads is a string or a number.
 */
internal object DriveJson {
    /** The reply as an object, or an empty one when it is not JSON (a proxy's HTML error page, an empty 308). */
    fun objectOf(reply: HttpReply): JsonObject =
        runCatching { Json.parseToJsonElement(reply.text) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap())

    fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

    /** Drive sends int64 values such as `size` as strings; this reads either form. */
    fun JsonObject.long(name: String): Long? = string(name)?.toLongOrNull()

    fun JsonObject.array(name: String): JsonArray? = this[name] as? JsonArray

    /**
     * The `reason` values of a Drive error (`{"error":{"errors":[{"reason":"..."}]}}`), plus the newer
     * `details[].reason`, so a 403 can be told apart: a rate limit is retried, a full Drive is not.
     */
    fun errorReasons(reply: HttpReply): Set<String> {
        val error = objectOf(reply)["error"] as? JsonObject ?: return emptySet()
        val listed = error.array("errors").orEmpty().mapNotNull { (it as? JsonObject)?.string("reason") }
        val detailed = error.array("details").orEmpty().mapNotNull { (it as? JsonObject)?.string("reason") }
        return (listed + detailed).toSet()
    }

    /** `Retry-After` in seconds, as milliseconds. An HTTP-date form is ignored and the queue's own backoff applies. */
    fun retryAfterMillis(reply: HttpReply): Long? =
        reply.header("Retry-After")?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.times(MILLIS_PER_SECOND)

    private const val MILLIS_PER_SECOND = 1_000L
}
