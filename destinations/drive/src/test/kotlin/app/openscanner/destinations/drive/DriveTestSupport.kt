// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.drive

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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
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

fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/**
 * Google's token endpoint and enough of Drive v3 to upload against, on 127.0.0.1 (FR-SND-006).
 *
 * The JDK's own `HttpServer`, because a MockWebServer would be a new dependency. It keeps real state (folders, files,
 * resumable sessions and the bytes each holds) so a test asserts on what ended up "in Drive", not only on what was
 * sent. [faults] replace the normal answer for matching requests, to model a dropped connection, a rate limit or a 401.
 */
class FakeDriveServer : AutoCloseable {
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

    fun settings(clientId: String = CLIENT_ID): DriveSettings = DriveSettings(
        clientId = clientId,
        authorizationEndpoint = "$base/auth",
        tokenEndpoint = "$base/token",
        revokeEndpoint = "$base/revoke",
        apiBase = "$base/drive/v3",
        uploadBase = "$base/upload/drive/v3",
    )

    class Recorded(
        val method: String,
        val path: String,
        val rawQuery: String?,
        val query: Map<String, String>,
        val headers: Map<String, String>,
        val body: ByteArray,
    ) {
        val text: String get() = body.toString(Charsets.UTF_8)

        fun form(): Map<String, String> = UrlCodec.queryOf("?$text")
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

    class DriveFile(
        val id: String,
        val name: String,
        val mimeType: String,
        val parents: List<String>,
        val appProperties: Map<String, String>,
        val content: ByteArray,
    )

    /** [target] is the id of the file an update session replaces, or null for a session that creates a file. */
    class Session(val metadata: JsonObject, val total: Long, val target: String? = null) {
        val received = ByteArrayOutputStream()
        var file: DriveFile? = null
    }

    val requests = CopyOnWriteArrayList<Recorded>()
    val faults = CopyOnWriteArrayList<Fault>()
    val files = CopyOnWriteArrayList<DriveFile>()
    val sessions = ConcurrentHashMap<String, Session>()

    /** Refresh tokens the token endpoint accepts. */
    val validRefreshTokens: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().apply { add(REFRESH_TOKEN) }

    /** Access tokens Drive accepts; every token the endpoint issues is added. */
    val validAccessTokens: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The authorization code the token endpoint will exchange. */
    var expectedCode: String = "auth-code-1"

    /** The `scope` the code exchange reports, which a person can narrow on the consent page. */
    var grantedScope: String = DriveSettings.SCOPE

    private val ids = AtomicInteger()
    private val issued = AtomicInteger()

    fun fault(times: Int = 1, matches: (Recorded) -> Boolean, respond: (Recorded) -> Response) {
        faults += Fault(matches, times, respond)
    }

    fun requestsTo(path: String): List<Recorded> = requests.filter { it.path == path }

    fun folder(name: String, parent: String = "root"): DriveFile? =
        files.firstOrNull { it.mimeType == DriveClient.FOLDER_MIME && it.name == name && parent in it.parents }

    fun uploadedFiles(): List<DriveFile> = files.filter { it.mimeType != DriveClient.FOLDER_MIME }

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
            val raw = exchange.requestURI.rawQuery
            // Google's APIs take a PATCH sent as a POST with `X-HTTP-Method-Override`; the recorded method is the one Drive acts on.
            val override = exchange.requestHeaders.getFirst(METHOD_OVERRIDE_HEADER)
            val recorded = Recorded(
                method = if (exchange.requestMethod == "POST" && override != null) override else exchange.requestMethod,
                path = exchange.requestURI.path,
                rawQuery = raw,
                query = if (raw == null) emptyMap() else UrlCodec.queryOf("?$raw"),
                headers = headers,
                body = body,
            )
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
        when (request.path) {
            "/token" -> return token(request)
            "/revoke" -> return Response.Http(200)
        }
        val bearer = request.headers["authorization"]?.removePrefix("Bearer ")
        if (bearer == null || bearer !in validAccessTokens) return json(401, """{"error":{"code":401}}""")
        return when {
            request.path == "/drive/v3/files" && request.method == "GET" -> list(request)

            request.path == "/drive/v3/files" && request.method == "POST" -> createFolder(request)

            request.path == "/upload/drive/v3/files" && request.method == "POST" &&
                request.query["uploadType"] == "multipart" -> multipart(request)

            request.path == "/upload/drive/v3/files" && request.method == "POST" &&
                request.query["uploadType"] == "resumable" -> startSession(request)

            request.path == "/upload/drive/v3/files" && request.method == "PUT" -> chunk(request, keep = null)

            request.method == "PATCH" && request.path.startsWith("/upload/drive/v3/files/") -> update(request)

            else -> Response.Http(404)
        }
    }

    /** Applies a chunk but keeps only its first [keep] bytes, as Drive may when it has not committed all of them. */
    fun chunk(request: Recorded, keep: Int?): Response {
        val session = sessions[request.query["upload_id"]] ?: return Response.Http(404)
        session.file?.let { return json(200, fileJson(it)) }
        val range = request.headers["content-range"] ?: return Response.Http(400)
        if (!range.startsWith("bytes */")) {
            val (first, _) = range.removePrefix("bytes ").substringBefore('/').split('-').map(String::toLong)
            if (first > session.received.size()) return Response.Http(400)
            val held = session.received.toByteArray().copyOf(first.toInt())
            session.received.reset()
            session.received.write(held)
            val accepted = if (keep == null) request.body else request.body.copyOf(keep)
            session.received.write(accepted)
        }
        val size = session.received.size().toLong()
        if (size == session.total) {
            val content = session.received.toByteArray()
            val file = session.target?.let { replaceFile(it, session.metadata, content) }
                ?: newFile(session.metadata, content)
            session.file = file
            return json(200, fileJson(file))
        }
        return Response.Http(308, if (size > 0) mapOf("Range" to "bytes=0-${size - 1}") else emptyMap())
    }

    fun json(code: Int, body: String): Response = Response.Http(code, body = body.toByteArray(Charsets.UTF_8))

    private fun token(request: Recorded): Response {
        val form = request.form()
        return when (form["grant_type"]) {
            "authorization_code" -> if (form["code"] == expectedCode) {
                val access = issueAccessToken()
                validRefreshTokens += REFRESH_TOKEN
                json(
                    200,
                    """{"access_token":"$access","expires_in":3599,"refresh_token":"$REFRESH_TOKEN",""" +
                        """"scope":"$grantedScope","token_type":"Bearer"}""",
                )
            } else {
                json(400, """{"error":"invalid_grant"}""")
            }

            "refresh_token" -> if (form["refresh_token"] in validRefreshTokens) {
                json(200, """{"access_token":"${issueAccessToken()}","expires_in":3599,"token_type":"Bearer"}""")
            } else {
                json(400, """{"error":"invalid_grant","error_description":"Token has been expired or revoked."}""")
            }

            else -> json(400, """{"error":"unsupported_grant_type"}""")
        }
    }

    private fun issueAccessToken(): String = "access-${issued.incrementAndGet()}".also { validAccessTokens += it }

    private fun list(request: Recorded): Response {
        val query = request.query["q"].orEmpty()
        val hash = HASH_QUERY.find(query)
        val folder = FOLDER_QUERY.find(query)
        val named = NAME_QUERY.find(query)
        val containing = NAME_CONTAINS_QUERY.find(query)
        val matches = when {
            hash != null -> files.filter {
                it.appProperties["os_hash"] == unquote(hash.groupValues[1]) &&
                    unquote(hash.groupValues[2]) in it.parents
            }

            folder != null -> files.filter {
                it.mimeType == DriveClient.FOLDER_MIME && it.name == unquote(folder.groupValues[1]) &&
                    unquote(folder.groupValues[2]) in it.parents
            }

            named != null -> files.filter {
                it.mimeType != DriveClient.FOLDER_MIME && it.name == unquote(named.groupValues[1]) &&
                    unquote(named.groupValues[2]) in it.parents
            }

            // The copies of one name, listed once when a KEEP_BOTH upload looks for a free number (Drive's `contains` is a word match;
            // a substring match is enough for these fixtures).
            containing != null -> files.filter {
                it.mimeType != DriveClient.FOLDER_MIME && unquote(containing.groupValues[1]) in it.name &&
                    unquote(containing.groupValues[2]) in it.parents
            }

            else -> return json(400, """{"error":{"code":400,"message":"Invalid query"}}""")
        }
        return json(200, """{"files":[${matches.joinToString(",") { fileJson(it) }}]}""")
    }

    /** `PATCH /upload/drive/v3/files/{id}`: an update of an existing file's content, multipart or resumable (D5, REPLACE). */
    private fun update(request: Recorded): Response {
        val fileId = request.path.removePrefix("/upload/drive/v3/files/")
        if (files.none { it.id == fileId }) return Response.Http(404)
        return when (request.query["uploadType"]) {
            "multipart" -> {
                val boundary = request.headers["content-type"]?.substringAfter("boundary=", "")
                    ?: return Response.Http(400)
                val parts = MultipartParts.split(request.body, boundary) ?: return Response.Http(400)
                val metadata = Json.parseToJsonElement(parts[0].second.toString(Charsets.UTF_8)).jsonObject
                json(200, fileJson(replaceFile(fileId, metadata, parts[1].second)))
            }

            "resumable" -> {
                startSession(request, target = fileId)
            }

            else -> {
                Response.Http(400)
            }
        }
    }

    /** Replaces the content, name, type and properties of file [id] and keeps its place and parents, as Drive does on an update. */
    private fun replaceFile(id: String, metadata: JsonObject, content: ByteArray): DriveFile {
        val old = files.first { it.id == id }
        val file = DriveFile(
            id = id,
            name = metadata["name"]?.jsonPrimitive?.content ?: old.name,
            mimeType = metadata["mimeType"]?.jsonPrimitive?.content ?: old.mimeType,
            parents = old.parents,
            appProperties = metadata["appProperties"]?.jsonObject
                ?.mapValues { (it.value as JsonPrimitive).content }
                ?: old.appProperties,
            content = content,
        )
        files[files.indexOf(old)] = file
        return file
    }

    private fun createFolder(request: Recorded): Response {
        val metadata = Json.parseToJsonElement(request.text).jsonObject
        return json(200, fileJson(newFile(metadata, ByteArray(0))))
    }

    private fun multipart(request: Recorded): Response {
        val boundary = request.headers["content-type"]?.substringAfter("boundary=", "") ?: return Response.Http(400)
        val parts = MultipartParts.split(request.body, boundary) ?: return Response.Http(400)
        val metadata = Json.parseToJsonElement(parts[0].second.toString(Charsets.UTF_8)).jsonObject
        val missingParent = metadata["parents"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
            .firstOrNull { parent -> files.none { it.id == parent } }
        if (missingParent != null) {
            return json(404, """{"error":{"code":404,"message":"File not found: $missingParent"}}""")
        }
        return json(200, fileJson(newFile(metadata, parts[1].second)))
    }

    private fun startSession(request: Recorded, target: String? = null): Response {
        val id = "session-${ids.incrementAndGet()}"
        val total = request.headers["x-upload-content-length"]?.toLongOrNull() ?: return Response.Http(400)
        sessions[id] = Session(Json.parseToJsonElement(request.text).jsonObject, total, target)
        return Response.Http(200, mapOf("Location" to "$base/upload/drive/v3/files?uploadType=resumable&upload_id=$id"))
    }

    private fun newFile(metadata: JsonObject, content: ByteArray): DriveFile {
        val file = DriveFile(
            id = "file-${ids.incrementAndGet()}",
            name = metadata["name"]?.jsonPrimitive?.content.orEmpty(),
            mimeType = metadata["mimeType"]?.jsonPrimitive?.content.orEmpty(),
            parents = metadata["parents"]?.jsonArray?.map { it.jsonPrimitive.content } ?: listOf("root"),
            appProperties = metadata["appProperties"]?.jsonObject
                ?.mapValues { (it.value as JsonPrimitive).content }
                .orEmpty(),
            content = content,
        )
        files += file
        return file
    }

    private fun fileJson(file: DriveFile): String = """{"id":"${file.id}","size":"${file.content.size}"}"""

    private fun unquote(value: String) = value.replace("\\'", "'").replace("\\\\", "\\")

    companion object {
        const val CLIENT_ID = "123456789012-abcdefghijklmnop.apps.googleusercontent.com"
        const val REFRESH_TOKEN = "refresh-1"
        private const val METHOD_OVERRIDE_HEADER = "X-HTTP-Method-Override"

        /** A quoted value in Drive's query language, where `\` escapes the next character. */
        private const val QUOTED = """'((?:[^'\\]|\\.)*)'"""
        private val HASH_QUERY =
            Regex("""appProperties has \{ key='os_hash' and value=$QUOTED \} and $QUOTED in parents""")
        private val FOLDER_QUERY =
            Regex("""mimeType='application/vnd\.google-apps\.folder' and name=$QUOTED and $QUOTED in parents""")

        /** A file (not a folder) called a name, in a folder: the duplicate check of a KEEP_BOTH, REPLACE or SKIP upload. */
        private val NAME_QUERY =
            Regex("""name=$QUOTED and $QUOTED in parents and mimeType!='application/vnd\.google-apps\.folder'""")

        /** The files in a folder whose name contains a text: the copies of a name, listed once for a KEEP_BOTH upload. */
        private val NAME_CONTAINS_QUERY =
            Regex("""name contains $QUOTED and $QUOTED in parents and mimeType!='application/vnd\.google-apps\.folder'""")
    }
}

/** Splits a `multipart/related` body into (headers, content) parts, the way Drive reads it. */
object MultipartParts {
    fun split(body: ByteArray, boundary: String): List<Pair<String, ByteArray>>? {
        val text = String(body, Charsets.ISO_8859_1)
        val delimiter = "--$boundary"
        if (!text.startsWith("$delimiter\r\n") || !text.endsWith("\r\n$delimiter--\r\n")) return null
        val inner = text.removePrefix("$delimiter\r\n").removeSuffix("\r\n$delimiter--\r\n")
        return inner.split("\r\n$delimiter\r\n").map { part ->
            val headers = part.substringBefore("\r\n\r\n")
            val content = part.substringAfter("\r\n\r\n")
            headers to content.toByteArray(Charsets.ISO_8859_1)
        }
    }
}
