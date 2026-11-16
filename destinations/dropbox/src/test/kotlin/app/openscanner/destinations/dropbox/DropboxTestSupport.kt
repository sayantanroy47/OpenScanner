// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.dropbox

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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** The vault the tests use: a map, so a test can see exactly what was kept and what was deleted. */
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
fun loopbackHttp(
    audit: InMemoryEgressAuditLog,
    consent: EgressConsent = EgressConsent.Destinations,
): EgressHttp = EgressHttp(EgressClient(audit, TestDispatchers()) { consent }, requireTls = false)

/** SHA-256 as lower-case hex. */
fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/**
 * Dropbox's content hash, written out a second time here so the tests check the production code against the published rule rather
 * than against itself: SHA-256 of the concatenated SHA-256 of each 4 MiB block.
 */
fun dropboxContentHash(bytes: ByteArray): String {
    val digests = ByteArrayOutputStream()
    var start = 0
    while (start < bytes.size) {
        val end = minOf(start + DROPBOX_BLOCK, bytes.size)
        digests.write(MessageDigest.getInstance("SHA-256").digest(bytes.copyOfRange(start, end)))
        start = end
    }
    return sha256(digests.toByteArray())
}

private const val DROPBOX_BLOCK = 4 * 1024 * 1024

/**
 * Dropbox's token endpoint and enough of its API to upload against, on 127.0.0.1 (FR-SND-009).
 *
 * The JDK's own `HttpServer`, because a MockWebServer would be a new dependency. It keeps real state (files by path, upload
 * sessions and the bytes each holds) so a test asserts on what ended up "in Dropbox", not only on what was sent. [faults] replace
 * the normal answer for matching requests, to model a dropped connection, a rate limit or a 401.
 */
class FakeDropboxServer : AutoCloseable {
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val executor = Executors.newCachedThreadPool()
    private var closed = false

    val base: String

    init {
        server.executor = executor
        server.createContext("/") { exchange -> serve(exchange) }
        server.start()
        base = "http://127.0.0.1:${server.address.port}"
    }

    fun settings(appKey: String = APP_KEY): DropboxSettings = DropboxSettings(
        appKey = appKey,
        authorizationEndpoint = "$base/auth",
        tokenEndpoint = "$base/token",
        rpcBase = "$base/2",
        contentBase = "$base/content/2",
    )

    class Recorded(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: ByteArray,
    ) {
        val text: String get() = body.toString(Charsets.UTF_8)

        fun form(): Map<String, String> = UrlCodec.queryOf("?$text")

        /** The `Dropbox-API-Arg` header of a content request, parsed. */
        fun apiArg(): JsonObject = Json.parseToJsonElement(headers.getValue("dropbox-api-arg")).jsonObject
    }

    sealed interface Response {
        class Http(
            val code: Int,
            val headers: Map<String, String> = emptyMap(),
            val body: ByteArray = ByteArray(0),
        ) : Response

        /** The connection closes with no reply at all, as a dropped network does. */
        data object Drop : Response
    }

    class Fault(val matches: (Recorded) -> Boolean, var times: Int, val respond: (Recorded) -> Response)

    class StoredFile(val id: String, val path: String, var content: ByteArray)

    val requests = CopyOnWriteArrayList<Recorded>()
    val faults = CopyOnWriteArrayList<Fault>()

    /** Files in the app folder, by their path. */
    val files = ConcurrentHashMap<String, StoredFile>()

    /** Upload sessions by id, with the bytes each holds so far. */
    val sessions = ConcurrentHashMap<String, ByteArrayOutputStream>()

    /** Refresh tokens the token endpoint accepts. */
    val validRefreshTokens: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().apply { add(REFRESH_TOKEN) }

    /** Access tokens Dropbox accepts; every token the endpoint issues is added. */
    val validAccessTokens: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The authorization code the token endpoint will exchange. */
    var expectedCode: String = "auth-code-1"

    private val ids = AtomicInteger()
    private val issued = AtomicInteger()

    fun fault(times: Int = 1, matches: (Recorded) -> Boolean, respond: (Recorded) -> Response) {
        faults += Fault(matches, times, respond)
    }

    fun requestsTo(path: String): List<Recorded> = requests.filter { it.path == path }

    fun json(code: Int, body: String): Response.Http = Response.Http(code, body = body.toByteArray(Charsets.UTF_8))

    override fun close() {
        if (closed) return
        closed = true
        server.stop(0)
        executor.shutdownNow()
    }

    private fun serve(exchange: HttpExchange) {
        try {
            val body = exchange.requestBody.readBytes()
            val headers = exchange.requestHeaders.entries
                .associate { (name, values) -> name.lowercase() to values.first() }
            val recorded = Recorded(exchange.requestMethod, exchange.requestURI.path, headers, body)
            requests += recorded
            val fault = faults.firstOrNull { it.times > 0 && it.matches(recorded) }
            val response = if (fault != null) {
                fault.times--
                fault.respond(recorded)
            } else {
                normal(recorded)
            }
            when (response) {
                Response.Drop -> {
                    exchange.close()
                }

                is Response.Http -> {
                    response.headers.forEach { (name, value) -> exchange.responseHeaders.add(name, value) }
                    if (response.body.isEmpty()) {
                        exchange.sendResponseHeaders(response.code, -1)
                    } else {
                        exchange.responseHeaders.add("Content-Type", "application/json")
                        exchange.sendResponseHeaders(response.code, response.body.size.toLong())
                        exchange.responseBody.write(response.body)
                    }
                    exchange.close()
                }
            }
        } catch (error: Throwable) {
            exchange.close()
        }
    }

    /** What the real service would answer. Public so a fault can apply the normal effect and then change the reply. */
    fun normal(request: Recorded): Response {
        if (request.path == "/token") return token(request)
        val bearer = request.headers["authorization"]?.removePrefix("Bearer ")
        if (bearer == null || bearer !in validAccessTokens) return expired()
        return when (request.path) {
            "/2/users/get_current_account" -> json(
                200,
                """{"account_id":"dbid:test","name":{"display_name":"Ada Lovelace"},"email":"ada@example.com"}""",
            )

            "/2/files/get_metadata" -> metadata(request)

            "/content/2/files/upload" -> upload(request)

            "/content/2/files/upload_session/start" -> startSession(request)

            "/content/2/files/upload_session/append_v2" -> append(request)

            "/content/2/files/upload_session/finish" -> finish(request)

            else -> Response.Http(404)
        }
    }

    private fun token(request: Recorded): Response {
        val form = request.form()
        return when (form["grant_type"]) {
            "authorization_code" -> if (form["code"] == expectedCode) {
                validRefreshTokens += REFRESH_TOKEN
                json(
                    200,
                    """{"access_token":"${issueAccessToken()}","expires_in":14400,""" +
                        """"refresh_token":"$REFRESH_TOKEN","token_type":"bearer"}""",
                )
            } else {
                json(400, """{"error":"invalid_grant","error_description":"Invalid authorization code."}""")
            }

            "refresh_token" -> if (form["refresh_token"] in validRefreshTokens) {
                json(200, """{"access_token":"${issueAccessToken()}","expires_in":14400,"token_type":"bearer"}""")
            } else {
                json(400, """{"error":"invalid_grant","error_description":"refresh token is invalid"}""")
            }

            else -> json(400, """{"error":"unsupported_grant_type"}""")
        }
    }

    private fun issueAccessToken(): String = "access-${issued.incrementAndGet()}".also { validAccessTokens += it }

    private fun expired(): Response =
        json(401, """{"error_summary":"expired_access_token/...","error":{".tag":"expired_access_token"}}""")

    private fun metadata(request: Recorded): Response {
        val path = Json.parseToJsonElement(request.text).jsonObject.text("path")
        val file = files[path] ?: return notFound()
        val size = file.content.size
        val hash = dropboxContentHash(file.content)
        return json(
            200,
            """{".tag":"file","id":"${file.id}","name":"${file.path.substringAfterLast('/')}",""" +
                """"size":$size,"content_hash":"$hash"}""",
        )
    }

    private fun upload(request: Recorded): Response {
        val arg = request.apiArg()
        return write(arg.text("path"), overwrite = arg.text("mode") == "overwrite", bytes = request.body)
    }

    private fun startSession(request: Recorded): Response {
        val id = "sess-${ids.incrementAndGet()}"
        sessions[id] = ByteArrayOutputStream().apply { write(request.body) }
        return json(200, """{"session_id":"$id"}""")
    }

    private fun append(request: Recorded): Response {
        val cursor = request.apiArg().getValue("cursor").jsonObject
        val buffer = sessions[cursor.text("session_id")] ?: return sessionLost()
        val offset = cursor.text("offset").toLong()
        if (buffer.size().toLong() != offset) return incorrectOffset(buffer.size())
        buffer.write(request.body)
        return Response.Http(200)
    }

    private fun finish(request: Recorded): Response {
        val arg = request.apiArg()
        val cursor = arg.getValue("cursor").jsonObject
        val id = cursor.text("session_id")
        val buffer = sessions[id] ?: return sessionLost()
        val offset = cursor.text("offset").toLong()
        if (buffer.size().toLong() != offset) return incorrectOffset(buffer.size())
        buffer.write(request.body)
        val commit = arg.getValue("commit").jsonObject
        val reply = write(
            commit.text("path"),
            overwrite = commit.text("mode") == "overwrite",
            bytes = buffer.toByteArray(),
        )
        if (reply.code == 200) sessions.remove(id)
        return reply
    }

    /** Stores [bytes] at [path]. Without [overwrite] a file already there is a conflict, as Dropbox reports one. */
    private fun write(path: String, overwrite: Boolean, bytes: ByteArray): Response.Http {
        val existing = files[path]
        if (existing != null && !overwrite) {
            return json(
                409,
                """{"error_summary":"path/conflict/file/..","error":{".tag":"path",""" +
                    """"reason":{".tag":"conflict","conflict":{".tag":"file"}}}}""",
            )
        }
        val file = if (existing != null) {
            existing.content = bytes
            existing
        } else {
            StoredFile("id:file-${ids.incrementAndGet()}", path, bytes).also { files[path] = it }
        }
        return json(200, """{"id":"${file.id}","path_display":"${file.path}","size":${bytes.size}}""")
    }

    private fun notFound(): Response = json(
        409,
        """{"error_summary":"path/not_found/..","error":{".tag":"path","reason":{".tag":"not_found"}}}""",
    )

    private fun sessionLost(): Response = json(
        409,
        """{"error_summary":"upload_session_lookup/not_found/..","error":{".tag":"upload_session_lookup"}}""",
    )

    private fun incorrectOffset(correct: Int): Response = json(
        409,
        """{"error_summary":"incorrect_offset/..","error":{".tag":"incorrect_offset","correct_offset":$correct}}""",
    )

    private fun JsonObject.text(name: String): String = getValue(name).jsonPrimitive.content

    companion object {
        const val APP_KEY = "abc123xyz"
        const val REFRESH_TOKEN = "refresh-1"
    }
}
