// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.notion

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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.time.Instant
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
 * Notion's API on 127.0.0.1, for the endpoints this destination calls (phase 7.4). The JDK's `HttpServer`, as the Drive tests use.
 *
 * It keeps the state a test asserts on: the pages created under each parent, the file uploads and the bytes each part held. [faults]
 * replace the normal answer for matching requests, for a rate limit, a refused token or a dropped connection.
 */
class FakeNotionServer : AutoCloseable {
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val executor = Executors.newCachedThreadPool()
    private var closed = false

    val base: String

    /** The API base the destination is pointed at. */
    val apiBase: String get() = "$base/v1"

    val validTokens: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().apply { add(TOKEN) }
    val sharedPages: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().apply { add(PAGE_ID) }
    val requests = CopyOnWriteArrayList<Recorded>()
    val faults = CopyOnWriteArrayList<Fault>()
    val pages = CopyOnWriteArrayList<Page>()
    val uploads = ConcurrentHashMap<String, Upload>()
    private val ids = AtomicInteger()

    init {
        server.executor = executor
        server.createContext("/") { exchange -> serve(exchange) }
        server.start()
        base = "http://127.0.0.1:${server.address.port}"
    }

    class Recorded(
        val method: String,
        val path: String,
        val query: String?,
        val headers: Map<String, String>,
        val body: ByteArray,
    ) {
        val text: String get() = body.toString(Charsets.UTF_8)
    }

    class Response(val code: Int, val headers: Map<String, String> = emptyMap(), val body: String = "")

    class Fault(val matches: (Recorded) -> Boolean, var times: Int, val respond: (Recorded) -> Response)

    class Upload(val id: String, val filename: String, val contentType: String, val parts: Int?) {
        val held = ConcurrentHashMap<Int, ByteArray>()
        var single: ByteArray? = null
        var completed: ByteArray? = null
        var status: String = "pending"
    }

    class Page(val id: String, val parent: String, val title: String, val children: JsonArray, val createdTime: String)

    fun fault(times: Int = 1, matches: (Recorded) -> Boolean, respond: (Recorded) -> Response) {
        faults += Fault(matches, times, respond)
    }

    fun requestsTo(method: String, path: String): List<Recorded> = requests.filter { it.method == method && it.path == path }

    /** Every page the destination created, in order. */
    fun pagesUnder(parent: String): List<Page> = pages.filter { it.parent == parent }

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
            val recorded = Recorded(
                method = exchange.requestMethod,
                path = exchange.requestURI.path,
                query = exchange.requestURI.rawQuery,
                headers = headers,
                body = body,
            )
            requests += recorded
            val fault = faults.firstOrNull { it.times > 0 && it.matches(recorded) }
            val response = if (fault != null) {
                fault.times--
                fault.respond(recorded)
            } else {
                route(recorded)
            }
            response.headers.forEach { (name, value) -> exchange.responseHeaders.add(name, value) }
            exchange.responseHeaders.add("Content-Type", "application/json")
            val bytes = response.body.toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(response.code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            if (bytes.isNotEmpty()) exchange.responseBody.write(bytes)
            exchange.close()
        } catch (error: Throwable) {
            exchange.close()
        }
    }

    /** What the real API answers, for the request as it arrived. */
    fun route(request: Recorded): Response {
        val bearer = request.headers["authorization"]?.removePrefix("Bearer ")
        if (bearer == null || bearer !in validTokens) return error(401, "unauthorized", "API token is invalid.")
        if (request.headers["notion-version"] != NotionClient.NOTION_VERSION) {
            return error(400, "validation_error", "Missing or unknown Notion-Version.")
        }
        val path = request.path.removePrefix("/v1")
        return when {
            request.method == "GET" && path == "/users/me" -> {
                json(200, botJson())
            }

            request.method == "GET" && path.startsWith("/pages/") -> {
                if (path.removePrefix("/pages/") in sharedPages)
                    json(200, """{"object":"page","id":"${path.removePrefix("/pages/")}"}""")
                else
                    error(404, "object_not_found", "Could not find page.")
            }

            request.method == "POST" && path == "/file_uploads" -> {
                createUpload(request)
            }

            request.method == "POST" && SEND.matchEntire(path) != null -> {
                sendPart(request, SEND.matchEntire(path)!!.groupValues[1])
            }

            request.method == "POST" && COMPLETE.matchEntire(path) != null -> {
                complete(COMPLETE.matchEntire(path)!!.groupValues[1])
            }

            request.method == "GET" && CHILDREN.matchEntire(path) != null -> {
                children(CHILDREN.matchEntire(path)!!.groupValues[1])
            }

            request.method == "POST" && path == "/pages" -> {
                createPage(request)
            }

            else -> {
                error(404, "object_not_found", "No such endpoint: ${request.method} $path")
            }
        }
    }

    private fun botJson(): String = buildJsonObject {
        put("object", "user")
        put("id", BOT_ID)
        put("name", "OpenScanner")
        put("type", "bot")
        putJsonObject("bot") {
            put("workspace_name", WORKSPACE)
        }
    }.toString()

    private fun createUpload(request: Recorded): Response {
        val json = parse(request.text)
        val multi = json["mode"]?.jsonPrimitive?.content == "multi_part"
        val parts = if (multi) json["number_of_parts"]?.jsonPrimitive?.content?.toIntOrNull() else null
        val upload = Upload(
            id = "upload-${ids.incrementAndGet()}",
            filename = json["filename"]?.jsonPrimitive?.content.orEmpty(),
            contentType = json["content_type"]?.jsonPrimitive?.content.orEmpty(),
            parts = parts,
        )
        uploads[upload.id] = upload
        return json(200, """{"object":"file_upload","id":"${upload.id}","status":"pending"}""")
    }

    private fun sendPart(request: Recorded, id: String): Response {
        val upload = uploads[id] ?: return error(404, "object_not_found", "No such upload.")
        val boundary =
            request.headers["content-type"]?.substringAfter("boundary=", "") ?: return error(400, "validation_error", "No boundary.")
        val fields = MultipartForm.parse(request.body, boundary) ?: return error(400, "validation_error", "Malformed multipart.")
        val file = fields["file"] ?: return error(400, "validation_error", "No file part.")
        val part = fields["part_number"]?.toString(Charsets.UTF_8)?.trim()?.toIntOrNull()
        if (part == null) {
            upload.single = file
            upload.status = "uploaded"
        } else {
            upload.held[part] = file
        }
        return json(200, """{"object":"file_upload","id":"$id","status":"${upload.status}"}""")
    }

    private fun complete(id: String): Response {
        val upload = uploads[id] ?: return error(404, "object_not_found", "No such upload.")
        val expected = upload.parts ?: return error(400, "validation_error", "Not a multi-part upload.")
        if ((1..expected).any { upload.held[it] == null }) return error(400, "validation_error", "Parts are missing.")
        val all = ByteArrayOutputStream()
        for (number in 1..expected) all.write(upload.held.getValue(number))
        upload.completed = all.toByteArray()
        upload.status = "uploaded"
        return json(200, """{"object":"file_upload","id":"$id","status":"uploaded"}""")
    }

    private fun children(parent: String): Response {
        val results = buildJsonArray {
            for (page in pages.filter { it.parent == parent }) {
                add(
                    buildJsonObject {
                        put("object", "block")
                        put("id", page.id)
                        put("type", "child_page")
                        put("created_time", page.createdTime)
                        putJsonObject("created_by") {
                            put("object", "user")
                            put("id", BOT_ID)
                        }
                        putJsonObject("child_page") { put("title", page.title) }
                    },
                )
            }
            // A page's own content blocks, as Notion lists them under the page: the reference a retry looks for is one of them.
            for (block in pages.firstOrNull { it.id == parent }?.children.orEmpty()) add(block)
        }
        return json(
            200,
            buildJsonObject {
                put("object", "list")
                put("results", results)
                put("has_more", false)
                put("next_cursor", null as String?)
            }.toString(),
        )
    }

    private fun createPage(request: Recorded): Response {
        val json = parse(request.text)
        val parent =
            json["parent"]?.jsonObject?.get("page_id")?.jsonPrimitive?.content ?: return error(400, "validation_error", "No parent.")
        if (parent !in sharedPages) return error(404, "object_not_found", "Could not find parent.")
        val title = json["properties"]?.jsonObject?.get("title")?.jsonObject?.get("title")?.jsonArray
            ?.firstOrNull()?.jsonObject?.get("text")?.jsonObject?.get("content")?.jsonPrimitive?.content.orEmpty()
        val children = json["children"]?.jsonArray ?: JsonArray(emptyList())
        if (children.size > NotionBlocks.MAX_CHILDREN) return error(400, "validation_error", "Too many children.")
        val page = Page(
            id = "page-${ids.incrementAndGet()}",
            parent = parent,
            title = title,
            children = children,
            createdTime = Instant.now().toString(),
        )
        pages += page
        return json(200, """{"object":"page","id":"${page.id}","created_time":"${page.createdTime}"}""")
    }

    private fun error(code: Int, kind: String, message: String): Response =
        Response(code, body = """{"object":"error","status":$code,"code":"$kind","message":"$message"}""")

    private fun json(code: Int, body: String): Response = Response(code, body = body)

    private fun parse(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    companion object {
        const val TOKEN = "ntn_test_token"
        const val BOT_ID = "b0a7c0de-0000-4000-8000-000000000001"
        const val WORKSPACE = "Home workspace"

        /** The parent page, dashed, as [NotionIds.pageIdOf] returns it. */
        const val PAGE_ID = "01234567-89ab-cdef-0123-456789abcdef"

        private val SEND = Regex("/file_uploads/([^/]+)/send")
        private val COMPLETE = Regex("/file_uploads/([^/]+)/complete")
        private val CHILDREN = Regex("/blocks/([^/]+)/children")
    }
}

/** A `multipart/form-data` body split into its named parts, with the bytes each carries. */
object MultipartForm {
    fun parse(body: ByteArray, boundary: String): Map<String, ByteArray>? {
        val text = String(body, Charsets.ISO_8859_1)
        val delimiter = "--$boundary"
        if (!text.startsWith("$delimiter\r\n") || !text.endsWith("\r\n$delimiter--\r\n")) return null
        val inner = text.removePrefix("$delimiter\r\n").removeSuffix("\r\n$delimiter--\r\n")
        val fields = LinkedHashMap<String, ByteArray>()
        for (part in inner.split("\r\n$delimiter\r\n")) {
            val headers = part.substringBefore("\r\n\r\n")
            val content = part.substringAfter("\r\n\r\n")
            val name = Regex("""name="([^"]+)"""").find(headers)?.groupValues?.get(1) ?: return null
            fields[name] = content.toByteArray(Charsets.ISO_8859_1)
        }
        return fields
    }
}
