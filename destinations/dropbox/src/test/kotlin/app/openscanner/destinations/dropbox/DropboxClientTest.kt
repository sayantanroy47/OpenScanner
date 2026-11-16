// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.dropbox

import app.openscanner.core.security.EgressConsent
import app.openscanner.core.security.EgressOutcome
import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.security.InMemoryEgressAuditLog
import app.openscanner.destinations.dropbox.FakeDropboxServer.Recorded
import app.openscanner.destinations.dropbox.FakeDropboxServer.Response
import app.openscanner.feature.sendto.api.ConflictPolicy
import app.openscanner.feature.sendto.api.ReasonKeys
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

/**
 * Uploads against a loopback Dropbox (FR-SND-009, NFR-REL-003): single requests, upload sessions with offsets, resumption after a
 * cut, the content-hash check, each conflict policy, the error table, and the egress ledger.
 *
 * Chunks are 100 KB here and the single-request limit is the same size, so a 300 KB file is a start, an append and a finish.
 */
class DropboxClientTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val server = FakeDropboxServer()
    private val vault = InMemorySecretVault().apply {
        write(DropboxVaultNames.REFRESH_TOKEN, FakeDropboxServer.REFRESH_TOKEN)
    }
    private val audit = InMemoryEgressAuditLog()

    private fun client(
        consent: EgressConsent = EgressConsent.Destinations,
        chunk: Long = CHUNK,
        single: Long = CHUNK,
    ): DropboxClient {
        val settings = server.settings()
        val http = loopbackHttp(audit, consent)
        return DropboxClient(
            http = http,
            tokens = DropboxAuth(settings, vault, http),
            rpcBase = settings.rpcBase,
            contentBase = settings.contentBase,
            chunkBytes = chunk,
            singleMaxBytes = single,
        )
    }

    @After
    fun stop() = server.close()

    private fun source(size: Int, seed: Int = size, name: String = "scan-$size-$seed.pdf"): File =
        temp.newFile(name).apply { writeBytes(Random(seed).nextBytes(size)) }

    private fun request(
        file: File,
        name: String,
        conflict: ConflictPolicy = ConflictPolicy.KEEP_BOTH,
        subfolder: String? = null,
        resumeToken: String? = null,
        onProgress: suspend (Long) -> Unit = {},
    ) = UploadRequest(
        file = file,
        displayName = name,
        mimeType = "application/pdf",
        contentHash = sha256(file.readBytes()),
        resumeToken = resumeToken,
        subfolder = subfolder,
        conflict = conflict,
        onProgress = onProgress,
    )

    private fun uploads(): List<Recorded> = server.requests.filter { it.path == "/content/2/files/upload" }

    private fun contentRequests(): List<Recorded> = server.requests.filter { it.path.startsWith("/content/2/") }

    private fun JsonObject.text(name: String): String = getValue(name).jsonPrimitive.content

    private fun cursorOf(request: Recorded): JsonObject = request.apiArg().getValue("cursor").jsonObject

    // ------------------------------------------------------------------------------------------------------------
    // Single requests
    // ------------------------------------------------------------------------------------------------------------

    @Test
    fun `a small file goes up in one request with its path, mode and bytes`() = runTest {
        val file = source(1_000)

        val result = client().upload(request(file, "Receipt 12.pdf", ConflictPolicy.REPLACE))

        val upload = uploads().single()
        assertThat(upload.headers["content-type"]).isEqualTo("application/octet-stream")
        assertThat(upload.apiArg().text("path")).isEqualTo("/Receipt 12.pdf")
        assertThat(upload.apiArg().text("mode")).isEqualTo("add")
        assertThat(upload.apiArg().text("autorename")).isEqualTo("false")
        assertThat(upload.body).isEqualTo(file.readBytes())
        val stored = server.files.getValue("/Receipt 12.pdf")
        assertThat(result).isEqualTo(UploadResult.Stored(stored.id, 1_000))
    }

    @Test
    fun `the upload carries the bearer token`() = runTest {
        client().upload(request(source(10), "a.pdf"))

        assertThat(uploads().single().headers["authorization"]).isEqualTo("Bearer access-1")
    }

    @Test
    fun `a name with non-ASCII letters is escaped in the argument header and stored under its real name`() = runTest {
        val name = "Rechnung für Müller.pdf"

        client().upload(request(source(50), name))

        val header = uploads().single().headers.getValue("dropbox-api-arg")
        assertThat(header).doesNotContain("ü")
        assertThat(header).contains("\\u00fc")
        assertThat(server.files).containsKey("/$name")
    }

    @Test
    fun `a subfolder becomes the leading path segments inside the app folder`() = runTest {
        client().upload(request(source(10), "Receipt 12.pdf", subfolder = "Receipts/2026"))

        assertThat(uploads().single().apiArg().text("path")).isEqualTo("/Receipts/2026/Receipt 12.pdf")
        assertThat(server.files).containsKey("/Receipts/2026/Receipt 12.pdf")
    }

    @Test
    fun `the existence check asks for the metadata of the path first`() = runTest {
        client().upload(request(source(10), "a.pdf"))

        val check = server.requestsTo("/2/files/get_metadata").single()
        assertThat(check.text).contains("\"path\":\"/a.pdf\"")
    }

    // ------------------------------------------------------------------------------------------------------------
    // Idempotency and the conflict policies (D5, NFR-REL-003)
    // ------------------------------------------------------------------------------------------------------------

    @Test
    fun `a file with the same content already at the path is reported without uploading`() = runTest {
        val file = source(500)
        val client = client()
        val first = client.upload(request(file, "Receipt.pdf"))
        server.requests.clear()

        val second = client.upload(request(file, "Receipt.pdf"))

        assertThat(second).isEqualTo(first)
        assertThat(uploads()).isEmpty()
    }

    @Test
    fun `keep both writes beside a different file under the next free name`() = runTest {
        server.files["/Scan.pdf"] = FakeDropboxServer.StoredFile("id:old", "/Scan.pdf", "old".toByteArray())
        val file = source(300)

        val result = client().upload(request(file, "Scan.pdf", ConflictPolicy.KEEP_BOTH))

        val copy = server.files.getValue("/Scan (1).pdf")
        assertThat(copy.content).isEqualTo(file.readBytes())
        assertThat(result).isEqualTo(UploadResult.Stored(copy.id, 300))
        assertThat(server.files.getValue("/Scan.pdf").content).isEqualTo("old".toByteArray())
    }

    @Test
    fun `a retry under keep both finds its own earlier copy and does not make another`() = runTest {
        server.files["/Scan.pdf"] = FakeDropboxServer.StoredFile("id:old", "/Scan.pdf", "old".toByteArray())
        val file = source(300)
        val client = client()
        val first = client.upload(request(file, "Scan.pdf", ConflictPolicy.KEEP_BOTH))
        server.requests.clear()

        val second = client.upload(request(file, "Scan.pdf", ConflictPolicy.KEEP_BOTH))

        assertThat(second).isEqualTo(first)
        assertThat(uploads()).isEmpty()
        assertThat(server.files.keys).containsExactly("/Scan.pdf", "/Scan (1).pdf")
    }

    @Test
    fun `replace overwrites the file that has the name`() = runTest {
        server.files["/Scan.pdf"] = FakeDropboxServer.StoredFile("id:old", "/Scan.pdf", "old".toByteArray())
        val file = source(300)

        val result = client().upload(request(file, "Scan.pdf", ConflictPolicy.REPLACE))

        assertThat(uploads().single().apiArg().text("mode")).isEqualTo("overwrite")
        assertThat(server.files.getValue("/Scan.pdf").content).isEqualTo(file.readBytes())
        assertThat(result).isEqualTo(UploadResult.Stored("id:old", 300))
    }

    @Test
    fun `skip leaves the existing file alone and reports it as the send`() = runTest {
        server.files["/Scan.pdf"] = FakeDropboxServer.StoredFile("id:old", "/Scan.pdf", "old".toByteArray())

        val result = client().upload(request(source(300), "Scan.pdf", ConflictPolicy.SKIP))

        assertThat(result).isEqualTo(UploadResult.Stored("id:old", 3))
        assertThat(uploads()).isEmpty()
        assertThat(server.files.getValue("/Scan.pdf").content).isEqualTo("old".toByteArray())
    }

    @Test
    fun `a conflict that appears after the check is retried, so the next attempt applies the policy`() = runTest {
        server.fault(matches = { it.path == "/content/2/files/upload" }) {
            server.json(409, """{"error_summary":"path/conflict/file/..","error":{}}""")
        }

        assertThat(client().upload(request(source(20), "a.pdf", ConflictPolicy.REPLACE)))
            .isEqualTo(UploadResult.Retry(DropboxReasons.CONFLICT))
    }

    @Test
    fun `copy names put the number before the extension`() {
        assertThat(DropboxClient.copyName("Scan.pdf", 2)).isEqualTo("Scan (2).pdf")
        assertThat(DropboxClient.copyName("Notes", 1)).isEqualTo("Notes (1)")
        assertThat(DropboxClient.copyName(".hidden", 1)).isEqualTo(".hidden (1)")
    }

    @Test
    fun `paths drop empty and blank subfolder segments`() {
        assertThat(DropboxClient.pathFor(null, "a.pdf")).isEqualTo("/a.pdf")
        assertThat(DropboxClient.pathFor("/Receipts//2026/ ", "a.pdf")).isEqualTo("/Receipts/2026/a.pdf")
    }

    @Test
    fun `the argument header is printable ASCII with non-ASCII escaped`() {
        val arg = buildJsonObject { put("path", "/ü.pdf") }

        assertThat(DropboxClient.apiArg(arg)).isEqualTo("{\"path\":\"/\\u00fc.pdf\"}")
    }

    // ------------------------------------------------------------------------------------------------------------
    // Upload sessions
    // ------------------------------------------------------------------------------------------------------------

    @Test
    fun `a large file opens a session, appends chunks and commits on the last one`() = runTest {
        val file = source(SIZE)
        val progress = mutableListOf<Long>()

        val result = client(chunk = CHUNK, single = CHUNK)
            .upload(request(file, "Big.pdf", onProgress = { progress += it }))

        val paths = contentRequests().map { it.path }
        assertThat(paths).containsExactly(
            "/content/2/files/upload_session/start",
            "/content/2/files/upload_session/append_v2",
            "/content/2/files/upload_session/finish",
        ).inOrder()
        assertThat(contentRequests()[1].apiArg().getValue("cursor").jsonObject.text("offset")).isEqualTo("$CHUNK")
        val finish = contentRequests().last()
        assertThat(cursorOf(finish).text("offset")).isEqualTo("${2 * CHUNK}")
        assertThat(finish.apiArg().getValue("commit").jsonObject.text("path")).isEqualTo("/Big.pdf")
        val stored = server.files.getValue("/Big.pdf")
        assertThat(stored.content).isEqualTo(file.readBytes())
        assertThat(result).isEqualTo(UploadResult.Stored(stored.id, SIZE.toLong()))
        assertThat(progress).containsExactly(CHUNK, 2 * CHUNK).inOrder()
    }

    @Test
    fun `a chunk whose reply was lost is recognised from the offset Dropbox reports, and sent once`() = runTest {
        val file = source(SIZE)
        server.fault(matches = { it.path.endsWith("/append_v2") }) { request ->
            server.normal(request)
            Response.Drop
        }

        val result = client().upload(request(file, "Big.pdf"))

        val appends = contentRequests().filter { it.path.endsWith("/append_v2") }
        assertThat(appends.map { cursorOf(it).text("offset") }).containsExactly("$CHUNK", "$CHUNK").inOrder()
        assertThat(server.files.getValue("/Big.pdf").content).isEqualTo(file.readBytes())
        assertThat(result).isInstanceOf(UploadResult.Stored::class.java)
    }

    @Test
    fun `a transfer that keeps failing hands back its session, and the next attempt resumes it`() = runTest {
        val file = source(SIZE)
        server.fault(times = 100, matches = { it.path.endsWith("/append_v2") }) { Response.Drop }
        val client = client()

        val first = client.upload(request(file, "Big.pdf"))

        assertThat(first).isInstanceOf(UploadResult.Partial::class.java)
        val partial = first as UploadResult.Partial
        assertThat(partial.sentBytes).isEqualTo(CHUNK)
        assertThat(partial.resumeToken).endsWith(":$CHUNK")
        assertThat(server.files).isEmpty()

        server.faults.clear()
        server.requests.clear()
        val second = client.upload(request(file, "Big.pdf", resumeToken = partial.resumeToken))

        assertThat(contentRequests().map { it.path }).containsExactly(
            "/content/2/files/upload_session/append_v2",
            "/content/2/files/upload_session/finish",
        ).inOrder()
        assertThat(second).isInstanceOf(UploadResult.Stored::class.java)
        assertThat(server.files.getValue("/Big.pdf").content).isEqualTo(file.readBytes())
    }

    @Test
    fun `a session Dropbox no longer knows is started again`() = runTest {
        val file = source(SIZE)

        val result = client().upload(request(file, "Big.pdf", resumeToken = "${sha256(file.readBytes())}|sess-gone:$CHUNK"))

        assertThat(contentRequests().first().path).endsWith("/append_v2")
        assertThat(contentRequests().count { it.path.endsWith("/upload_session/start") }).isEqualTo(1)
        assertThat(result).isInstanceOf(UploadResult.Stored::class.java)
        assertThat(server.files.getValue("/Big.pdf").content).isEqualTo(file.readBytes())
    }

    @Test
    fun `a rate limit in the middle of a session keeps the session at once`() = runTest {
        server.fault(matches = { it.path.endsWith("/append_v2") }) {
            Response.Http(429, mapOf("Retry-After" to "3"))
        }

        val result = client().upload(request(source(SIZE), "Big.pdf"))

        assertThat(result).isInstanceOf(UploadResult.Partial::class.java)
        assertThat((result as UploadResult.Partial).sentBytes).isEqualTo(CHUNK)
        assertThat(contentRequests().count { it.path.endsWith("/append_v2") }).isEqualTo(1)
    }

    // ------------------------------------------------------------------------------------------------------------
    // Errors
    // ------------------------------------------------------------------------------------------------------------

    @Test
    fun `a 401 refreshes the token once and the request succeeds`() = runTest {
        server.fault(matches = { it.path == "/2/files/get_metadata" }) { server.json(401, "{}") }

        val result = client().upload(request(source(100), "a.pdf"))

        assertThat(result).isInstanceOf(UploadResult.Stored::class.java)
        assertThat(server.requestsTo("/token")).hasSize(2)
        assertThat(uploads().single().headers["authorization"]).isEqualTo("Bearer access-2")
    }

    @Test
    fun `a second 401 means sign in again`() = runTest {
        server.fault(times = 2, matches = { it.path == "/2/files/get_metadata" }) { server.json(401, "{}") }

        assertThat(client().upload(request(source(100), "a.pdf"))).isEqualTo(UploadResult.NeedsSignIn)
        assertThat(uploads()).isEmpty()
    }

    @Test
    fun `a 429 asks for a retry after the seconds Dropbox gave`() = runTest {
        server.fault(matches = { it.path == "/content/2/files/upload" }) {
            Response.Http(429, mapOf("Retry-After" to "7"))
        }

        assertThat(client().upload(request(source(100), "a.pdf")))
            .isEqualTo(UploadResult.Retry(DropboxReasons.RATE_LIMITED, 7_000))
    }

    @Test
    fun `a too-many-writes error is a rate limit`() = runTest {
        server.fault(matches = { it.path == "/content/2/files/upload" }) {
            server.json(409, """{"error_summary":"too_many_write_operations/..","error":{}}""")
        }

        assertThat(client().upload(request(source(100), "a.pdf")))
            .isEqualTo(UploadResult.Retry(DropboxReasons.RATE_LIMITED, null))
    }

    @Test
    fun `a full Dropbox is a failure that needs the person, not a retry`() = runTest {
        server.fault(matches = { it.path == "/content/2/files/upload" }) {
            server.json(409, """{"error_summary":"path/insufficient_space/..","error":{}}""")
        }

        assertThat(client().upload(request(source(100), "a.pdf")))
            .isEqualTo(UploadResult.Failed(DropboxReasons.STORAGE_FULL))
    }

    @Test
    fun `a path Dropbox refuses is a failure`() = runTest {
        server.fault(matches = { it.path == "/content/2/files/upload" }) {
            server.json(400, """{"error_summary":"malformed_path/..","error":{}}""")
        }

        assertThat(client().upload(request(source(100), "a.pdf")))
            .isEqualTo(UploadResult.Failed(DropboxReasons.PATH_REFUSED))
    }

    @Test
    fun `a server error asks for a retry`() = runTest {
        server.fault(matches = { it.path == "/content/2/files/upload" }) { server.json(503, "{}") }

        assertThat(client().upload(request(source(100), "a.pdf")))
            .isEqualTo(UploadResult.Retry(DropboxReasons.UNAVAILABLE, null))
    }

    @Test
    fun `an unreachable Dropbox asks for a retry`() = runTest {
        val client = client()
        server.close()

        assertThat(client.upload(request(source(100), "a.pdf"))).isEqualTo(UploadResult.Retry(DropboxReasons.NETWORK))
    }

    @Test
    fun `without consent nothing is sent and the upload fails as blocked`() = runTest {
        val result = client(consent = EgressConsent.DownloadsOnly).upload(request(source(100), "a.pdf"))

        assertThat(result).isEqualTo(UploadResult.Failed(ReasonKeys.EGRESS_BLOCKED))
        assertThat(server.requests).isEmpty()
        assertThat(audit.entries().map { it.outcome }).containsExactly(EgressOutcome.BLOCKED)
    }

    @Test
    fun `a file that is gone fails without a request`() = runTest {
        val missing = File(temp.root, "missing.pdf")

        val result = client().upload(
            UploadRequest(missing, "x.pdf", "application/pdf", contentHash = "h"),
        )

        assertThat(result).isEqualTo(UploadResult.Failed(DropboxReasons.FILE_MISSING))
        assertThat(server.requests).isEmpty()
    }

    // ------------------------------------------------------------------------------------------------------------
    // The ledger
    // ------------------------------------------------------------------------------------------------------------

    @Test
    fun `every request is in the egress ledger with its purpose, and only the host is recorded`() = runTest {
        val file = source(SIZE)
        server.fault(matches = { it.path.endsWith("/append_v2") }) {
            server.normal(it)
            Response.Drop
        }

        client().upload(request(file, "Big.pdf"))

        val entries = audit.entries().asReversed()
        assertThat(entries).hasSize(server.requests.size)
        val tokenRequests = server.requestsTo("/token").size
        assertThat(entries.count { it.purpose == EgressPurpose.DESTINATION_AUTH }).isEqualTo(tokenRequests)
        assertThat(entries.count { it.purpose == EgressPurpose.DESTINATION_UPLOAD })
            .isEqualTo(server.requests.size - tokenRequests)
        // The dropped chunk is the one failed row; every other request is allowed.
        assertThat(entries.count { it.outcome == EgressOutcome.FAILED }).isEqualTo(1)
        assertThat(entries.sumOf { it.bytesSent }).isAtLeast(SIZE.toLong())
        assertThat(entries.map { it.destination }.toSet()).containsExactly("127.0.0.1")
    }

    private companion object {
        const val CHUNK = 100_000L
        const val SIZE = 300_000
    }
}
