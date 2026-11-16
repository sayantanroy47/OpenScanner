// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.box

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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.Base64
import java.util.TreeMap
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

/** SHA-1 as lower-case hex: the value Box reports as `sha1`. */
fun sha1Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }

/** SHA-1 as standard base64: the value of a `Digest: sha=` header. */
fun sha1Base64(bytes: ByteArray): String =
    Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest(bytes))

/**
 * Box's token endpoint and enough of its API to upload against, on 127.0.0.1 (FR-SND-009).
 *
 * The JDK's own `HttpServer`, because a MockWebServer would be a new dependency. It keeps real state (folders and files by id, upload
 * sessions with the parts each holds, rotating refresh tokens) so a test asserts on what ended up "in Box", not only on what was
 * sent. [faults] replace the normal answer for matching requests, to model a dropped connection, a rate limit or a 401.
 */
class FakeBoxServer : AutoCloseable {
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

    fun settings(clientId: String = CLIENT_ID, clientSecret: String = CLIENT_SECRET): BoxSettings = BoxSettings(
        clientId = clientId,
        clientSecret = clientSecret,
        authorizationEndpoint = "$base/auth",
        tokenEndpoint = "$base/token",
        revokeEndpoint = "$base/revoke",
        apiBase = "$base/2.0",
        uploadBase = "$base/upload/2.0",
    )

    class Recorded(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val headers: Map<String, String>,
        val body: ByteArray,
    ) {
        val text: String get() = body.toString(Charsets.UTF_8)

        fun form(): Map<String, String> = UrlCodec.queryOf("?$text")

        fun json(): JsonObject = Json.parseToJsonElement(text).jsonObject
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

    /** A file or a folder: [parent] is a folder id, `0` for the root. */
    class Item(
        val id: String,
        val type: String,
        val name: String,
        val parent: String,
        var content: ByteArray,
        var sha1: String,
    )

    /** An upload session: a new file under [parent] named [name], or a new version of [fileId]. */
    class Upload(val parent: String?, val name: String?, val fileId: String?, val size: Long) {
        /** The parts received so far, by offset: the part id and the bytes. */
        val parts = TreeMap<Long, Pair<String, ByteArray>>()
    }

    val requests = CopyOnWriteArrayList<Recorded>()
    val faults = CopyOnWriteArrayList<Fault>()
    val items = ConcurrentHashMap<String, Item>()
    val sessions = ConcurrentHashMap<String, Upload>()

    /** Refresh tokens Box accepts. Each refresh spends its token and returns a new one, as Box rotates them. */
    val validRefreshTokens: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().apply { add(REFRESH_TOKEN) }

    /** Access tokens Box accepts; every token the endpoint issues is added. */
    val validAccessTokens: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The authorization code the token endpoint will exchange. */
    var expectedCode: String = "auth-code-1"

    /** The part size Box assigns to a new upload session. */
    var partSize: Long = PART_SIZE

    /** Whether a conflict reports the existing file's SHA-1. Box does not always send it, so a test can take it away. */
    var conflictsCarrySha1: Boolean = true

    private val ids = AtomicInteger(100)
    private val issued = AtomicInteger()
    private val refreshes = AtomicInteger()

    fun fault(times: Int = 1, matches: (Recorded) -> Boolean, respond: (Recorded) -> Response) {
        faults += Fault(matches, times, respond)
    }

    fun requestsTo(path: String): List<Recorded> = requests.filter { it.path == path }

    fun json(code: Int, body: String): Response.Http = Response.Http(code, body = body.toByteArray(Charsets.UTF_8))

    /** The file or folder called [name] under [parent], if there is one. */
    fun child(parent: String, name: String): Item? =
        items.values.firstOrNull { it.parent == parent && it.name.equals(name, ignoreCase = true) }

    fun folder(name: String, parent: String = "0"): Item? = child(parent, name)?.takeIf { it.type == "folder" }

    fun files(): List<Item> = items.values.filter { it.type == "file" }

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
            val recorded = Recorded(
                method = exchange.requestMethod,
                path = exchange.requestURI.path,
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
        if (request.path == "/token") return token(request)
        if (request.path == "/revoke") return Response.Http(200)
        val bearer = request.headers["authorization"]?.removePrefix("Bearer ")
        if (bearer == null || bearer !in validAccessTokens) return expired()
        val path = request.path
        val method = request.method
        return when {
            path == "/2.0/users/me" -> {
                json(200, """{"type":"user","id":"1","name":"Ada Lovelace","login":"ada@example.com"}""")
            }

            path == "/2.0/folders" && method == "POST" -> {
                createFolder(request)
            }

            method == "GET" && FOLDER_ITEMS.groupOf(path) != null -> {
                folderItems(request, FOLDER_ITEMS.groupOf(path)!!)
            }

            method == "GET" && FILE_INFO.groupOf(path) != null -> {
                fileInfo(request, FILE_INFO.groupOf(path)!!)
            }

            path == "/2.0/files/content" && method == "OPTIONS" -> {
                preflight(request)
            }

            path == "/upload/2.0/files/content" && method == "POST" -> {
                uploadNew(request)
            }

            method == "POST" && VERSION_CONTENT.groupOf(path) != null -> {
                uploadVersion(request, VERSION_CONTENT.groupOf(path)!!)
            }

            path == "/upload/2.0/files/upload_sessions" && method == "POST" -> {
                createSession(request, null)
            }

            method == "POST" && VERSION_SESSIONS.groupOf(path) != null -> {
                createSession(request, VERSION_SESSIONS.groupOf(path)!!)
            }

            method == "PUT" && SESSION.groupOf(path) != null -> {
                part(request, SESSION.groupOf(path)!!)
            }

            method == "GET" && SESSION_PARTS.groupOf(path) != null -> {
                listParts(request, SESSION_PARTS.groupOf(path)!!)
            }

            method == "POST" && SESSION_COMMIT.groupOf(path) != null -> {
                commit(request, SESSION_COMMIT.groupOf(path)!!)
            }

            else -> {
                Response.Http(404)
            }
        }
    }

    private fun token(request: Recorded): Response {
        val form = request.form()
        return when (form["grant_type"]) {
            "authorization_code" -> if (form["code"] == expectedCode && form["client_secret"] == CLIENT_SECRET) {
                val refresh = "refresh-${refreshes.incrementAndGet()}"
                validRefreshTokens += refresh
                json(200, """{"access_token":"${issueAccessToken()}","expires_in":3600,"refresh_token":"$refresh"}""")
            } else {
                json(400, """{"error":"invalid_grant","error_description":"Invalid authorization code."}""")
            }

            "refresh_token" -> if (form["refresh_token"] in validRefreshTokens && form["client_secret"] == CLIENT_SECRET) {
                // Box spends the refresh token it was given and returns a new one.
                validRefreshTokens -= form.getValue("refresh_token")
                val refresh = "refresh-${refreshes.incrementAndGet()}"
                validRefreshTokens += refresh
                json(200, """{"access_token":"${issueAccessToken()}","expires_in":3600,"refresh_token":"$refresh"}""")
            } else {
                json(400, """{"error":"invalid_grant","error_description":"Refresh token has expired"}""")
            }

            else -> json(400, """{"error":"unsupported_grant_type"}""")
        }
    }

    private fun issueAccessToken(): String = "access-${issued.incrementAndGet()}".also { validAccessTokens += it }

    private fun expired(): Response =
        json(401, """{"type":"error","status":401,"code":"access_denied_insufficient_permissions","message":"expired"}""")

    private fun createFolder(request: Recorded): Response {
        val body = request.json()
        val parent = body.getValue("parent").jsonObject.text("id")
        val name = body.text("name")
        if (!parentExists(parent)) return notFound()
        child(parent, name)?.let { return conflict(it) }
        val folder = Item(newId(), "folder", name, parent, ByteArray(0), sha1 = "")
        items[folder.id] = folder
        return json(201, """{"type":"folder","id":"${folder.id}","name":"${folder.name}"}""")
    }

    private fun folderItems(request: Recorded, folderId: String): Response {
        if (!parentExists(folderId)) return notFound()
        val all = items.values.filter { it.parent == folderId }.sortedBy { it.id }
        val offset = request.query["offset"]?.toInt() ?: 0
        val limit = request.query["limit"]?.toInt() ?: 100
        val page = all.drop(offset).take(limit).joinToString(",") {
            """{"type":"${it.type}","id":"${it.id}","name":"${it.name}"}"""
        }
        return json(200, """{"total_count":${all.size},"entries":[$page],"offset":$offset,"limit":$limit}""")
    }

    private fun fileInfo(request: Recorded, id: String): Response {
        val item = items[id]?.takeIf { it.type == "file" } ?: return notFound()
        val fields = request.query["fields"].orEmpty()
        val sha1 = if (fields.contains("sha1")) ",\"sha1\":\"${item.sha1}\"" else ""
        return json(200, """{"type":"file","id":"${item.id}","name":"${item.name}","size":${item.content.size}$sha1}""")
    }

    private fun preflight(request: Recorded): Response {
        val body = request.json()
        val parent = body.getValue("parent").jsonObject.text("id")
        val name = body.text("name")
        if (!parentExists(parent)) return notFound()
        child(parent, name)?.let { return conflict(it) }
        return Response.Http(200)
    }

    private fun uploadNew(request: Recorded): Response {
        val parts = multipart(request) ?: return Response.Http(400)
        val attributes = Json.parseToJsonElement(parts.getValue("attributes").second.toString(Charsets.UTF_8)).jsonObject
        val name = attributes.text("name")
        val parent = attributes.getValue("parent").jsonObject.text("id")
        val content = parts.getValue("file").second
        if (!parentExists(parent)) return notFound()
        child(parent, name)?.let { return conflict(it) }
        if (request.headers["content-md5"]?.let { it != sha1Hex(content) } == true) {
            return json(400, """{"type":"error","status":400,"code":"bad_digest"}""")
        }
        val file = Item(newId(), "file", name, parent, content, sha1Hex(content))
        items[file.id] = file
        return entries(file)
    }

    private fun uploadVersion(request: Recorded, id: String): Response {
        val parts = multipart(request) ?: return Response.Http(400)
        val item = items[id]?.takeIf { it.type == "file" } ?: return notFound()
        val content = parts.getValue("file").second
        item.content = content
        item.sha1 = sha1Hex(content)
        return entries(item)
    }

    private fun createSession(request: Recorded, fileId: String?): Response {
        if (fileId != null) {
            val item = items[fileId]?.takeIf { it.type == "file" } ?: return notFound()
            val size = request.json().text("file_size").toLong()
            return sessionReply(Upload(parent = null, name = null, fileId = item.id, size = size))
        }
        val body = request.json()
        val parent = body.text("folder_id")
        val name = body.text("file_name")
        val size = body.text("file_size").toLong()
        if (!parentExists(parent)) return notFound()
        child(parent, name)?.let { return conflict(it) }
        return sessionReply(Upload(parent = parent, name = name, fileId = null, size = size))
    }

    private fun sessionReply(upload: Upload): Response {
        val id = "S${ids.incrementAndGet()}"
        sessions[id] = upload
        val totalParts = (upload.size + partSize - 1) / partSize
        return json(201, """{"type":"upload_session","id":"$id","part_size":$partSize,"total_parts":$totalParts}""")
    }

    private fun part(request: Recorded, sessionId: String): Response {
        val session = sessions[sessionId] ?: return notFound()
        val range = request.headers["content-range"] ?: return Response.Http(400)
        val offset = range.removePrefix("bytes ").substringBefore('-').toLong()
        val expected = request.headers["digest"]?.removePrefix("sha=")
        if (expected != sha1Base64(request.body)) return json(400, """{"type":"error","status":400,"code":"invalid_digest"}""")
        val partId = "P$sessionId$offset"
        session.parts[offset] = partId to request.body
        return json(200, """{"part":{"part_id":"$partId","offset":$offset,"size":${request.body.size}}}""")
    }

    private fun listParts(request: Recorded, sessionId: String): Response {
        val session = sessions[sessionId] ?: return notFound()
        val all = session.parts.entries.toList()
        val offset = request.query["offset"]?.toInt() ?: 0
        val limit = request.query["limit"]?.toInt() ?: 1000
        val page = all.drop(offset).take(limit).joinToString(",") { (partOffset, part) ->
            """{"part_id":"${part.first}","offset":$partOffset,"size":${part.second.size},"sha1":"${sha1Hex(part.second)}"}"""
        }
        return json(200, """{"total_count":${all.size},"entries":[$page],"offset":$offset,"limit":$limit}""")
    }

    private fun commit(request: Recorded, sessionId: String): Response {
        val session = sessions[sessionId] ?: return notFound()
        val listed = request.json().getValue("parts").jsonArray.map { it.jsonObject.text("part_id") }
        val ordered = session.parts.entries.filter { (_, part) -> part.first in listed }
        if (ordered.size != listed.size) return json(400, """{"type":"error","status":400,"code":"bad_parts"}""")
        val assembled = ByteArrayOutputStream().apply { ordered.forEach { write(it.value.second) } }.toByteArray()
        if (assembled.size.toLong() != session.size) return json(400, """{"type":"error","status":400,"code":"bad_size"}""")
        if (request.headers["digest"] != "sha=${sha1Base64(assembled)}") {
            return json(400, """{"type":"error","status":400,"code":"invalid_digest"}""")
        }
        sessions.remove(sessionId)
        val file = session.fileId?.let { items.getValue(it) } ?: run {
            session.parent?.let { parent -> child(parent, session.name.orEmpty()) }?.let { return conflict(it) }
            Item(newId(), "file", session.name.orEmpty(), session.parent.orEmpty(), assembled, sha1Hex(assembled))
                .also { items[it.id] = it }
        }
        file.content = assembled
        file.sha1 = sha1Hex(assembled)
        return entries(file)
    }

    private fun entries(file: Item): Response.Http = json(
        201,
        """{"entries":[{"type":"file","id":"${file.id}","name":"${file.name}","size":${file.content.size},""" +
            """"sha1":"${file.sha1}"}]}""",
    )

    private fun conflict(item: Item): Response.Http {
        val sha1 = if (conflictsCarrySha1 && item.type == "file") ",\"sha1\":\"${item.sha1}\"" else ""
        return json(
            409,
            """{"type":"error","status":409,"code":"item_name_in_use","message":"Item with the same name already exists",""" +
                """"context_info":{"conflicts":{"type":"${item.type}","id":"${item.id}","name":"${item.name}",""" +
                """"size":${item.content.size}$sha1}}}""",
        )
    }

    private fun notFound(): Response.Http = json(404, """{"type":"error","status":404,"code":"not_found"}""")

    private fun parentExists(id: String): Boolean = id == "0" || items[id]?.type == "folder"

    /** The parts of a multipart body by their `name`, with their headers and bytes. Null when the body is malformed. */
    private fun multipart(request: Recorded): Map<String, Pair<String, ByteArray>>? {
        val boundary = request.headers["content-type"]?.substringAfter("boundary=", "") ?: return null
        if (boundary.isEmpty()) return null
        val text = String(request.body, Charsets.ISO_8859_1)
        val opening = "--$boundary\r\n"
        val closing = "\r\n--$boundary--\r\n"
        if (!text.startsWith(opening) || !text.endsWith(closing)) return null
        val inner = text.removePrefix(opening).removeSuffix(closing)
        val result = LinkedHashMap<String, Pair<String, ByteArray>>()
        for (piece in inner.split("\r\n--$boundary\r\n")) {
            val headers = piece.substringBefore("\r\n\r\n")
            val content = piece.substringAfter("\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
            val name = NAME_OF_PART.find(headers)?.groupValues?.get(1) ?: return null
            result[name] = headers to content
        }
        return result
    }

    private fun newId(): String = ids.incrementAndGet().toString()

    private fun JsonObject.text(name: String): String = getValue(name).jsonPrimitive.content

    private fun Regex.groupOf(path: String): String? = matchEntire(path)?.groupValues?.get(1)

    companion object {
        const val CLIENT_ID = "boxclient12345"
        const val CLIENT_SECRET = "boxsecret67890"
        const val REFRESH_TOKEN = "refresh-0"

        /** Small enough that a 250 KB file is three parts. */
        const val PART_SIZE = 100_000L

        private val FOLDER_ITEMS = Regex("/2\\.0/folders/([0-9]+)/items")
        private val FILE_INFO = Regex("/2\\.0/files/([0-9]+)")
        private val VERSION_CONTENT = Regex("/upload/2\\.0/files/([0-9]+)/content")
        private val VERSION_SESSIONS = Regex("/upload/2\\.0/files/([0-9]+)/upload_sessions")
        private val SESSION = Regex("/upload/2\\.0/files/upload_sessions/([A-Za-z0-9]+)")
        private val SESSION_PARTS = Regex("/upload/2\\.0/files/upload_sessions/([A-Za-z0-9]+)/parts")
        private val SESSION_COMMIT = Regex("/upload/2\\.0/files/upload_sessions/([A-Za-z0-9]+)/commit")
        private val NAME_OF_PART = Regex("name=\"([^\"]+)\"")
    }
}
