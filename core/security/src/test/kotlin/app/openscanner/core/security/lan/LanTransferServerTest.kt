// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security.lan

import android.annotation.SuppressLint
import app.openscanner.core.security.EgressAuditLog
import app.openscanner.core.security.EgressEntry
import app.openscanner.core.security.EgressOutcome
import app.openscanner.core.security.EgressPurpose
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Collections
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * The transfer server on real sockets (FR-SND-016, M7 D9).
 *
 * Production refuses loopback; these tests build the server through its internal constructor with `loopbackForTests`, bound to
 * 127.0.0.1 with the subnet 127.0.0.0/8 (or /32 where a test needs a peer outside it). Every request is written by hand, so what
 * the server reads is exactly what a test sends, inside a TLS connection that trusts exactly the certificate whose fingerprint the
 * server reported, as a person comparing the phone's fingerprint with the browser's would.
 */
class LanTransferServerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val ledger = RecordingLedger()
    private var now = 1_000_000L
    private val stops = Collections.synchronizedList(mutableListOf<LanStopReason>())
    private val downloaded = Collections.synchronizedList(mutableListOf<String>())
    private val servers = mutableListOf<LanTransferServer>()

    /** The fingerprint the last started server reported; the test client trusts that certificate and no other. */
    private var fingerprint = ""

    private val events = object : LanServerEvents {
        override fun onDownloaded(offer: LanOffer, downloads: Int) {
            downloaded += offer.fileName
        }

        override fun onStopped(reason: LanStopReason) {
            stops += reason
        }
    }

    @After
    fun stopAll() {
        servers.forEach { it.stop() }
    }

    private fun server(
        offers: List<LanOffer> = listOf(offer("Lease", "Lease – März.pdf", ByteArray(100_000) { (it % 251).toByte() })),
        prefix: Int = 8,
    ): Pair<LanTransferServer, LanEndpoint> {
        val server = LanTransferServer(
            address = LanAddress.loopback(prefix),
            offers = offers,
            strings = testStrings(),
            auditLog = ledger,
            events = events,
            adbLoopback = false,
            clock = { now },
            random = SecureRandom(),
            // The clock thread is not what these tests exercise; they call checkExpiry() themselves.
            tickMillis = 3_600_000L,
            loopbackForTests = true,
        )
        servers += server
        val endpoint = server.start()
        fingerprint = endpoint.fingerprint
        return server to endpoint
    }

    private fun offer(title: String, name: String, bytes: ByteArray): LanOffer {
        val file = folder.newFile()
        file.writeBytes(bytes)
        return LanOffer(title = title, fileName = name, mimeType = "application/pdf", file = file, sizeLabel = "${bytes.size} B")
    }

    // ---------------------------------------------------------------- a hand-written client

    private class Reply(val status: Int, val headers: Map<String, String>, val body: ByteArray) {
        val text: String get() = body.toString(Charsets.UTF_8)

        fun header(name: String): String? = headers[name.lowercase()]
    }

    private fun send(port: Int, raw: String, localAddress: String? = null): Reply? =
        sendBytes(port, raw.toByteArray(Charsets.UTF_8), localAddress)

    private fun sendBytes(port: Int, raw: ByteArray, localAddress: String? = null): Reply? {
        Socket().use { socket ->
            if (localAddress != null) socket.bind(InetSocketAddress(InetAddress.getByName(localAddress), 0))
            socket.connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), CONNECT_TIMEOUT)
            socket.soTimeout = READ_TIMEOUT
            val bytes = try {
                val secure = pinnedClient().socketFactory.createSocket(socket, "127.0.0.1", port, true) as SSLSocket
                secure.startHandshake()
                secure.outputStream.write(raw)
                secure.outputStream.flush()
                // TLS 1.3 half-close, so the server's drain of an oversized request ends at once rather than at its timeout.
                runCatching { secure.shutdownOutput() }
                secure.inputStream.readBytes()
            } catch (reset: IOException) {
                ByteArray(0)
            }
            return parse(bytes)
        }
    }

    /** Plain TCP, as a browser that was given `http://` would send it. */
    private fun sendPlain(port: Int, raw: String): ByteArray {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), CONNECT_TIMEOUT)
            socket.soTimeout = READ_TIMEOUT
            return try {
                socket.getOutputStream().write(raw.toByteArray(Charsets.US_ASCII))
                socket.getOutputStream().flush()
                socket.getInputStream().readBytes()
            } catch (reset: IOException) {
                ByteArray(0)
            }
        }
    }

    /** A TLS client that trusts the one certificate whose SHA-256 is [fingerprint], and nothing else. */
    private fun pinnedClient(): SSLContext {
        val expected = fingerprint

        // The pin trusts exactly one certificate and rejects every other, so the platform's chain validation is not wanted here.
        @SuppressLint("CustomX509TrustManager")
        val pin = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) =
                throw CertificateException("Not a client")

            override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
                val actual = MessageDigest.getInstance("SHA-256").digest(chain.first().encoded)
                if (LanCertificate.hexPairs(actual) != expected) throw CertificateException("Not the phone's certificate")
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        return SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(pin), SecureRandom()) }
    }

    private fun parse(bytes: ByteArray): Reply? {
        val text = bytes.toString(Charsets.ISO_8859_1)
        val end = text.indexOf("\r\n\r\n")
        if (end < 0) return null
        val lines = text.substring(0, end).split("\r\n")
        val status = lines.first().split(' ')[1].toInt()
        val headers = lines.drop(1).associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        return Reply(status, headers, bytes.copyOfRange(end + 4, bytes.size))
    }

    private fun get(endpoint: LanEndpoint, path: String, cookie: String? = null, host: String = "127.0.0.1:${endpoint.port}"): Reply {
        val cookieLine = cookie?.let { "Cookie: $it\r\n" }.orEmpty()
        return requireNotNull(send(endpoint.port, "GET $path HTTP/1.1\r\nHost: $host\r\n$cookieLine\r\n"))
    }

    private fun login(endpoint: LanEndpoint, pin: String, origin: String? = null): Reply {
        val body = "pin=$pin"
        val originLine = origin?.let { "Origin: $it\r\n" }.orEmpty()
        return requireNotNull(
            send(
                endpoint.port,
                "POST /login HTTP/1.1\r\nHost: 127.0.0.1:${endpoint.port}\r\n$originLine" +
                    "Content-Type: application/x-www-form-urlencoded\r\nContent-Length: ${body.length}\r\n\r\n$body",
            ),
        )
    }

    /** Signs in and returns the cookie pair to send back. */
    private fun signIn(endpoint: LanEndpoint): String {
        val reply = login(endpoint, endpoint.pin)
        assertThat(reply.status).isEqualTo(303)
        return requireNotNull(reply.header("set-cookie")).substringBefore(';')
    }

    private fun wrongPin(endpoint: LanEndpoint): String = if (endpoint.pin == "000000") "111111" else "000000"

    private fun tokenOf(listPage: String): String =
        requireNotNull(Regex("/files/([0-9a-f]{32})").find(listPage)).groupValues[1]

    // ---------------------------------------------------------------- binding and peers

    @Test
    fun `production refuses to serve on loopback`() {
        val server = LanTransferServer.create(LanAddress.loopback(), emptyList(), testStrings(), ledger, events)
        servers += server

        val refused = runCatching { server.start() }.exceptionOrNull()

        assertThat(refused).isInstanceOf(IllegalArgumentException::class.java)
        assertThat(server.isRunning).isFalse()
    }

    @Test
    fun `a peer outside the subnet is closed before its request is read`() {
        // Bound to 127.0.0.1/32, so a client bound to 127.0.0.2 is "another network".
        val (_, endpoint) = server(prefix = 32)
        val outside = runCatching {
            Socket().use { it.bind(InetSocketAddress(InetAddress.getByName("127.0.0.2"), 0)) }
        }.isSuccess
        assumeTrue("This machine cannot bind 127.0.0.2", outside)

        val reply = send(endpoint.port, "GET / HTTP/1.1\r\nHost: 127.0.0.1:${endpoint.port}\r\n\r\n", localAddress = "127.0.0.2")

        assertThat(reply).isNull()
        val blocked = ledger.awaitEntry { it.outcome == EgressOutcome.BLOCKED }
        assertThat(blocked.purpose).isEqualTo(EgressPurpose.LOCAL_TRANSFER)
        assertThat(blocked.destination).startsWith("blocked:")
        assertThat(blocked.destination).doesNotContain("127.0.0.2")
    }

    @Test
    fun `a page that names another host is refused`() {
        val (_, endpoint) = server()

        assertThat(get(endpoint, "/", host = "evil.example").status).isEqualTo(421)
        assertThat(requireNotNull(send(endpoint.port, "GET / HTTP/1.1\r\n\r\n")).status).isEqualTo(421)
    }

    // ---------------------------------------------------------------- the PIN

    @Test
    fun `the PIN is six digits`() {
        val (server, endpoint) = server()

        assertThat(endpoint.pin).matches("[0-9]{6}")
        assertThat(server.pin).isEqualTo(endpoint.pin)
        assertThat(endpoint.url).isEqualTo("https://127.0.0.1:${endpoint.port}/")
    }

    // ---------------------------------------------------------------- TLS (A10-101)

    @Test
    fun `the server speaks TLS with the certificate whose fingerprint it reports`() {
        val (_, endpoint) = server()

        assertThat(endpoint.fingerprint).matches("([0-9A-F]{2}:){31}[0-9A-F]{2}")
        assertThat(get(endpoint, "/").status).isEqualTo(200)
    }

    @Test
    fun `a client that does not trust that certificate gets nothing`() {
        val (_, endpoint) = server()
        fingerprint = LanCertificate.hexPairs(ByteArray(32))

        assertThat(send(endpoint.port, "GET / HTTP/1.1\r\nHost: 127.0.0.1:${endpoint.port}\r\n\r\n")).isNull()
    }

    @Test
    fun `plain HTTP gets no page, and the server keeps running`() {
        val (server, endpoint) = server()

        val reply = sendPlain(endpoint.port, "GET / HTTP/1.1\r\nHost: 127.0.0.1:${endpoint.port}\r\n\r\n")

        assertThat(reply.toString(Charsets.ISO_8859_1)).doesNotContain("HTTP/1.1")
        assertThat(server.isRunning).isTrue()
        assertThat(get(endpoint, "/").status).isEqualTo(200)
    }

    @Test
    fun `each session has its own certificate`() {
        val (_, first) = server()
        val (_, second) = server()

        assertThat(second.fingerprint).isNotEqualTo(first.fingerprint)
    }

    @Test
    fun `without a session the browser gets the PIN form, and the right PIN gives a strict cookie`() {
        val (_, endpoint) = server()

        val first = get(endpoint, "/")
        assertThat(first.status).isEqualTo(200)
        assertThat(first.text).contains("action=\"/login\"")
        assertThat(first.text).doesNotContain("/files/")
        assertThat(first.header("content-security-policy")).startsWith("default-src 'none'")

        val reply = login(endpoint, endpoint.pin)
        assertThat(reply.status).isEqualTo(303)
        assertThat(reply.header("location")).isEqualTo("/")
        val cookie = requireNotNull(reply.header("set-cookie"))
        assertThat(cookie).containsMatch("^os_session=[0-9a-f]{32}; ")
        assertThat(cookie).contains("HttpOnly")
        assertThat(cookie).contains("SameSite=Strict")
        assertThat(cookie).contains("Secure")

        val list = get(endpoint, "/", cookie = cookie.substringBefore(';'))
        assertThat(list.text).contains("/files/")
        assertThat(list.text).contains("Lease")
    }

    @Test
    fun `a forged session or a login from another origin is refused`() {
        val (_, endpoint) = server()

        assertThat(get(endpoint, "/", cookie = "os_session=" + "a".repeat(32)).text).doesNotContain("/files/")
        assertThat(login(endpoint, endpoint.pin, origin = "http://evil.example").status).isEqualTo(403)
        // The page's own origin is https: the same address over http is another origin.
        assertThat(login(endpoint, endpoint.pin, origin = "http://127.0.0.1:${endpoint.port}").status).isEqualTo(403)
        assertThat(login(endpoint, endpoint.pin, origin = "https://127.0.0.1:${endpoint.port}").status).isEqualTo(303)
    }

    @Test
    fun `five wrong PINs stop the server and say why`() {
        val (server, endpoint) = server()

        repeat(4) {
            assertThat(login(endpoint, wrongPin(endpoint)).status).isEqualTo(401)
            assertThat(server.isRunning).isTrue()
        }
        assertThat(login(endpoint, wrongPin(endpoint)).status).isEqualTo(401)

        assertThat(server.isRunning).isFalse()
        assertThat(server.stoppedBecause).isEqualTo(LanStopReason.TOO_MANY_PINS)
        assertThat(stops).containsExactly(LanStopReason.TOO_MANY_PINS)
        // The right PIN no longer helps: nothing is listening.
        assertThat(runCatching { login(endpoint, endpoint.pin) }.getOrNull()).isNull()
    }

    @Test
    fun `a malformed PIN is not counted as a guess`() {
        val (server, endpoint) = server()

        repeat(6) { assertThat(login(endpoint, "12ab").status).isEqualTo(401) }

        assertThat(server.isRunning).isTrue()
        assertThat(login(endpoint, endpoint.pin).status).isEqualTo(303)
    }

    // ---------------------------------------------------------------- expiry

    @Test
    fun `ten idle minutes stop the server`() {
        val (server, _) = server()

        now += LanTransferServer.IDLE_LIMIT_MILLIS - 1
        server.checkExpiry()
        assertThat(server.isRunning).isTrue()

        now += 1
        server.checkExpiry()
        assertThat(server.isRunning).isFalse()
        assertThat(stops).containsExactly(LanStopReason.IDLE)
    }

    @Test
    fun `requests keep it alive, but not past the hour`() {
        val (server, endpoint) = server()

        repeat(11) {
            now += 5 * 60 * 1000L
            get(endpoint, "/")
            server.checkExpiry()
        }
        assertThat(server.isRunning).isTrue()

        now += 5 * 60 * 1000L
        server.checkExpiry()
        assertThat(server.isRunning).isFalse()
        assertThat(server.stoppedBecause).isEqualTo(LanStopReason.TIME_LIMIT)
    }

    // ---------------------------------------------------------------- downloads

    @Test
    fun `a download is the file's bytes with its headers`() {
        val bytes = ByteArray(300_000) { (it * 7 % 256).toByte() }
        val (server, endpoint) = server(offers = listOf(offer("Lease", "Lease – März.pdf", bytes)))
        val cookie = signIn(endpoint)
        val token = tokenOf(get(endpoint, "/", cookie = cookie).text)

        val reply = get(endpoint, "/files/$token", cookie = cookie)

        assertThat(reply.status).isEqualTo(200)
        assertThat(reply.body).isEqualTo(bytes)
        assertThat(reply.header("content-type")).isEqualTo("application/pdf")
        assertThat(reply.header("content-length")).isEqualTo(bytes.size.toString())
        assertThat(reply.header("content-disposition"))
            .isEqualTo("attachment; filename=\"Lease _ M_rz.pdf\"; filename*=UTF-8''Lease%20%E2%80%93%20M%C3%A4rz.pdf")
        assertThat(reply.header("cache-control")).isEqualTo("no-store")
        assertThat(server.downloads).isEqualTo(1)
        assertThat(downloaded).containsExactly("Lease – März.pdf")
    }

    @Test
    fun `a file is reached by its token alone`() {
        val (_, endpoint) = server()
        val cookie = signIn(endpoint)
        val token = tokenOf(get(endpoint, "/", cookie = cookie).text)

        listOf(
            "/files/../../etc/passwd",
            "/files/%2e%2e%2f%2e%2e%2fetc%2fpasswd",
            "/files/$token/../$token",
            "/files/${token.uppercase()}",
            "/files/${token}0",
            "/files/Lease%20%E2%80%93%20M%C3%A4rz.pdf",
            "/files/",
        ).forEach { path ->
            assertThat(get(endpoint, path, cookie = cookie).status).isEqualTo(404)
        }
        // Without a session, even the right token sends the browser to the PIN form.
        val anonymous = get(endpoint, "/files/$token")
        assertThat(anonymous.status).isEqualTo(303)
        assertThat(anonymous.body).isEmpty()
    }

    @Test
    fun `a title is escaped on the list page`() {
        val (_, endpoint) = server(offers = listOf(offer("<script>alert(1)</script>", "x.pdf", ByteArray(10))))
        val cookie = signIn(endpoint)

        val page = get(endpoint, "/", cookie = cookie).text

        assertThat(page).doesNotContain("<script>")
        assertThat(page).contains("&lt;script&gt;alert(1)&lt;/script&gt;")
    }

    @Test
    fun `signing out ends the session`() {
        val (_, endpoint) = server()
        val cookie = signIn(endpoint)

        val out = get(endpoint, "/logout", cookie = cookie)

        assertThat(out.header("set-cookie")).contains("Max-Age=0")
        assertThat(get(endpoint, "/", cookie = cookie).text).doesNotContain("/files/")
    }

    // ---------------------------------------------------------------- limits

    @Test
    fun `an oversized header block is 431 and an oversized request line 414`() {
        val (server, endpoint) = server()

        val big = "GET / HTTP/1.1\r\nHost: 127.0.0.1:${endpoint.port}\r\nX-Big: ${"b".repeat(9 * 1024)}\r\n\r\n"
        assertThat(requireNotNull(send(endpoint.port, big)).status).isEqualTo(431)

        val long = "GET /${"a".repeat(3 * 1024)} HTTP/1.1\r\nHost: 127.0.0.1:${endpoint.port}\r\n\r\n"
        assertThat(requireNotNull(send(endpoint.port, long)).status).isEqualTo(414)

        assertThat(server.isRunning).isTrue()
    }

    @Test
    fun `a body is accepted only by the PIN form, and only a small one`() {
        val (_, endpoint) = server()
        val host = "Host: 127.0.0.1:${endpoint.port}\r\n"

        val elsewhere = send(endpoint.port, "POST / HTTP/1.1\r\n${host}Content-Length: 5\r\n\r\nhello")
        assertThat(requireNotNull(elsewhere).status).isEqualTo(413)

        val huge = "pin=" + "1".repeat(2000)
        val tooBig = send(
            endpoint.port,
            "POST /login HTTP/1.1\r\n${host}Content-Type: application/x-www-form-urlencoded\r\nContent-Length: ${huge.length}\r\n\r\n$huge",
        )
        assertThat(requireNotNull(tooBig).status).isEqualTo(413)

        assertThat(requireNotNull(send(endpoint.port, "DELETE / HTTP/1.1\r\n$host\r\n")).status).isEqualTo(405)
    }

    // ---------------------------------------------------------------- the ledger and stopping

    @Test
    fun `every answered request is a LOCAL_TRANSFER row with its bytes`() {
        val (_, endpoint) = server()

        val cookie = signIn(endpoint)
        get(endpoint, "/", cookie = cookie)

        val rows = ledger.snapshot().filter { it.outcome == EgressOutcome.ALLOWED }
        assertThat(rows).hasSize(2)
        rows.forEach { row ->
            assertThat(row.purpose).isEqualTo(EgressPurpose.LOCAL_TRANSFER)
            assertThat(row.destination).isEqualTo("lan:127.0.0.1")
            assertThat(row.bytesSent).isGreaterThan(0L)
            assertThat(row.bytesReceived).isGreaterThan(0L)
        }
    }

    @Test
    fun `a download's row counts the file`() {
        val bytes = ByteArray(200_000)
        val (_, endpoint) = server(offers = listOf(offer("A", "a.pdf", bytes)))
        val cookie = signIn(endpoint)
        val token = tokenOf(get(endpoint, "/", cookie = cookie).text)

        get(endpoint, "/files/$token", cookie = cookie)

        val last = ledger.snapshot().last()
        assertThat(last.bytesSent).isGreaterThan(bytes.size.toLong())
        assertThat(last.outcome).isEqualTo(EgressOutcome.ALLOWED)
    }

    @Test
    fun `stop closes the socket and refuses new connections`() {
        val (server, endpoint) = server()
        assertThat(get(endpoint, "/").status).isEqualTo(200)

        server.stop()
        server.stop()

        assertThat(server.isRunning).isFalse()
        assertThat(stops).containsExactly(LanStopReason.STOPPED)
        // The server's own listener is closed. A connection attempt to the port is not the check: on a shared CI runner another
        // process can be handed the freed port in the meantime, and Linux can connect a loopback socket to itself, so a connect
        // that succeeds says nothing about this server.
        assertThat(server.listening).isFalse()
        assertThat(runCatching { get(endpoint, "/") }.isFailure).isTrue()
    }

    @Test
    fun `a server runs once`() {
        val (server, _) = server()
        server.stop()

        assertThat(runCatching { server.start() }.exceptionOrNull()).isInstanceOf(IllegalStateException::class.java)
    }

    /** A ledger the server's threads can write while the test reads. */
    private class RecordingLedger : EgressAuditLog {
        private val rows = Collections.synchronizedList(mutableListOf<EgressEntry>())

        fun snapshot(): List<EgressEntry> = synchronized(rows) { rows.toList() }

        /** The first row matching [predicate], waiting a little for a server thread that writes after the socket closed. */
        fun awaitEntry(predicate: (EgressEntry) -> Boolean): EgressEntry {
            val deadline = System.currentTimeMillis() + AWAIT_MILLIS
            while (System.currentTimeMillis() < deadline) {
                snapshot().firstOrNull(predicate)?.let { return it }
                Thread.sleep(POLL_MILLIS)
            }
            return requireNotNull(snapshot().firstOrNull(predicate)) { "No matching ledger row" }
        }

        override suspend fun record(entry: EgressEntry) {
            rows += entry
        }

        override suspend fun entries(limit: Int): List<EgressEntry> = snapshot().asReversed().take(limit)

        override suspend fun blockedCount(): Int = snapshot().count { it.outcome == EgressOutcome.BLOCKED }

        override suspend fun allowedCount(): Int = snapshot().count { it.outcome == EgressOutcome.ALLOWED }

        override suspend fun clear() {
            rows.clear()
        }
    }

    @Test
    fun `the recording ledger reads back what the server wrote`() = runBlocking {
        val (_, endpoint) = server()
        get(endpoint, "/")

        assertThat(ledger.allowedCount()).isEqualTo(1)
        assertThat(ledger.entries().single().purpose).isEqualTo(EgressPurpose.LOCAL_TRANSFER)
    }

    private companion object {
        const val CONNECT_TIMEOUT = 5_000
        const val READ_TIMEOUT = 10_000
        const val AWAIT_MILLIS = 3_000L
        const val POLL_MILLIS = 20L
    }
}
