// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.box

import app.openscanner.core.security.HttpReply
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Reading Box's JSON replies without a schema per endpoint: every field this module reads is a string or a number.
 */
internal object BoxJson {
    /** The reply as an object, or an empty one when it is not JSON (a proxy's HTML error page, an empty 202). */
    fun objectOf(reply: HttpReply): JsonObject =
        runCatching { Json.parseToJsonElement(reply.text) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap())

    fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

    /** Box sends sizes as JSON numbers; a string holding one is read too. */
    fun JsonObject.long(name: String): Long? = string(name)?.toLongOrNull()

    fun JsonObject.obj(name: String): JsonObject? = this[name] as? JsonObject

    fun JsonObject.array(name: String): JsonArray? = this[name] as? JsonArray

    /** The first entry of a `{"entries": [...]}` reply, which is how Box returns the file or folder it created. */
    fun firstEntry(reply: HttpReply): JsonObject? = objectOf(reply).array("entries")?.firstOrNull() as? JsonObject

    /**
     * The item already holding a name, from a 409 `item_name_in_use` reply: `context_info.conflicts`, which Box sends as an object
     * or, for some endpoints, as a list. Null when the reply carries none.
     */
    fun conflictOf(reply: HttpReply): JsonObject? {
        val conflicts = objectOf(reply).obj("context_info")?.get("conflicts") ?: return null
        return when (conflicts) {
            is JsonObject -> conflicts
            is JsonArray -> conflicts.firstOrNull() as? JsonObject
            else -> null
        }
    }

    /** The Box error code of a reply, such as `item_name_in_use` or `storage_limit_exceeded`. Empty when there is none. */
    fun errorCode(reply: HttpReply): String = objectOf(reply).string("code").orEmpty()

    /** `Retry-After` in seconds, as milliseconds. An HTTP-date form is ignored and the queue's own backoff applies. */
    fun retryAfterMillis(reply: HttpReply): Long? =
        reply.header("Retry-After")?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.times(MILLIS_PER_SECOND)

    private const val MILLIS_PER_SECOND = 1_000L
}
