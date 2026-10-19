// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.microsoft

/**
 * Percent-encoding for query strings, form bodies and the segments of a Graph item path (RFC 3986).
 *
 * Written here rather than taken from the JDK's URL encoder: every connection stays in `core:security`, and
 * `android.net.Uri`
 * would tie the OAuth code to Robolectric in tests. Everything outside the unreserved set is encoded, so a space is
 * `%20`, which
 * a query string, a form body and a path segment all accept.
 */
internal object UrlCodec {
    private const val UNRESERVED = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
    private const val HEX = "0123456789ABCDEF"

    fun encode(value: String): String = buildString {
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val unsigned = byte.toInt() and 0xFF
            val char = unsigned.toChar()
            if (unsigned < 0x80 && char in UNRESERVED) {
                append(char)
            } else {
                append('%').append(HEX[unsigned shr 4]).append(HEX[unsigned and 0x0F])
            }
        }
    }

    /** `a=1&b=2`, in the order given. */
    fun form(parameters: List<Pair<String, String>>): String =
        parameters.joinToString("&") { (name, value) -> encode(name) + "=" + encode(value) }

    /** [base] with [parameters] appended as its query. */
    fun url(base: String, parameters: List<Pair<String, String>>): String =
        if (parameters.isEmpty()) base else base + (if ('?' in base) "&" else "?") + form(parameters)

    /** Decodes `%XX` and `+`. A malformed escape is kept as written rather than guessed at. */
    fun decode(value: String): String {
        val bytes = java.io.ByteArrayOutputStream(value.length)
        var index = 0
        while (index < value.length) {
            val char = value[index]
            when {
                char == '+' -> {
                    bytes.write(' '.code)
                    index++
                }

                char == '%' && index + 2 < value.length &&
                    hex(value[index + 1]) >= 0 && hex(value[index + 2]) >= 0 -> {
                    bytes.write(hex(value[index + 1]) * 16 + hex(value[index + 2]))
                    index += 3
                }

                else -> {
                    // A character outside ASCII arrives unescaped from a lenient sender; keep a surrogate pair
                    // together.
                    val width = if (char.isHighSurrogate() && index + 1 < value.length) 2 else 1
                    val encoded = value.substring(index, index + width).toByteArray(Charsets.UTF_8)
                    bytes.write(encoded, 0, encoded.size)
                    index += width
                }
            }
        }
        return bytes.toString(Charsets.UTF_8.name())
    }

    /** The query parameters of [uri], first value wins. A fragment is ignored; a URI with no query has none. */
    fun queryOf(uri: String): Map<String, String> {
        val query = uri.substringBefore('#').substringAfter('?', missingDelimiterValue = "")
        if (query.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        query.split('&').filter { it.isNotEmpty() }.forEach { pair ->
            val name = decode(pair.substringBefore('='))
            val value = decode(pair.substringAfter('=', missingDelimiterValue = ""))
            result.putIfAbsent(name, value)
        }
        return result
    }

    private fun hex(char: Char): Int = HEX.indexOf(char.uppercaseChar())
}
