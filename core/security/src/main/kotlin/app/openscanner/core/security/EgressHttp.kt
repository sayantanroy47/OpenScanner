// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * A request body that knows its length and writes itself when the connection is ready (FR-SND-006).
 *
 * The length is declared up front, so the connection streams the body without buffering a whole document in memory, and a
 * file that changed size under the upload fails rather than sending the wrong number of bytes.
 */
class HttpBody(
    val contentType: String,
    val length: Long,
    val write: (OutputStream) -> Unit,
) {
    companion object {
        /** A body held in memory: JSON, a multipart preamble, a small file. */
        fun bytes(contentType: String, bytes: ByteArray): HttpBody =
            HttpBody(contentType, bytes.size.toLong()) { out -> out.write(bytes) }

        /**
         * `length` bytes of [file] starting at [offset]: one chunk of a resumable upload, or a whole small file.
         *
         * Reads through a [RandomAccessFile], so a multi-gigabyte document is never loaded at once.
         */
        fun fileRange(contentType: String, file: File, offset: Long, length: Long): HttpBody =
            HttpBody(contentType, length) { out ->
                RandomAccessFile(file, "r").use { input ->
                    input.seek(offset)
                    val buffer = ByteArray(BUFFER_BYTES)
                    var left = length
                    while (left > 0) {
                        val read = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                        if (read < 0) throw IOException("The file is shorter than the upload expects")
                        out.write(buffer, 0, read)
                        left -= read
                    }
                }
            }

        private const val BUFFER_BYTES = 64 * 1024
    }
}

/** One request, as the caller describes it. Headers are sent as given; the ledger never records them. */
class HttpCall(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: HttpBody? = null,
    /**
     * True only for a call that may safely reach the server twice, such as a token request. Its small body is buffered so a 401's error
     * body can be read, and a buffered body is one the connection may send again by itself when the reply is lost. Every other body is
     * streamed, which the connection never resends: a resent upload would leave a second copy of the file at the destination.
     */
    val repeatable: Boolean = false,
)

/**
 * The reply to an [HttpCall].
 *
 * A non-2xx status is a reply, not a failure: the caller decides what 401, 403, 429 and 308 mean for its own protocol. Header
 * names are lower-cased, and a repeated header is joined with commas.
 */
class HttpReply(
    val code: Int,
    private val headers: Map<String, String>,
    val body: ByteArray,
) {
    val isSuccess: Boolean get() = code in 200..299

    val text: String get() = body.toString(Charsets.UTF_8)

    fun header(name: String): String? = headers[name.lowercase()]
}

/**
 * Sends one HTTP request through [EgressClient] (NFR-PRIV-001).
 *
 * This is the only place outside the downloader that opens a connection, so every request a destination makes is in the
 * ledger, and its byte counts are what the socket actually moved. TLS only, and redirects are not followed: a 3xx comes back
 * to the caller, which knows whether the new address is one it trusts.
 *
 * A request the person has not consented to is never opened: [EgressResult.Blocked] comes back, and the caller reports it.
 */
class EgressHttp(
    private val egress: EgressClient,
    /** True in the app. Tests turn it off for a loopback server, and nothing else does. */
    private val requireTls: Boolean = true,
    private val connectTimeoutMillis: Int = CONNECT_TIMEOUT_MILLIS,
    private val readTimeoutMillis: Int = READ_TIMEOUT_MILLIS,
) {
    /**
     * Sends [call] for [purpose].
     *
     * @param maxReplyBytes the largest reply body accepted. Every reply a destination reads is JSON or a status, so the cap is
     *   small; a larger one is a failure, not a truncated answer.
     */
    suspend fun send(
        purpose: EgressPurpose,
        call: HttpCall,
        maxReplyBytes: Int = DEFAULT_MAX_REPLY_BYTES,
        personApproved: Boolean = false,
    ): EgressResult<HttpReply> = egress.request(purpose, call.url, personApproved) { meter ->
        exchange(call, meter, maxReplyBytes)
    }

    private fun exchange(call: HttpCall, meter: EgressMeter, maxReplyBytes: Int): HttpReply {
        if (requireTls && !call.url.startsWith("https://", ignoreCase = true)) {
            throw SecurityException("Refusing a non-TLS address")
        }
        val connection = URL(call.url).openConnection() as HttpURLConnection
        try {
            if (requireTls && connection !is HttpsURLConnection) throw SecurityException("Not a TLS connection")
            connection.instanceFollowRedirects = false
            connection.connectTimeout = connectTimeoutMillis
            connection.readTimeout = readTimeoutMillis
            connection.requestMethod = call.method
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Accept-Encoding", "identity")
            call.headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            meter.addSent((call.url.length + REQUEST_OVERHEAD_BYTES).toLong())

            call.body?.let { body ->
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", body.contentType)
                // A body streams, so a document is never held in memory and is never sent twice. A small one of a repeatable call, such
                // as a token request, is buffered by the connection: in streaming mode HttpURLConnection does not read a 401 reply, so the
                // reply's error body (Google's `invalid_client`, which decides between a client-id problem and a sign-in problem) would
                // be lost. Buffering is not used for anything else, because a buffered body is resent when a reply is dropped.
                if (!call.repeatable || body.length > BUFFERED_BODY_BYTES) connection.setFixedLengthStreamingMode(body.length)
                CountingOutputStream(connection.outputStream, meter).use { body.write(it) }
            }

            val code = connection.responseCode
            val headers = connection.headerFields
                .filterKeys { it != null }
                .mapKeys { (name, _) -> name.lowercase() }
                .mapValues { (_, values) -> values.joinToString(",") }
            val stream = if (code in 200..399) connection.inputStream else connection.errorStream
            val body = stream?.use { readCapped(it, maxReplyBytes, meter) } ?: ByteArray(0)
            return HttpReply(code, headers, body)
        } finally {
            connection.disconnect()
        }
    }

    private fun readCapped(input: java.io.InputStream, limit: Int, meter: EgressMeter): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (true) {
            meter.ensureAllowed()
            val read = input.read(buffer)
            if (read < 0) break
            if (out.size() + read > limit) throw IOException("The reply is larger than $limit bytes")
            out.write(buffer, 0, read)
            meter.addReceived(read.toLong())
        }
        return out.toByteArray()
    }

    /** Counts the bytes a body writes, so the ledger's "sent" is what left the socket. */
    private class CountingOutputStream(
        private val delegate: OutputStream,
        private val meter: EgressMeter,
    ) : OutputStream() {
        override fun write(b: Int) {
            delegate.write(b)
            meter.addSent(1)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            meter.ensureAllowed()
            delegate.write(b, off, len)
            meter.addSent(len.toLong())
        }

        override fun flush() = delegate.flush()

        override fun close() = delegate.close()
    }

    companion object {
        const val CONNECT_TIMEOUT_MILLIS = 15_000
        const val READ_TIMEOUT_MILLIS = 60_000
        const val DEFAULT_MAX_REPLY_BYTES = 4 * 1024 * 1024
        const val REQUEST_OVERHEAD_BYTES = 200
        const val USER_AGENT = "OpenScanner"

        /** The largest body the connection buffers rather than streams: forms and JSON, never a document. */
        const val BUFFERED_BODY_BYTES = 64L * 1024
    }
}
