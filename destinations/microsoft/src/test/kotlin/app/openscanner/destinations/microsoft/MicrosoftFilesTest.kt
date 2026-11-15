// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.microsoft

import app.openscanner.core.security.EgressConsent
import app.openscanner.core.security.EgressOutcome
import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.security.InMemoryEgressAuditLog
import app.openscanner.destinations.microsoft.FakeGraphServer.Recorded
import app.openscanner.destinations.microsoft.FakeGraphServer.Response
import app.openscanner.feature.sendto.api.ConflictPolicy
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

/**
 * Uploads to OneDrive's app folder against a loopback Graph (FR-SND-009, NFR-REL-003): the path shape, the conflict
 * policies, the
 * quickXorHash duplicate check, upload sessions with chunks and resumption, and the error table.
 *
 * Chunks are the smallest Microsoft takes (320 KiB) and the simple-upload limit is one chunk, so a 1,000,000-byte file
 * is a session of
 * four chunks.
 */
class MicrosoftFilesTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val server = FakeGraphServer()
    private val vault = InMemorySecretVault().apply {
        write(MicrosoftSignIn.ONEDRIVE.vaultName(MicrosoftAuth.REFRESH_TOKEN), FakeGraphServer.REFRESH_TOKEN)
    }
    private val audit = InMemoryEgressAuditLog()
    private val settings = server.settings()
    private val location = MicrosoftLocation(drivePath = "/me/drive/special/approot", rootFolder = null)

    private fun files(
        consent: EgressConsent = EgressConsent.Destinations,
        chunk: Int = CHUNK,
        small: Long = CHUNK.toLong(),
    ): MicrosoftFiles {
        val http = loopbackHttp(audit, consent)
        val account = MicrosoftAccount(MicrosoftSignIn.ONEDRIVE, settings, vault, http)
        return MicrosoftFiles(
            account.graph,
            chunkBytes = chunk,
            smallMaxBytes = small,
            maxTransferFailures = 3,
            trustedSessionPrefixes = listOf(server.base),
        )
    }

    @Test
    fun aNameOneDriveRefusesIsWrittenUnderItsStorableForm() {
        assertThat(MicrosoftFiles.storableName("Invoice: March?.pdf")).isEqualTo("Invoice- March-.pdf")
        assertThat(MicrosoftFiles.storableName("Scan. ")).isEqualTo("Scan")
        assertThat(MicrosoftFiles.storableName(":*?")).isEqualTo("---")
        assertThat(MicrosoftFiles.storableName("")).isEqualTo("Scan")
    }

    @After
    fun stop() = server.close()

    private fun source(size: Int, seed: Int = size, name: String = "scan-$size-$seed.pdf"): File =
        temp.newFile(name).apply { writeBytes(Random(seed).nextBytes(size)) }

    private fun request(
        file: File,
        name: String = "Receipt 12.pdf",
        subfolder: String? = "Receipts",
        conflict: ConflictPolicy = ConflictPolicy.KEEP_BOTH,
        resumeToken: String? = null,
    ) = UploadRequest(
        file = file,
        displayName = name,
        mimeType = "application/pdf",
        contentHash = sha256(file.readBytes()),
        resumeToken = resumeToken,
        subfolder = subfolder,
        conflict = conflict,
    )

    private fun isPut(request: Recorded) = request.method == "PUT" && request.path.endsWith(":/content")
    private fun isChunk(request: Recorded) = request.method == "PUT" && request.headers["content-range"] != null
    private fun contentRanges() =
        server.requests.filter { it.method == "PUT" }.mapNotNull { it.headers["content-range"] }

    // ------------------------------------------------------------------------------------------------------------
    // The simple upload and its path
    // ------------------------------------------------------------------------------------------------------------

    @Test
    fun `a small file is put to its path in the app folder under the name the app chose, written with fail`() = runTest {
        val file = source(1_000)

        val result = files().upload(request(file), location)

        val put = server.requests.single(::isPut)
        assertThat(put.path).isEqualTo("/v1.0/me/drive/special/approot:/Receipts/Receipt 12.pdf:/content")
        // KEEP_BOTH picks a free name itself and writes it with "fail" (MicrosoftFiles.chooseTarget, round 3), not Graph's "rename".
        assertThat(put.query["@microsoft.graph.conflictBehavior"]).isEqualTo("fail")
        assertThat(put.headers["authorization"]).isEqualTo("Bearer access-1")
        assertThat(put.body).isEqualTo(file.readBytes())
        val stored = server.items.single()
        assertThat(result).isEqualTo(UploadResult.Stored(stored.id, 1_000))
        assertThat(stored.content).isEqualTo(file.readBytes())
    }

    @Test
    fun `without a subfolder the file goes to the root of the app folder`() = runTest {
        files().upload(request(source(10), subfolder = null), location)

        assertThat(server.requests.single(::isPut).path)
            .isEqualTo("/v1.0/me/drive/special/approot:/Receipt 12.pdf:/content")
    }

    @Test
    fun `a subfolder path becomes nested folders in the item path`() = runTest {
        files().upload(request(source(10), subfolder = "Receipts/2026"), location)

        assertThat(server.items.single().path).isEqualTo("Receipts/2026/Receipt 12.pdf")
    }

    // ------------------------------------------------------------------------------------------------------------
    // Idempotency and conflicts (D5, NFR-REL-003)
    // ------------------------------------------------------------------------------------------------------------

    @Test
    fun `a file with the same size and quick XOR hash at its path is reported without uploading`() = runTest {
        val file = source(500)
        val first = files().upload(request(file), location)
        server.requests.clear()

        val second = files().upload(request(file), location)

        assertThat(second).isEqualTo(first)
        assertThat(server.requests.none(::isPut)).isTrue()
        assertThat(server.items).hasSize(1)
    }

    @Test
    fun `a reply lost after Microsoft wrote the file does not make a duplicate`() = runTest {
        val file = source(800)
        server.fault(matches = ::isPut) { request ->
            server.normal(request)
            Response.Drop
        }

        val first = files().upload(request(file), location)
        val second = files().upload(request(file), location)

        assertThat(first).isEqualTo(UploadResult.Retry(MicrosoftReasons.NETWORK))
        val stored = server.items.single()
        assertThat(second).isEqualTo(UploadResult.Stored(stored.id, 800))
        assertThat(server.requests.count(::isPut)).isEqualTo(1)
    }

    @Test
    fun `keep both writes beside a different file of the same name under a new name`() = runTest {
        val first = source(300, seed = 1)
        val second = source(300, seed = 2)
        val firstRequest = request(first, conflict = ConflictPolicy.KEEP_BOTH)
        val earlier = files().upload(firstRequest, location) as UploadResult.Stored

        val result = files().upload(request(second, conflict = ConflictPolicy.KEEP_BOTH), location)

        assertThat(server.items).hasSize(2)
        val behavior = server.requests.filter(::isPut).last().query["@microsoft.graph.conflictBehavior"]
        assertThat(behavior).isEqualTo("fail")
        val renamed = result as UploadResult.Stored
        assertThat(renamed.remoteId).isNotEqualTo(earlier.remoteId)
        assertThat(server.items.single { it.id == renamed.remoteId }.name).isEqualTo("Receipt 12 (1).pdf")
    }

    @Test
    fun `a retry of a keep-both copy whose reply was lost finds that copy by its content and writes no second copy`() = runTest {
        files().upload(request(source(300, seed = 1), conflict = ConflictPolicy.KEEP_BOTH), location)
        val second = source(300, seed = 2)
        server.fault(matches = ::isPut) { request ->
            server.normal(request)
            Response.Drop
        }

        val lost = files().upload(request(second, conflict = ConflictPolicy.KEEP_BOTH), location)
        val retried = files().upload(request(second, conflict = ConflictPolicy.KEEP_BOTH), location)

        assertThat(lost).isEqualTo(UploadResult.Retry(MicrosoftReasons.NETWORK))
        assertThat(retried).isInstanceOf(UploadResult.Stored::class.java)
        assertThat(server.items).hasSize(2)
        assertThat(server.requests.count(::isPut)).isEqualTo(2)
    }

    @Test
    fun `replace writes over the file of the same name`() = runTest {
        val replaceRequest = request(source(300, seed = 1), conflict = ConflictPolicy.REPLACE)
        val first = files().upload(replaceRequest, location) as UploadResult.Stored
        val second = source(400, seed = 2)

        val result = files().upload(request(second, conflict = ConflictPolicy.REPLACE), location)

        val behavior = server.requests.filter(::isPut).last().query["@microsoft.graph.conflictBehavior"]
        assertThat(behavior).isEqualTo("replace")
        assertThat(server.items).hasSize(1)
        assertThat(result).isEqualTo(UploadResult.Stored(first.remoteId, 400))
        assertThat(server.items.single().content).isEqualTo(second.readBytes())
    }

    @Test
    fun `skip reports the file already there and writes nothing`() = runTest {
        val first = files().upload(request(source(300, seed = 1)), location) as UploadResult.Stored

        val result = files().upload(request(source(400, seed = 2), conflict = ConflictPolicy.SKIP), location)

        assertThat(result).isEqualTo(UploadResult.Stored(first.remoteId, 300))
        assertThat(server.requests.count(::isPut)).isEqualTo(1)
    }

    @Test
    fun `skip with nothing there writes only if the name is still free`() = runTest {
        files().upload(request(source(300), conflict = ConflictPolicy.SKIP), location)

        val behavior = server.requests.filter(::isPut).single().query["@microsoft.graph.conflictBehavior"]
        assertThat(behavior).isEqualTo("fail")
    }

    @Test
    fun `a name taken between the check and the write asks for a retry`() = runTest {
        val file = source(300)
        files().upload(request(file), location)
        server.faults.clear()
        // Pretend the existence check saw nothing: the write then meets the file that is there.
        server.fault(matches = { it.method == "GET" && it.path.endsWith("Receipt 12.pdf:") }) { server.json(404, "{}") }
        val other = source(301, seed = 9)

        val result = files().upload(request(other, conflict = ConflictPolicy.SKIP), location)

        assertThat(result).isEqualTo(UploadResult.Retry(MicrosoftReasons.NAME_TAKEN))
    }

    // ------------------------------------------------------------------------------------------------------------
    // Upload sessions
    // ------------------------------------------------------------------------------------------------------------

    @Test
    fun `a large file opens a session and sends granule-aligned chunks with content ranges`() = runTest {
        val file = source(SIZE)

        val result = files(small = 1_024).upload(request(file), location)

        assertThat(server.requests.count { it.method == "POST" && it.path.endsWith(":/createUploadSession") })
            .isEqualTo(1)
        assertThat(contentRanges()).containsExactly(
            "bytes 0-327679/$SIZE",
            "bytes 327680-655359/$SIZE",
            "bytes 655360-983039/$SIZE",
            "bytes 983040-${SIZE - 1}/$SIZE",
        ).inOrder()
        val stored = server.items.single()
        assertThat(stored.content).isEqualTo(file.readBytes())
        assertThat(result).isEqualTo(UploadResult.Stored(stored.id, SIZE.toLong()))
    }

    @Test
    fun `the session is created with the conflict rule and the name`() = runTest {
        files(small = 1_024).upload(request(source(SIZE), conflict = ConflictPolicy.REPLACE), location)

        val create = server.requests.single { it.path.endsWith(":/createUploadSession") }
        assertThat(create.text).contains("\"@microsoft.graph.conflictBehavior\":\"replace\"")
        assertThat(create.text).contains("\"name\":\"Receipt 12.pdf\"")
        assertThat(create.headers["authorization"]).isEqualTo("Bearer access-1")
    }

    @Test
    fun `a dropped chunk is followed by a status query and the transfer continues from Microsoft's offset`() = runTest {
        val file = source(SIZE)
        server.fault(matches = { isChunk(it) && it.headers["content-range"]!!.startsWith("bytes 327680-") }) {
            Response.Drop
        }

        val result = files(small = 1_024).upload(request(file), location)

        assertThat(result).isInstanceOf(UploadResult.Stored::class.java)
        assertThat(server.requests.count { it.method == "GET" && it.path.startsWith("/upload/session/") }).isEqualTo(1)
        assertThat(server.items.single().content).isEqualTo(file.readBytes())
    }

    @Test
    fun `a transfer that keeps failing hands back its session, and the next attempt resumes it`() = runTest {
        val file = source(SIZE)
        val secondChunk = { request: Recorded ->
            isChunk(request) && request.headers["content-range"]!!.startsWith("bytes 327680-")
        }
        server.fault(times = 100, matches = secondChunk) {
            Response.Drop
        }

        // One uploader for both attempts, as the queue keeps one destination: its token is still good for the second.
        val uploader = files(small = 1_024)
        val first = uploader.upload(request(file), location)

        assertThat(first).isInstanceOf(UploadResult.Partial::class.java)
        val partial = first as UploadResult.Partial
        assertThat(partial.sentBytes).isEqualTo(327_680L)
        assertThat(partial.resumeToken).contains("${server.base}/upload/session/")
        assertThat(server.items).isEmpty()

        server.faults.clear()
        server.requests.clear()
        val second = uploader.upload(request(file, resumeToken = partial.resumeToken), location)

        assertThat(server.requests.first().method).isEqualTo("GET")
        assertThat(server.requests.first().headers["authorization"]).isNull()
        assertThat(contentRanges()).containsExactly(
            "bytes 327680-655359/$SIZE",
            "bytes 655360-983039/$SIZE",
            "bytes 983040-${SIZE - 1}/$SIZE",
        ).inOrder()
        assertThat(second).isInstanceOf(UploadResult.Stored::class.java)
        assertThat(server.items.single().content).isEqualTo(file.readBytes())
    }

    @Test
    fun `a session Microsoft no longer knows is started again in the same attempt`() = runTest {
        val file = source(SIZE)
        val stale = "${sha256(file.readBytes())}|${server.base}/upload/session/gone"

        val result = files(small = 1_024).upload(request(file, resumeToken = stale), location)

        assertThat(server.requests.count { it.path.endsWith(":/createUploadSession") }).isEqualTo(1)
        assertThat(result).isInstanceOf(UploadResult.Stored::class.java)
        assertThat(server.items.single().content).isEqualTo(file.readBytes())
    }

    @Test
    fun `a resume token at an address Microsoft does not issue is never contacted`() = runTest {
        val file = source(SIZE)

        val result = files(small = 1_024).upload(
            request(file, resumeToken = "${sha256(file.readBytes())}|https://attacker.example/upload?session=1"),
            location,
        )

        assertThat(result).isInstanceOf(UploadResult.Stored::class.java)
        assertThat(audit.entries().map { it.destination }.toSet()).containsExactly("127.0.0.1")
    }

    @Test
    fun `a session that Microsoft issues at an untrusted address is refused`() = runTest {
        server.fault(matches = { it.path.endsWith(":/createUploadSession") }) {
            server.json(200, """{"uploadUrl":"http://127.0.0.2:1/elsewhere"}""")
        }

        val result = files(small = 1_024).upload(request(source(SIZE)), location)

        assertThat(result).isEqualTo(UploadResult.Failed(MicrosoftReasons.BAD_REPLY))
        assertThat(server.requests.none { it.method == "PUT" }).isTrue()
    }

    @Test
    fun `chunks are refused unless they are a multiple of 320 KiB`() {
        assertThrows(IllegalArgumentException::class.java) {
            val graph = MicrosoftAccount(MicrosoftSignIn.ONEDRIVE, settings, vault, loopbackHttp(audit)).graph
            MicrosoftFiles(graph, chunkBytes = 1_000)
        }
    }

    // ------------------------------------------------------------------------------------------------------------
    // Errors (the brief's table)
    // ------------------------------------------------------------------------------------------------------------

    @Test
    fun `a 401 refreshes the token once and the request succeeds`() = runTest {
        server.fault(matches = ::isPut) { server.json(401, """{"error":{"code":"InvalidAuthenticationToken"}}""") }

        val result = files().upload(request(source(100)), location)

        assertThat(result).isInstanceOf(UploadResult.Stored::class.java)
        assertThat(server.requestsTo("/token")).hasSize(2)
        assertThat(server.requests.filter(::isPut).map { it.headers["authorization"] })
            .containsExactly("Bearer access-1", "Bearer access-2")
            .inOrder()
    }

    @Test
    fun `a second 401 means sign in again`() = runTest {
        server.fault(times = 2, matches = ::isPut) {
            server.json(401, """{"error":{"code":"InvalidAuthenticationToken"}}""")
        }

        assertThat(files().upload(request(source(100)), location)).isEqualTo(UploadResult.NeedsSignIn)
        assertThat(server.items).isEmpty()
    }

    @Test
    fun `a 429 asks for a retry after the seconds Microsoft gave`() = runTest {
        server.fault(matches = ::isPut) { Response.Http(429, mapOf("Retry-After" to "7")) }

        assertThat(files().upload(request(source(100)), location))
            .isEqualTo(UploadResult.Retry(MicrosoftReasons.RATE_LIMITED, afterMillis = 7_000))
    }

    @Test
    fun `a 429 on the session's first request asks for a retry`() = runTest {
        server.fault(matches = { it.path.endsWith(":/createUploadSession") }) {
            Response.Http(429, mapOf("Retry-After" to "2"))
        }

        assertThat(files(small = 1_024).upload(request(source(SIZE)), location))
            .isEqualTo(UploadResult.Retry(MicrosoftReasons.RATE_LIMITED, afterMillis = 2_000))
    }

    @Test
    fun `a full OneDrive is a failure, not a retry`() = runTest {
        server.fault(matches = ::isPut) { server.json(507, """{"error":{"code":"quotaLimitReached"}}""") }

        val result = files().upload(request(source(100)), location)
        assertThat(result).isEqualTo(UploadResult.Failed(MicrosoftReasons.STORAGE_FULL))
    }

    @Test
    fun `a 5xx asks for a retry`() = runTest {
        server.fault(matches = ::isPut) { server.json(500, """{"error":{"code":"serviceNotAvailable"}}""") }

        assertThat(files().upload(request(source(100)), location))
            .isEqualTo(UploadResult.Retry(MicrosoftReasons.UNAVAILABLE, afterMillis = null))
    }

    @Test
    fun `a file that is gone fails without a request`() = runTest {
        val missing = File(temp.root, "missing.pdf")

        val result = files().upload(
            UploadRequest(missing, "x.pdf", "application/pdf", "h", null, null),
            location,
        )

        assertThat(result).isEqualTo(UploadResult.Failed(MicrosoftReasons.FILE_MISSING))
        assertThat(server.requests).isEmpty()
    }

    @Test
    fun `without consent nothing is sent and the upload fails as blocked`() = runTest {
        val result = files(consent = EgressConsent.DownloadsOnly).upload(request(source(100)), location)

        assertThat(result).isEqualTo(UploadResult.Failed(MicrosoftReasons.EGRESS_BLOCKED))
        assertThat(server.requests).isEmpty()
        assertThat(audit.entries().map { it.outcome }).containsExactly(EgressOutcome.BLOCKED)
    }

    @Test
    fun `every request is in the egress ledger with its purpose`() = runTest {
        val file = source(SIZE)
        server.fault(matches = { isChunk(it) && it.headers["content-range"]!!.startsWith("bytes 327680-") }) {
            Response.Drop
        }

        files(small = 1_024).upload(request(file), location)

        val entries = audit.entries().asReversed()
        assertThat(entries).hasSize(server.requests.size)
        val tokenRequests = server.requestsTo("/token").size
        assertThat(entries.count { it.purpose == EgressPurpose.DESTINATION_AUTH }).isEqualTo(tokenRequests)
        assertThat(entries.count { it.purpose == EgressPurpose.DESTINATION_UPLOAD })
            .isEqualTo(server.requests.size - tokenRequests)
        assertThat(entries.count { it.outcome == EgressOutcome.FAILED }).isEqualTo(1)
        assertThat(entries.first().purpose).isEqualTo(EgressPurpose.DESTINATION_AUTH)
        assertThat(entries.sumOf { it.bytesSent }).isAtLeast(SIZE.toLong())
        assertThat(entries.map { it.destination }.toSet()).containsExactly("127.0.0.1")
    }

    @Test
    fun `a personal OneDrive upload session on up dot 1drv dot com is a trusted session address`() {
        assertThat(MicrosoftFiles.isMicrosoftSessionUrl("https://sn3302.up.1drv.com/up/abc?tempauth=x")).isTrue()
        assertThat(MicrosoftFiles.isMicrosoftSessionUrl("https://example.sharepoint.com/_api/upload")).isTrue()
        assertThat(MicrosoftFiles.isMicrosoftSessionUrl("https://evil-1drv.com.example.net/up")).isFalse()
        assertThat(MicrosoftFiles.isMicrosoftSessionUrl("http://sn3302.up.1drv.com/up/abc")).isFalse()
    }

    @Test
    fun `a session address whose host is hidden behind a fragment or a user part is not trusted`() {
        // A text cut at / ? and : read these as a Microsoft host; the URI's host is evil.example, so the bytes must not go there.
        assertThat(MicrosoftFiles.isMicrosoftSessionUrl("https://evil.example#.sharepoint.com/up")).isFalse()
        assertThat(MicrosoftFiles.isMicrosoftSessionUrl("https://evil.example?.sharepoint.com/up")).isFalse()
        assertThat(MicrosoftFiles.isMicrosoftSessionUrl("https://sharepoint.com@evil.example/up")).isFalse()
        assertThat(MicrosoftFiles.isMicrosoftSessionUrl("https://x.sharepoint.com.evil.example/up")).isFalse()
        assertThat(MicrosoftFiles.isMicrosoftSessionUrl("not a url")).isFalse()
        assertThat(MicrosoftFiles.isMicrosoftSessionUrl("/up/abc")).isFalse()
    }

    private companion object {
        const val CHUNK = 320 * 1024
        const val SIZE = 1_000_000
    }
}
