// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security.lan

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * One request the transfer server read (FR-SND-016): the request line, the headers and, for the PIN form alone, a body of at most
 * [LanHttp.MAX_BODY_BYTES].
 *
 * Header names are lower-cased. [bytesRead] is every byte the request took on the socket, which the ledger records.
 */
internal class LanRequest(
    val method: String,
    val target: String,
    private val headers: Map<String, String>,
    val body: ByteArray,
    val bytesRead: Long,
) {
    /** The target without its query: the server never reads a query. */
    val path: String get() = target.substringBefore('?')

    fun header(name: String): String? = headers[name.lowercase()]

    /** The value of the cookie called [name], or null. */
    fun cookie(name: String): String? =
        header("cookie")
            ?.split(';')
            ?.map { it.trim() }
            ?.firstOrNull { it.substringBefore('=') == name }
            ?.substringAfter('=', missingDelimiterValue = "")
            ?.takeIf { it.isNotEmpty() }

    /** The fields of an `application/x-www-form-urlencoded` body. A body of another type has none. */
    fun form(): Map<String, String> {
        val type = header("content-type")?.substringBefore(';')?.trim()?.lowercase()
        if (type != FORM_TYPE || body.isEmpty()) return emptyMap()
        return body.toString(Charsets.US_ASCII)
            .split('&')
            .filter { it.isNotEmpty() }
            .associate { pair -> decode(pair.substringBefore('=')) to decode(pair.substringAfter('=', missingDelimiterValue = "")) }
    }

    private fun decode(text: String): String {
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '+' -> {
                    out.write(' '.code)
                    i++
                }

                c == '%' && i + 2 < text.length -> {
                    val digits = text.substring(i + 1, i + 3)
                    val value = if (digits.all { it.isLetterOrDigit() }) digits.toIntOrNull(HEX) else null
                    if (value == null) out.write(c.code) else out.write(value)
                    i += if (value == null) 1 else 3
                }

                else -> {
                    out.write(c.code and 0xFF)
                    i++
                }
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private companion object {
        const val FORM_TYPE = "application/x-www-form-urlencoded"
        const val HEX = 16
    }
}

/** A request the server refuses with [status] before it is handled: too long, malformed, or carrying a body it does not take. */
internal class LanHttpException(val status: Int, message: String, val bytesRead: Long) : IOException(message)

/**
 * The smallest HTTP/1.1 the transfer server needs, and the limits that keep a hostile peer from making it hold memory (FR-SND-016).
 *
 * A request line longer than [MAX_REQUEST_LINE] is answered 414; headers past [MAX_HEADER_BYTES] in total, or more than
 * [MAX_HEADERS] of them, 431. A body is read only when the caller says the method and path take one (the PIN form), and only up to
 * [MAX_BODY_BYTES]; any other body is 413, and `Transfer-Encoding` is 501, so nothing is ever read without a known, small length.
 * Every connection closes after one response, so there is no pipelining to get wrong.
 */
internal object LanHttp {
    const val MAX_REQUEST_LINE = 2 * 1024
    const val MAX_HEADER_BYTES = 8 * 1024
    const val MAX_HEADERS = 64
    const val MAX_BODY_BYTES = 1024

    private val METHOD = Regex("[A-Z]{1,16}")
    private val TOKEN = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")

    /**
     * Reads one request from [input].
     *
     * @param takesBody true for the one method and path whose body is read.
     * @throws LanHttpException for a request the server answers with an error status.
     * @throws IOException when the peer closes or stops sending; there is nothing to answer.
     */
    fun read(input: InputStream, takesBody: (method: String, path: String) -> Boolean): LanRequest {
        val counter = intArrayOf(0)
        val requestLine = readLine(input, counter, MAX_REQUEST_LINE, URI_TOO_LONG)
        val parts = requestLine.split(' ')
        if (parts.size != 3) throw LanHttpException(BAD_REQUEST, "Malformed request line", counter[0].toLong())
        val (method, target, version) = parts
        if (!METHOD.matches(method)) throw LanHttpException(BAD_REQUEST, "Malformed method", counter[0].toLong())
        if (!target.startsWith("/") || target.any { it.code !in PRINTABLE_FIRST..PRINTABLE_LAST }) {
            throw LanHttpException(BAD_REQUEST, "Malformed target", counter[0].toLong())
        }
        if (version != "HTTP/1.1" && version != "HTTP/1.0") {
            throw LanHttpException(VERSION_NOT_SUPPORTED, "Unsupported version", counter[0].toLong())
        }

        val headers = LinkedHashMap<String, String>()
        var count = 0
        while (true) {
            val left = MAX_HEADER_BYTES - counter[0]
            if (left <= 0) throw LanHttpException(HEADERS_TOO_LARGE, "Headers too large", counter[0].toLong())
            val line = readLine(input, counter, left, HEADERS_TOO_LARGE)
            if (line.isEmpty()) break
            if (++count > MAX_HEADERS) throw LanHttpException(HEADERS_TOO_LARGE, "Too many headers", counter[0].toLong())
            if (line[0] == ' ' || line[0] == '\t') throw LanHttpException(BAD_REQUEST, "Folded header", counter[0].toLong())
            val colon = line.indexOf(':')
            val name = if (colon > 0) line.substring(0, colon) else ""
            if (!TOKEN.matches(name)) throw LanHttpException(BAD_REQUEST, "Malformed header", counter[0].toLong())
            val key = name.lowercase()
            val value = line.substring(colon + 1).trim()
            val previous = headers[key]
            if (key == "content-length" && previous != null && previous != value) {
                throw LanHttpException(BAD_REQUEST, "Conflicting lengths", counter[0].toLong())
            }
            // A repeated Cookie header is joined with the separator cookies use, so the session cookie is still found after another one.
            headers[key] = when {
                previous == null || key == "content-length" -> value
                key == "cookie" -> "$previous; $value"
                else -> "$previous, $value"
            }
        }

        if (headers.containsKey("transfer-encoding")) {
            throw LanHttpException(NOT_IMPLEMENTED, "Transfer-Encoding is not accepted", counter[0].toLong())
        }
        val length = headers["content-length"]?.let { text ->
            text.toLongOrNull()?.takeIf { it >= 0 && text.all(Char::isDigit) }
                ?: throw LanHttpException(BAD_REQUEST, "Malformed length", counter[0].toLong())
        } ?: 0L
        val path = target.substringBefore('?')
        if (length > 0 && (!takesBody(method, path) || length > MAX_BODY_BYTES)) {
            throw LanHttpException(PAYLOAD_TOO_LARGE, "Body not accepted", counter[0].toLong())
        }
        val body = ByteArray(length.toInt())
        var filled = 0
        while (filled < body.size) {
            val read = input.read(body, filled, body.size - filled)
            if (read < 0) throw IOException("The peer closed mid-body")
            filled += read
        }
        return LanRequest(method, target, headers, body, (counter[0] + body.size).toLong())
    }

    /**
     * One line, without its CR LF (a bare LF is accepted too). More than [limit] bytes before the line ends is [tooLongStatus].
     * Only ASCII is meaningful in a request line or a header the server reads; anything else is kept as Latin-1 and fails a check.
     */
    private fun readLine(input: InputStream, counter: IntArray, limit: Int, tooLongStatus: Int): String {
        val line = StringBuilder()
        var taken = 0
        while (true) {
            val b = input.read()
            if (b < 0) throw IOException("The peer closed before the request ended")
            counter[0]++
            taken++
            if (b == LF) {
                if (line.isNotEmpty() && line[line.length - 1] == '\r') line.setLength(line.length - 1)
                return line.toString()
            }
            if (taken > limit) throw LanHttpException(tooLongStatus, "Line too long", counter[0].toLong())
            line.append(b.toChar())
        }
    }

    /** Writes a status line and [headers], then the blank line. Values are the server's own; none comes from the request. */
    fun writeHead(out: OutputStream, status: Int, headers: List<Pair<String, String>>) {
        val head = StringBuilder()
        head.append("HTTP/1.1 ").append(status).append(' ').append(reason(status)).append("\r\n")
        headers.forEach { (name, value) -> head.append(name).append(": ").append(value).append("\r\n") }
        head.append("\r\n")
        out.write(head.toString().toByteArray(Charsets.ISO_8859_1))
    }

    fun reason(status: Int): String = when (status) {
        OK -> "OK"
        SEE_OTHER -> "See Other"
        BAD_REQUEST -> "Bad Request"
        UNAUTHORIZED -> "Unauthorized"
        FORBIDDEN -> "Forbidden"
        NOT_FOUND -> "Not Found"
        METHOD_NOT_ALLOWED -> "Method Not Allowed"
        GONE -> "Gone"
        PAYLOAD_TOO_LARGE -> "Payload Too Large"
        URI_TOO_LONG -> "URI Too Long"
        MISDIRECTED -> "Misdirected Request"
        HEADERS_TOO_LARGE -> "Request Header Fields Too Large"
        NOT_IMPLEMENTED -> "Not Implemented"
        SERVICE_UNAVAILABLE -> "Service Unavailable"
        VERSION_NOT_SUPPORTED -> "HTTP Version Not Supported"
        else -> "Error"
    }

    const val OK = 200
    const val SEE_OTHER = 303
    const val BAD_REQUEST = 400
    const val UNAUTHORIZED = 401
    const val FORBIDDEN = 403
    const val NOT_FOUND = 404
    const val METHOD_NOT_ALLOWED = 405
    const val GONE = 410
    const val PAYLOAD_TOO_LARGE = 413
    const val URI_TOO_LONG = 414
    const val MISDIRECTED = 421
    const val HEADERS_TOO_LARGE = 431
    const val NOT_IMPLEMENTED = 501
    const val SERVICE_UNAVAILABLE = 503
    const val VERSION_NOT_SUPPORTED = 505

    private const val LF = '\n'.code
    private const val PRINTABLE_FIRST = 0x21
    private const val PRINTABLE_LAST = 0x7E
}
