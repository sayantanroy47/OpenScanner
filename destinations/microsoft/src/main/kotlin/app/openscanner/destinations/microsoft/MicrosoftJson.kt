// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.microsoft

import app.openscanner.core.security.HttpReply
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Reading Microsoft's JSON replies without a schema per endpoint: every field this module reads is a string, a number
 * or a list
 * of strings.
 */
internal object MicrosoftJson {
    /** The reply as an object, or an empty one when it is not JSON (a proxy's HTML error page, an empty 202). */
    fun objectOf(reply: HttpReply): JsonObject =
        runCatching { Json.parseToJsonElement(reply.text) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap())

    fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

    /** Graph sends some int64 values, such as `size`, as numbers and some as strings; this reads either form. */
    fun JsonObject.long(name: String): Long? = string(name)?.toLongOrNull()

    fun JsonObject.array(name: String): JsonArray? = this[name] as? JsonArray

    fun JsonObject.obj(name: String): JsonObject? = this[name] as? JsonObject

    /** The `value` list of a Graph collection reply, as objects. Anything else in it is skipped. */
    fun collectionOf(reply: HttpReply): List<JsonObject> =
        objectOf(reply).array("value").orEmpty().mapNotNull { it as? JsonObject }

    /** The quick XOR hash an item reports under `file.hashes`, when the item is a file. */
    fun quickXorHashOf(item: JsonObject): String? = item.obj("file")?.obj("hashes")?.string("quickXorHash")

    /** `Retry-After` in seconds, as milliseconds. An HTTP-date form is ignored and the queue's own backoff applies. */
    fun retryAfterMillis(reply: HttpReply): Long? =
        reply.header("Retry-After")?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.times(MILLIS_PER_SECOND)

    /**
     * The first `start` of Graph's `nextExpectedRanges` (`"262144-"`), or null when the list is absent or unreadable.
     */
    fun nextExpectedOffset(reply: HttpReply): Long? {
        val first = objectOf(reply).array("nextExpectedRanges")?.firstOrNull() as? JsonPrimitive ?: return null
        return first.content.substringBefore('-').toLongOrNull()
    }

    /** The `uploadUrl` of an upload session reply. */
    fun uploadUrlOf(reply: HttpReply): String? = objectOf(reply).string("uploadUrl")

    /** A JSON string value, quoted and escaped, for a request body built by hand. */
    fun quote(value: String): String = buildString {
        append('"')
        for (char in value) {
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (char < ' ') append(String.format("\\u%04x", char.code)) else append(char)
            }
        }
        append('"')
    }

    private const val MILLIS_PER_SECOND = 1_000L
}
