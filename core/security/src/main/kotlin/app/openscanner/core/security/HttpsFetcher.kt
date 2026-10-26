// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * The only code in the app that opens a socket (NFR-PRIV-001, M1 1.9-01).
 *
 * Every call goes through [EgressClient.request], which refuses it without consent and records what it moved; this class
 * only moves the bytes, and reports every one of them to the [EgressMeter] it is given so the ledger's counts are true.
 *
 * Three rules, each a decision:
 *
 * - **TLS only.** A URL that is not `https` is refused ([requireTls]), and so is a redirect that leads to a URL that is
 *   not: a server cannot talk the client down to cleartext. Tests turn the rule off for a loopback server and nothing
 *   else does.
 * - **Resumable.** A download that stops - a dropped connection, a killed process - leaves a `.part` file, and the next
 *   attempt asks the server for the rest with a `Range` header. A server that ignores it and sends the whole file is
 *   handled by starting that file again, so a resume can only save bytes, never corrupt a file.
 * - **Mirrors are couriers.** A file is tried at each of its URLs in turn; which one answered does not matter, because
 *   the caller checks the file's hash afterwards.
 */
class HttpsFetcher(
    private val requireTls: Boolean = true,
    private val connectTimeoutMillis: Int = CONNECT_TIMEOUT_MILLIS,
    private val readTimeoutMillis: Int = READ_TIMEOUT_MILLIS,
) {
    /**
     * Downloads one file into [part], continuing it if it is already partly there.
     *
     * @param expectedBytes the size the catalogue promised, so a response that claims more is abandoned early
     * @param onProgress the part's size so far, after every block
     * @throws IOException when no URL could supply the file
     */
    suspend fun download(
        urls: List<String>,
        part: File,
        expectedBytes: Long,
        meter: EgressMeter,
        onProgress: (Long) -> Unit = {},
    ) {
        var last: Exception? = null
        for (url in urls) {
            try {
                fetch(url, part, expectedBytes, meter, onProgress)
                return
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (e: IOException) {
                last = e
            } catch (e: SecurityException) {
                last = e
            }
        }
        throw IOException("No source could supply ${part.name}", last)
    }

    private suspend fun fetch(
        url: String,
        part: File,
        expectedBytes: Long,
        meter: EgressMeter,
        onProgress: (Long) -> Unit,
    ) {
        var have = if (part.isFile) part.length() else 0L
        if (have > expectedBytes) {
            part.delete()
            have = 0L
        }
        if (have == expectedBytes && expectedBytes > 0) return

        val connection = open(url, have, meter)
        try {
            val code = connection.responseCode
            when {
                code == HttpURLConnection.HTTP_PARTIAL -> {
                    Unit
                }

                code == HttpURLConnection.HTTP_OK -> {
                    // The server sent the whole file, not the rest of it; keep nothing of the old part.
                    if (have > 0) part.delete()
                    have = 0L
                }

                code == HTTP_RANGE_NOT_SATISFIABLE -> {
                    // The part is not a prefix of what the server has. Start the file again.
                    part.delete()
                    throw IOException("The partial file did not match the server's; restarting")
                }

                else -> {
                    throw IOException("HTTP $code for ${connection.url.host}")
                }
            }
            val announced = connection.contentLengthLong
            if (announced > 0 && have + announced > expectedBytes + SLACK_BYTES) {
                throw IOException("The server's file is larger than the catalogue says")
            }
            part.parentFile?.mkdirs()
            RandomAccessFile(part, "rw").use { out ->
                out.seek(have)
                out.setLength(have)
                connection.inputStream.use { input ->
                    val buffer = ByteArray(BUFFER_BYTES)
                    var total = have
                    var reported = have
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        meter.ensureAllowed()
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        meter.addReceived(read.toLong())
                        total += read
                        if (total >
                            expectedBytes + SLACK_BYTES
                        )
                            throw IOException("More bytes than the catalogue promised")
                        // Reported every [PROGRESS_STEP_BYTES], not every piece: a caller that records progress (WorkManager writes
                        // it to its database) did that some 1,600 times for 100 MB.
                        if (total - reported >= PROGRESS_STEP_BYTES || total >= expectedBytes) {
                            reported = total
                            onProgress(total)
                        }
                    }
                    if (reported != total) onProgress(total)
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    /** Opens [url], following redirects by hand so none of them can leave TLS. */
    private fun open(start: String, resumeFrom: Long, meter: EgressMeter): HttpURLConnection {
        var url = start
        repeat(MAX_REDIRECTS + 1) {
            if (requireTls && !url.startsWith("https://", ignoreCase = true)) {
                throw SecurityException("Refusing a non-TLS address")
            }
            // Every host the download tries is named to the ledger, mirror or redirect alike, before the connection is made.
            meter.connectingTo(URL(url).host)
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = connectTimeoutMillis
            connection.readTimeout = readTimeoutMillis
            connection.requestMethod = "GET"
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (resumeFrom > 0) connection.setRequestProperty("Range", "bytes=$resumeFrom-")
            if (requireTls && connection !is HttpsURLConnection) throw SecurityException("Not a TLS connection")
            meter.addSent((url.length + REQUEST_OVERHEAD_BYTES).toLong())
            val code = connection.responseCode
            if (code in REDIRECTS) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (location.isNullOrBlank()) throw IOException("A redirect with no destination")
                url = URL(URL(url), location).toString()
                return@repeat
            }
            return connection
        }
        throw IOException("Too many redirects")
    }

    private companion object {
        const val CONNECT_TIMEOUT_MILLIS = 15_000
        const val READ_TIMEOUT_MILLIS = 30_000
        const val MAX_REDIRECTS = 5
        const val BUFFER_BYTES = 64 * 1024

        /** How many bytes are received between two progress reports. */
        const val PROGRESS_STEP_BYTES = 1L shl 20
        const val SLACK_BYTES = 4_096L
        const val REQUEST_OVERHEAD_BYTES = 120
        const val HTTP_RANGE_NOT_SATISFIABLE = 416
        const val USER_AGENT = "OpenScanner"
        val REDIRECTS = setOf(301, 302, 303, 307, 308)
    }
}
