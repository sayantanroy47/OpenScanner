// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

import app.openscanner.core.testing.TestDispatchers
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * The one HTTP path every destination uses (NFR-PRIV-001, phase 2.4): a request is refused without consent, the server's
 * answer comes back whatever its status, redirects and oversized replies are handled, and the ledger records what moved.
 *
 * The server is a real loopback HTTP server on an ephemeral port, so the bytes on the socket are the bytes counted.
 */
class EgressHttpTest {
    private val audit = InMemoryEgressAuditLog()
    private var consent: EgressConsent = EgressConsent.None
    private val client by lazy { EgressClient(audit, TestDispatchers(eager = true)) { consent } }
    private val http by lazy { EgressHttp(client, requireTls = false) }
    private lateinit var server: HttpServer
    private val seen = mutableListOf<String>()

    @Before
    fun startServer() {
        server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/") { exchange ->
            val body = exchange.requestBody.readBytes()
            seen += "${exchange.requestMethod} ${exchange.requestURI.path} ${body.size}"
            when (exchange.requestURI.path) {
                "/echo" -> reply(exchange, 200, body, headers = mapOf("X-Seen" to "yes"))
                "/forbidden" -> reply(exchange, 403, "no".toByteArray())
                "/big" -> reply(exchange, 200, ByteArray(100) { 7 })
                "/redirect" -> reply(exchange, 302, ByteArray(0), headers = mapOf("Location" to "/echo"))
                else -> reply(exchange, 404, ByteArray(0))
            }
        }
        server.start()
    }

    @After
    fun stopServer() {
        server.stop(0)
    }

    private fun reply(
        exchange: com.sun.net.httpserver.HttpExchange,
        code: Int,
        bytes: ByteArray,
        headers: Map<String, String> = emptyMap(),
    ) {
        headers.forEach { (name, value) -> exchange.responseHeaders.add(name, value) }
        exchange.sendResponseHeaders(code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) exchange.responseBody.use { it.write(bytes) }
        exchange.close()
    }

    private fun url(path: String) = "http://127.0.0.1:${server.address.port}$path"

    @Test
    fun `a request is refused, and never opened, without consent`() = runBlocking {
        consent = EgressConsent.None
        val result = http.send(EgressPurpose.DESTINATION_UPLOAD, HttpCall(method = "GET", url = url("/echo")))
        assertTrue(result is EgressResult.Blocked)
        assertTrue("the server must not be reached", seen.isEmpty())
        val entry = audit.entries().single()
        assertEquals(EgressOutcome.BLOCKED, entry.outcome)
        assertFalse("a refused request does not name its host", entry.destination.contains("127.0.0.1"))
    }

    @Test
    fun `a destination request is allowed once the destinations consent is given`() = runBlocking {
        consent = EgressConsent.Destinations
        val result = http.send(
            EgressPurpose.DESTINATION_UPLOAD,
            HttpCall(method = "POST", url = url("/echo"), body = HttpBody.bytes("text/plain", "hello".toByteArray())),
        )
        val reply = (result as EgressResult.Sent).value
        assertEquals(200, reply.code)
        assertTrue(reply.isSuccess)
        assertEquals("hello", reply.text)
        assertEquals("yes", reply.header("x-seen"))
        assertEquals(listOf("POST /echo 5"), seen)
    }

    @Test
    fun `the ledger records the host and what moved in each direction`() = runBlocking {
        consent = EgressConsent.Destinations
        http.send(
            EgressPurpose.DESTINATION_UPLOAD,
            HttpCall(method = "POST", url = url("/echo"), body = HttpBody.bytes("text/plain", "hello".toByteArray())),
        )
        val entry = audit.entries().single()
        assertEquals(EgressOutcome.ALLOWED, entry.outcome)
        assertEquals("127.0.0.1", entry.destination)
        assertEquals(EgressPurpose.DESTINATION_UPLOAD, entry.purpose)
        assertTrue("the bytes sent include the body", entry.bytesSent >= 5)
        assertEquals(5L, entry.bytesReceived)
    }

    @Test
    fun `a refusal from the server is a reply to read, not a failure`() = runBlocking {
        consent = EgressConsent.Destinations
        val reply = (http.send(EgressPurpose.DESTINATION_UPLOAD, HttpCall(method = "GET", url = url("/forbidden"))) as EgressResult.Sent).value
        assertEquals(403, reply.code)
        assertFalse(reply.isSuccess)
        assertEquals("no", reply.text)
    }

    @Test
    fun `a redirect is not followed, so the caller decides whether the new address is trusted`() = runBlocking {
        consent = EgressConsent.Destinations
        val reply = (http.send(EgressPurpose.DESTINATION_UPLOAD, HttpCall(method = "GET", url = url("/redirect"))) as EgressResult.Sent).value
        assertEquals(302, reply.code)
        assertEquals("/echo", reply.header("location"))
        assertEquals(listOf("GET /redirect 0"), seen)
    }

    @Test
    fun `a reply larger than the cap is a failure, not a truncated answer`() = runBlocking {
        consent = EgressConsent.Destinations
        val result = http.send(
            EgressPurpose.DESTINATION_UPLOAD,
            HttpCall(method = "GET", url = url("/big")),
            maxReplyBytes = 10,
        )
        assertTrue(result is EgressResult.Failed)
        assertEquals(EgressOutcome.FAILED, audit.entries().single().outcome)
    }

    @Test
    fun `a plain address is refused when TLS is required, and nothing is opened`() = runBlocking {
        consent = EgressConsent.Destinations
        val strict = EgressHttp(client, requireTls = true)
        val result = strict.send(EgressPurpose.DESTINATION_UPLOAD, HttpCall(method = "GET", url = url("/echo")))
        assertTrue(result is EgressResult.Failed)
        assertTrue(seen.isEmpty())
    }

    @Test
    fun `a file range is sent from its offset, so a resumed chunk carries the right bytes`() = runBlocking {
        consent = EgressConsent.Destinations
        val file = File.createTempFile("range", ".bin").apply {
            writeBytes("0123456789".toByteArray())
            deleteOnExit()
        }
        val result = http.send(
            EgressPurpose.DESTINATION_UPLOAD,
            HttpCall(
                method = "PUT",
                url = url("/echo"),
                body = HttpBody.fileRange("application/octet-stream", file, offset = 2, length = 4),
            ),
        )
        val reply = (result as EgressResult.Sent).value
        assertEquals("2345", reply.text)
    }

    @Test
    fun `a sent body states its length, so the server gets exactly the bytes declared`() = runBlocking {
        consent = EgressConsent.Destinations
        val body = HttpBody.bytes("application/json", "{}".toByteArray())
        assertEquals(2L, body.length)
        val reply = (
            http.send(EgressPurpose.DESTINATION_AUTH, HttpCall(method = "POST", url = url("/echo"), body = body))
                as EgressResult.Sent
            ).value
        assertNotNull(reply)
        assertEquals("{}", reply.text)
    }
}
