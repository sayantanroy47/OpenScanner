// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.slack

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.security.EgressClient
import app.openscanner.core.security.EgressConsent
import app.openscanner.core.security.EgressHttp
import app.openscanner.core.security.InMemoryEgressAuditLog
import app.openscanner.core.security.SecretVault
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** The vault the tests use: a map, so a test sees exactly what was kept and what was deleted. */
class InMemorySecretVault : SecretVault {
    val values = ConcurrentHashMap<String, String>()

    override fun read(name: String): String? = values[name]

    override fun write(name: String, value: String) {
        values[name] = value
    }

    override fun delete(name: String) {
        values.remove(name)
    }
}

class TestDispatchers : AppDispatchers {
    override val main: CoroutineDispatcher = Dispatchers.Unconfined
    override val io: CoroutineDispatcher = Dispatchers.Unconfined
    override val default: CoroutineDispatcher = Dispatchers.Unconfined
    override fun limited(name: String, parallelism: Int): CoroutineDispatcher = Dispatchers.Unconfined
}

/** An [EgressHttp] that may speak plain HTTP to a loopback server, with the consent a connected destination has. */
fun loopbackHttp(audit: InMemoryEgressAuditLog, consent: EgressConsent = EgressConsent.Destinations): EgressHttp =
    EgressHttp(EgressClient(audit, TestDispatchers()) { consent }, requireTls = false)

/**
 * The Slack Web API and a file host on 127.0.0.1 (phase 7.4). Slack's replies are `ok: true` or `ok: false` with an error, as the
 * documented methods give them. The upload address points at this server, and a test that wants a foreign address sets [uploadUrl].
 */
class FakeSlackServer : AutoCloseable {
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val executor = Executors.newCachedThreadPool()
    private var closed = false

    val base: String
    val hostPort: String

    /** The API base the client is pointed at. */
    val apiBase: String get() = "$base/api"

    val validTokens: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().apply { add(TOKEN) }
    val knownChannels: MutableMap<String, String> = ConcurrentHashMap<String, String>().apply { put(CHANNEL, "receipts") }
    val requests = CopyOnWriteArrayList<Recorded>()
    val faults = CopyOnWriteArrayList<Fault>()

    /** Bytes received at each upload address, by file id. */
    val received = ConcurrentHashMap<String, ByteArray>()

    /** Each completed share: the form the destination sent. */
    val shares = CopyOnWriteArrayList<Map<String, String>>()

    /** When set, `getUploadURLExternal` answers with this address instead of the server's own. */
    @Volatile var uploadUrl: String? = null

    /** When set, `files.completeUploadExternal` answers with this error. */
    @Volatile var completeError: String? = null

    /** The files whose upload address was given out, and the ones a share has made shared to a channel. */
    val uploadedFiles: MutableSet<String> = ConcurrentHashMap.newKeySet<String>()
    val sharedFiles: MutableSet<String> = ConcurrentHashMap.newKeySet<String>()

    private val ids = AtomicInteger()

    init {
        server.executor = executor
        server.createContext("/") { exchange -> serve(exchange) }
        server.start()
        base = "http://127.0.0.1:${server.address.port}"
        hostPort = "127.0.0.1:${server.address.port}"
    }

    class Recorded(val method: String, val path: String, val query: String?, val headers: Map<String, String>, val body: ByteArray) {
        val text: String get() = body.toString(Charsets.UTF_8)
    }

    class Response(val code: Int, val headers: Map<String, String> = emptyMap(), val body: String = "")

    class Fault(val matches: (Recorded) -> Boolean, var times: Int, val respond: (Recorded) -> Response)

    fun fault(times: Int = 1, matches: (Recorded) -> Boolean, respond: (Recorded) -> Response) {
        faults += Fault(matches, times, respond)
    }

    fun requestsTo(path: String): List<Recorded> = requests.filter { it.path == path }

    override fun close() {
        if (closed) return
        closed = true
        server.stop(0)
        executor.shutdownNow()
    }

    private fun serve(exchange: HttpExchange) {
        try {
            val body = exchange.requestBody.readBytes()
            val headers = exchange.requestHeaders.entries.associate { (name, values) -> name.lowercase() to values.first() }
            val recorded = Recorded(exchange.requestMethod, exchange.requestURI.path, exchange.requestURI.rawQuery, headers, body)
            requests += recorded
            val fault = faults.firstOrNull { it.times > 0 && it.matches(recorded) }
            val response = if (fault != null) {
                fault.times--
                fault.respond(recorded)
            } else {
                route(recorded)
            }
            response.headers.forEach { (name, value) -> exchange.responseHeaders.add(name, value) }
            val bytes = response.body.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(response.code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            if (bytes.isNotEmpty()) exchange.responseBody.write(bytes)
            exchange.close()
        } catch (error: Throwable) {
            exchange.close()
        }
    }

    /** What the API answers for the request as it arrived. */
    fun route(request: Recorded): Response {
        if (request.path.startsWith("/upload/")) {
            received[request.path.removePrefix("/upload/")] = request.body
            return Response(200, body = "OK")
        }
        val method = request.path.removePrefix("/api/")
        val bearer = request.headers["authorization"]?.removePrefix("Bearer ")
        if (bearer == null || bearer !in validTokens) return ok(false, "invalid_auth")
        val form = if (request.method == "POST") formOf(request.text) else queryOf(request.query)
        return when (method) {
            "auth.test" -> {
                @Suppress("ktlint:standard:max-line-length")
                val body = """{"ok":true,"url":"https://acme.slack.com/","team":"Acme","user":"openscanner","team_id":"T1","user_id":"U1"}"""
                Response(200, body = body)
            }

            "conversations.info" -> {
                val channel = form["channel"].orEmpty()
                val name = knownChannels[channel]
                if (name ==
                    null
                )
                    ok(false, "channel_not_found")
                else
                    Response(200, body = """{"ok":true,"channel":{"id":"$channel","name":"$name"}}""")
            }

            "files.getUploadURLExternal" -> {
                val id = "F${ids.incrementAndGet()}"
                uploadedFiles += id
                val target = uploadUrl ?: "$base/upload/$id"
                Response(200, body = """{"ok":true,"upload_url":"$target","file_id":"$id"}""")
            }

            "files.completeUploadExternal" -> {
                completeError?.let { return ok(false, it) }
                shares += form
                val files = form["files"].orEmpty()
                Regex(""""id":"(F\d+)"""").findAll(files).forEach { sharedFiles += it.groupValues[1] }
                Response(200, body = """{"ok":true,"files":$files}""")
            }

            "files.info" -> {
                val file = form["file"].orEmpty()
                if (file !in uploadedFiles) {
                    ok(false, "file_not_found")
                } else {
                    val channels = if (file in sharedFiles) """["$CHANNEL"]""" else "[]"
                    Response(200, body = """{"ok":true,"file":{"id":"$file","channels":$channels}}""")
                }
            }

            else -> {
                ok(false, "unknown_method")
            }
        }
    }

    private fun ok(isOk: Boolean, error: String): Response = Response(200, body = """{"ok":$isOk,"error":"$error"}""")

    companion object {
        const val TOKEN = "xoxb-test-token"
        const val CHANNEL = "C0123456789"

        /** A form body (`a=b&c=d`) read into a map, percent-decoded. */
        fun formOf(text: String): Map<String, String> =
            text.split('&').filter(String::isNotEmpty).associate { pair ->
                val key = decode(pair.substringBefore('='))
                key to decode(pair.substringAfter('=', ""))
            }

        private fun queryOf(query: String?): Map<String, String> = if (query == null) emptyMap() else formOf(query)

        private fun decode(value: String): String {
            val bytes = java.io.ByteArrayOutputStream()
            var i = 0
            while (i < value.length) {
                val c = value[i]
                when {
                    c == '+' -> {
                        bytes.write(' '.code)
                    }

                    c == '%' && i + 2 < value.length -> {
                        bytes.write(value.substring(i + 1, i + 3).toInt(16))
                        i += 2
                    }

                    else -> {
                        bytes.write(c.toString().toByteArray(Charsets.UTF_8))
                    }
                }
                i++
            }
            return String(bytes.toByteArray(), Charsets.UTF_8)
        }
    }
}
