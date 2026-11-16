// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.microsoft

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

fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/** Splits a `multipart` body into (headers, content) parts, the way Microsoft reads it. */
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

/**
 * Microsoft's token endpoint and enough of Microsoft Graph to upload, pick and write OneNote pages against, on
 * 127.0.0.1 (FR-SND-009,
 * FR-SND-014).
 *
 * The JDK's own `HttpServer`, as Drive's fake is. It keeps real state: OneDrive and SharePoint items by drive and path,
 * upload sessions
 * and the bytes each holds, notebooks, sections and pages. A test asserts on what ended up "in Microsoft", not only on
 * what was sent.
 * [faults] replace the normal answer for requests that match, to model a dropped connection, a rate limit or a 401.
 */
class FakeGraphServer : AutoCloseable {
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

    val graph: String get() = "$base/v1.0"

    fun settings(clientId: String = CLIENT_ID): MicrosoftSettings = MicrosoftSettings(
        clientId = clientId,
        authorizationEndpoint = "$base/authorize",
        tokenEndpoint = "$base/token",
        graphBase = graph,
        trustedSessionPrefixes = listOf(base),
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

    /** A file in a drive: `drive` is `approot` or the library's id, `path` is the item's path under it. */
    class Item(val id: String, val drive: String, val path: String, var content: ByteArray) {
        val name: String get() = path.substringAfterLast('/')
    }

    /** An upload session: where its bytes go, and the file they make. */
    class Session(val drive: String, val path: String, val conflict: String) {
        val received = ByteArrayOutputStream()
        var finished = false
    }

    /** A notebook, section or page as Graph lists it. */
    class Named(
        val id: String,
        val name: String,
        val parent: String?,
        val createdDateTime: String,
        val html: String?,
        val file: ByteArray?,
    )

    val requests = CopyOnWriteArrayList<Recorded>()
    val faults = CopyOnWriteArrayList<Fault>()
    val items = CopyOnWriteArrayList<Item>()
    val sessions = ConcurrentHashMap<String, Session>()
    val notebooks = CopyOnWriteArrayList<Named>()
    val sections = CopyOnWriteArrayList<Named>()
    val pages = CopyOnWriteArrayList<Named>()

    /** The sites and their libraries the picker lists: site id to (drive id, library name). */
    val libraries: Map<String, List<Pair<String, String>>> = mapOf(
        "site-1" to listOf("drive-1" to "Documents", "drive-2" to "Receipts"),
        "site-2" to emptyList(),
    )

    /** Refresh tokens the token endpoint accepts. */
    val validRefreshTokens: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().apply { add(REFRESH_TOKEN) }

    /** Access tokens Microsoft accepts; every token the endpoint issues is added. */
    val validAccessTokens: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The authorization code the token endpoint will exchange. */
    var expectedCode: String = "auth-code-1"

    /** The `scope` a token reply reports, which a person can narrow on the consent page. */
    var grantedScope: String = DEFAULT_SCOPE

    private val ids = AtomicInteger()
    private val issued = AtomicInteger()

    fun fault(times: Int = 1, matches: (Recorded) -> Boolean, respond: (Recorded) -> Response) {
        faults += Fault(matches, times, respond)
    }

    fun requestsTo(path: String): List<Recorded> = requests.filter { it.path == path }

    fun item(drive: String, path: String): Item? = items.firstOrNull { it.drive == drive && it.path == path }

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
        if (request.path.startsWith("/upload/session/")) return session(request)
        val bearer = request.headers["authorization"]?.removePrefix("Bearer ")
        if (bearer == null || bearer !in validAccessTokens) {
            return json(401, """{"error":{"code":"InvalidAuthenticationToken"}}""")
        }
        val path = request.path.removePrefix("/v1.0")
        return when {
            request.path == "/v1.0/me" -> me()
            request.path == "/v1.0/sites" && request.method == "GET" -> sites()
            SITE_DRIVES.matches(path) -> drives(SITE_DRIVES.find(path)!!.groupValues[1])
            path == "/me/onenote/sections" && request.method == "GET" -> named(sections)
            path == "/me/onenote/notebooks" && request.method == "GET" -> named(notebooks)
            path == "/me/onenote/notebooks" && request.method == "POST" -> create(notebooks, request, parent = null)
            NOTEBOOK_SECTIONS.matches(path) -> notebookSections(request, path)
            SECTION_PAGES.matches(path) -> sectionPages(request, path)
            PAGE_CONTENT.matches(path) -> pageContent(path)
            DRIVE_ITEM.matches(path) -> driveItem(request, DRIVE_ITEM.find(path)!!)
            else -> Response.Http(404)
        }
    }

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
                json(400, """{"error":"invalid_grant","error_description":"The refresh token has expired."}""")
            }

            else -> json(400, """{"error":"unsupported_grant_type"}""")
        }
    }

    private fun issueAccessToken(): String = "access-${issued.incrementAndGet()}".also { validAccessTokens += it }

    private fun me(): Response =
        json(200, """{"userPrincipalName":"person@example.com","mail":"person@example.com"}""")

    private fun sites(): Response = json(
        200,
        """{"value":[{"id":"site-1","displayName":"Contoso Team"},{"id":"site-2","displayName":"Empty Site"}]}""",
    )

    private fun drives(siteId: String): Response {
        val listed = libraries[siteId].orEmpty().map { (id, name) -> """{"id":"$id","name":"$name"}""" }
        return json(200, """{"value":[${listed.joinToString(",")}]}""")
    }

    private fun named(list: List<Named>): Response = json(
        200,
        """{"value":[${list.joinToString(",") { """{"id":"${it.id}","displayName":"${it.name}"}""" }}]}""",
    )

    /** Creates an item of [list] from the JSON `displayName` in the request body. */
    private fun create(list: MutableList<Named>, request: Recorded, parent: String?): Response {
        val name = Json.parseToJsonElement(request.text).jsonObject["displayName"]!!.jsonPrimitive.content
        val created = Named(
            id = "res-${ids.incrementAndGet()}",
            name = name,
            parent = parent,
            createdDateTime = "2026-10-19T10:00:00Z",
            html = null,
            file = null,
        )
        list += created
        return json(201, """{"id":"${created.id}","displayName":"${created.name}"}""")
    }

    private fun notebookSections(request: Recorded, path: String): Response {
        val notebook = NOTEBOOK_SECTIONS.find(path)!!.groupValues[1]
        return when (request.method) {
            "GET" -> named(sections.filter { it.parent == notebook })
            else -> create(sections, request, parent = notebook)
        }
    }

    /** A page's HTML, as OneNote returns it from its content endpoint: the marker a retry looks for is in it. */
    private fun pageContent(path: String): Response {
        val id = PAGE_CONTENT.find(path)!!.groupValues[1]
        val page = pages.firstOrNull { it.id == id } ?: return Response.Http(404)
        return Response.Http(200, body = (page.html ?: "").toByteArray(Charsets.UTF_8))
    }

    /** A section's pages (GET, with `$filter` honoured for `title eq`) or a new page (POST, multipart). */
    private fun sectionPages(request: Recorded, path: String): Response {
        val section = SECTION_PAGES.find(path)!!.groupValues[1]
        if (request.method == "GET") {
            val title = request.query["\$filter"]?.let { filter ->
                Regex("title eq '(.*)'").find(filter)?.groupValues?.get(1)?.replace("''", "'")
            }
            val listed = pages.filter { it.parent == section && (title == null || it.name == title) }
            return json(
                200,
                """{"value":[${listed.joinToString(",") {
                    """{"id":"${it.id}","title":"${it.name}","createdDateTime":"${it.createdDateTime}"}"""
                }}]}""",
            )
        }
        val boundary = request.headers["content-type"]?.substringAfter("boundary=", "") ?: return Response.Http(400)
        val parts = MultipartParts.split(request.body, boundary) ?: return Response.Http(400)
        val presentation = parts.firstOrNull { it.first.contains("name=\"Presentation\"") }?.second
            ?: return Response.Http(400)
        val file = parts.firstOrNull { it.first.contains("name=\"fileBlock\"") }?.second ?: return Response.Http(400)
        val html = presentation.toString(Charsets.UTF_8)
        val title = Regex("<title>(.*?)</title>").find(html)?.groupValues?.get(1).orEmpty()
        val page = Named(
            id = "page-${ids.incrementAndGet()}",
            name = title,
            parent = section,
            createdDateTime = java.time.Instant.now().toString(),
            html = html,
            file = file,
        )
        pages += page
        return json(201, """{"id":"${page.id}","title":"${page.name}"}""")
    }

    private fun driveItem(request: Recorded, match: MatchResult): Response {
        val drive = match.groupValues[1].let { if (it.startsWith("drives/")) match.groupValues[2] else "approot" }
        val path = match.groupValues[3]
        val suffix = match.groupValues[4]
        val existing = item(drive, path)
        return when {
            suffix.isEmpty() && request.method == "GET" -> {
                if (existing == null) {
                    Response.Http(404)
                } else {
                    json(200, itemJson(existing))
                }
            }

            suffix == "/content" && request.method == "PUT" -> {
                write(
                    drive = drive,
                    path = path,
                    content = request.body,
                    conflict = request.query["@microsoft.graph.conflictBehavior"] ?: "rename",
                )
            }

            suffix == "/createUploadSession" && request.method == "POST" -> {
                val conflict = Json.parseToJsonElement(request.text).jsonObject["item"]!!.jsonObject
                    .get("@microsoft.graph.conflictBehavior")!!.jsonPrimitive.content
                val id = "session-${ids.incrementAndGet()}"
                sessions[id] = Session(drive = drive, path = path, conflict = conflict)
                json(200, """{"uploadUrl":"$base/upload/session/$id","expirationDateTime":"2026-11-01T00:00:00Z"}""")
            }

            else -> {
                Response.Http(404)
            }
        }
    }

    /** Writes [content] at a path under the conflict rule. Returns the item as Graph returns it. */
    private fun write(drive: String, path: String, content: ByteArray, conflict: String): Response {
        val existing = item(drive, path)
        if (existing == null) return json(201, itemJson(store(drive, path, content)))
        return when (conflict) {
            "replace" -> {
                existing.content = content
                json(200, itemJson(existing))
            }

            "rename" -> {
                json(201, itemJson(store(drive, renamed(path), content)))
            }

            else -> {
                Response.Http(409, body = """{"error":{"code":"nameAlreadyExists"}}""".toByteArray())
            }
        }
    }

    private fun store(drive: String, path: String, content: ByteArray): Item =
        Item("item-${ids.incrementAndGet()}", drive, path, content).also { items += it }

    /** `Receipts/a.pdf` becomes `Receipts/a (1).pdf`, the rename Graph applies. */
    private fun renamed(path: String): String {
        val folder = path.substringBeforeLast('/', missingDelimiterValue = "")
        val name = path.substringAfterLast('/')
        val stem = name.substringBeforeLast('.', missingDelimiterValue = name)
        val extension = name.substringAfterLast('.', missingDelimiterValue = "")
        val fresh = if (extension.isEmpty()) "$stem (1)" else "$stem (1).$extension"
        return if (folder.isEmpty()) fresh else "$folder/$fresh"
    }

    /** A chunk of an upload session, or a status query. Chunks are appended in order; the last one writes the file. */
    private fun session(request: Recorded): Response {
        val id = request.path.substringAfterLast('/')
        val session = sessions[id] ?: return Response.Http(404)
        if (session.finished) return Response.Http(404)
        if (request.method == "GET") {
            return json(200, """{"nextExpectedRanges":["${session.received.size()}-"]}""")
        }
        val range = request.headers["content-range"] ?: return Response.Http(400)
        val first = range.removePrefix("bytes ").substringBefore('-').toLong()
        val total = range.substringAfter('/').toLong()
        if (first != session.received.size().toLong()) return Response.Http(416)
        session.received.write(request.body)
        val size = session.received.size().toLong()
        if (size < total) return json(202, """{"nextExpectedRanges":["$size-"]}""")
        session.finished = true
        return write(session.drive, session.path, session.received.toByteArray(), session.conflict)
    }

    private fun itemJson(item: Item): String =
        """{"id":"${item.id}","name":"${item.name}","size":${item.content.size},""" +
            """"file":{"hashes":{"quickXorHash":"${QuickXorHash.of(item.content)}"}}}"""

    fun json(code: Int, body: String): Response = Response.Http(code, body = body.toByteArray(Charsets.UTF_8))

    companion object {
        const val CLIENT_ID = "11111111-2222-3333-4444-555555555555"
        const val REFRESH_TOKEN = "refresh-1"
        const val DEFAULT_SCOPE =
            "offline_access User.Read Files.ReadWrite.AppFolder Sites.ReadWrite.All Notes.Create Notes.ReadWrite"

        private val SITE_DRIVES = Regex("""/sites/([^/]+)/drives""")
        private val NOTEBOOK_SECTIONS = Regex("""/me/onenote/notebooks/([^/]+)/sections""")
        private val SECTION_PAGES = Regex("""/me/onenote/sections/([^/]+)/pages""")
        private val PAGE_CONTENT = Regex("""/me/onenote/pages/([^/]+)/content""")

        /**
         * `/me/drive/special/approot:/<path>:` or `/drives/<id>/root:/<path>:`, with an optional `/content` or
         * `/createUploadSession`.
         */
        private val DRIVE_ITEM = Regex(
            """^/(me/drive/special/approot|drives/([^/]+)/root):/(.*):(/content|/createUploadSession)?$""",
        )
    }
}
