// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.drive

import app.openscanner.core.security.EgressConsent
import app.openscanner.core.security.EgressOutcome
import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.security.InMemoryEgressAuditLog
import app.openscanner.destinations.drive.FakeDriveServer.Recorded
import app.openscanner.destinations.drive.FakeDriveServer.Response
import app.openscanner.feature.sendto.api.ConflictPolicy
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

/**
 * Uploads against a loopback Drive (FR-SND-006, NFR-REL-003): folders, multipart, resumable sessions with chunks,
 * partial acknowledgements and dropped connections, the duplicate check, the error table, and the egress ledger.
 *
 * Chunks are 256 KiB here (the smallest Drive takes) and the multipart limit is one chunk, so a 700 KB file is three
 * chunks.
 */
class DriveClientTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val server = FakeDriveServer()
    private val vault = InMemorySecretVault().apply {
        write(DriveVaultNames.REFRESH_TOKEN, FakeDriveServer.REFRESH_TOKEN)
    }
    private val audit = InMemoryEgressAuditLog()

    private fun client(consent: EgressConsent = EgressConsent.Destinations): DriveClient {
        val settings = server.settings()
        val http = loopbackHttp(audit, consent)
        return DriveClient(
            http = http,
            tokens = DriveAuth(settings, vault, http),
            apiBase = settings.apiBase,
            uploadBase = settings.uploadBase,
            chunkBytes = CHUNK,
            multipartMaxBytes = CHUNK.toLong(),
        )
    }

    @After
    fun stop() = server.close()

    private fun source(size: Int, seed: Int = size, name: String = "scan-$size-$seed.pdf"): File =
        temp.newFile(name).apply { writeBytes(Random(seed).nextBytes(size)) }

    private fun request(
        file: File,
        resumeToken: String? = null,
        subfolder: String? = null,
        conflict: ConflictPolicy = ConflictPolicy.KEEP_BOTH,
    ) = UploadRequest(
        file = file,
        displayName = "Receipt 12.pdf",
        mimeType = "application/pdf",
        contentHash = sha256(file.readBytes()),
        resumeToken = resumeToken,
        subfolder = subfolder,
        conflict = conflict,
    )

    private fun isMultipart(request: Recorded) = request.method == "POST" && request.query["uploadType"] == "multipart"

    private fun isChunk(request: Recorded) =
        request.method == "PUT" && request.headers["content-range"]?.startsWith("bytes */") == false

    private fun isStatus(request: Recorded) =
        request.method == "PUT" && request.headers["content-range"]?.startsWith("bytes */") == true

    private fun chunkFrom(request: Recorded, offset: Long) =
        isChunk(request) && request.headers["content-range"]!!.startsWith("bytes $offset-")

    private fun contentRanges() = server.requests.filter { it.method == "PUT" }.map { it.headers["content-range"] }

    // ------------------------------------------------------------------------------------------------------------
    // Multipart and folders
    // ------------------------------------------------------------------------------------------------------------

    @Test
    fun `a small file goes up in one multipart request with its metadata and bytes`() = runTest {
        val file = source(1_000)

        val result = client().upload(request(file))

        val upload = server.requests.single(::isMultipart)
        val contentType = upload.headers["content-type"]!!
        assertThat(contentType).startsWith("multipart/related; boundary=")
        val parts = MultipartParts.split(upload.body, contentType.substringAfter("boundary="))!!
        assertThat(parts).hasSize(2)
        assertThat(parts[0].first).isEqualTo("Content-Type: application/json; charset=UTF-8")
        assertThat(parts[1].first).isEqualTo("Content-Type: application/pdf")
        assertThat(parts[1].second).isEqualTo(file.readBytes())
        val metadata = Json.parseToJsonElement(parts[0].second.toString(Charsets.UTF_8)).jsonObject
        assertThat(metadata["name"]!!.jsonPrimitive.content).isEqualTo("Receipt 12.pdf")
        assertThat(metadata["parents"]!!.jsonArray.single().jsonPrimitive.content)
            .isEqualTo(server.folder("OpenScanner")!!.id)
        assertThat(metadata["appProperties"]!!.jsonObject["os_hash"]!!.jsonPrimitive.content)
            .isEqualTo(sha256(file.readBytes()))
        val stored = server.uploadedFiles().single()
        assertThat(result).isEqualTo(UploadResult.Stored(stored.id, 1_000))
        assertThat(stored.content).isEqualTo(file.readBytes())
    }

    @Test
    fun `the multipart request carries the bearer token`() = runTest {
        client().upload(request(source(10)))

        assertThat(server.requests.single(::isMultipart).headers["authorization"]).isEqualTo("Bearer access-1")
    }

    @Test
    fun `the OpenScanner folder is created at the root once and then remembered`() = runTest {
        val client = client()

        client.upload(request(source(10, seed = 1)))
        client.upload(request(source(10, seed = 2)))

        val folders = server.files.filter { it.mimeType == DriveClient.FOLDER_MIME }
        assertThat(folders).hasSize(1)
        assertThat(folders.single().parents).containsExactly("root")
        val folderLookups = server.requests.filter {
            it.method == "GET" && it.query["q"].orEmpty().startsWith("mimeType='application/vnd.google-apps.folder'")
        }
        assertThat(folderLookups).hasSize(1)
        assertThat(server.uploadedFiles()).hasSize(2)
    }

    @Test
    fun `an existing OpenScanner folder is found rather than created again`() = runTest {
        client().upload(request(source(10, seed = 1)))

        client().upload(request(source(10, seed = 2)))

        assertThat(server.files.count { it.mimeType == DriveClient.FOLDER_MIME }).isEqualTo(1)
        assertThat(server.requests.count { it.path == "/drive/v3/files" && it.method == "POST" }).isEqualTo(1)
    }

    @Test
    fun `the folder lookup asks for a folder of that name, under its parent, not in the trash`() = runTest {
        client().upload(request(source(10)))

        val query = server.requests.first { it.method == "GET" }.query["q"]
        assertThat(query).isEqualTo(
            "mimeType='application/vnd.google-apps.folder' and name='OpenScanner' and 'root' in parents and " +
                "trashed=false",
        )
    }

    @Test
    fun `a subfolder path becomes nested folders under OpenScanner`() = runTest {
        client().upload(request(source(10), subfolder = "Receipts/2026"))

        val root = server.folder("OpenScanner", "root")!!
        val receipts = server.folder("Receipts", root.id)!!
        val year = server.folder("2026", receipts.id)!!
        assertThat(server.uploadedFiles().single().parents).containsExactly(year.id)
    }

    @Test
    fun `a folder name with a quote is escaped in the query`() = runTest {
        client().upload(request(source(10), subfolder = "Tom's receipts"))

        val root = server.folder("OpenScanner")!!
        assertThat(server.folder("Tom's receipts", root.id)).isNotNull()
        assertThat(server.requests.map { it.query["q"].orEmpty() }).contains(
            "mimeType='application/vnd.google-apps.folder' and name='Tom\\'s receipts' and " +
                "'${root.id}' in parents and trashed=false",
        )
    }

    // ------------------------------------------------------------------------------------------------------------
    // Idempotency (NFR-REL-003)
    // ------------------------------------------------------------------------------------------------------------

    @Test
    fun `a file with the same hash already in the folder is reported without uploading`() = runTest {
        val file = source(500)
        val first = client().upload(request(file))
        server.requests.clear()

        val second = client().upload(request(file))

        assertThat(second).isEqualTo(first)
        assertThat(server.requests.none(::isMultipart)).isTrue()
        assertThat(server.uploadedFiles()).hasSize(1)
        val hashQuery = server.requests.single { it.query["q"].orEmpty().startsWith("appProperties") }.query["q"]
        assertThat(hashQuery).isEqualTo(
            "appProperties has { key='os_hash' and value='${sha256(file.readBytes())}' } and " +
                "'${server.folder("OpenScanner")!!.id}' in parents and trashed=false",
        )
    }

    @Test
    fun `a reply lost after Drive created the file does not make a duplicate`() = runTest {
        val file = source(800)
        server.fault(matches = ::isMultipart) { request ->
            server.normal(request)
            Response.Drop
        }
        val client = client()

        val first = client.upload(request(file))
        val second = client.upload(request(file))

        assertThat(first).isEqualTo(UploadResult.Retry(DriveReasons.NETWORK))
        val stored = server.uploadedFiles().single()
        assertThat(second).isEqualTo(UploadResult.Stored(stored.id, 800))
        assertThat(server.requests.count(::isMultipart)).isEqualTo(1)
    }

    // ------------------------------------------------------------------------------------------------------------
    // Resumable
    // ------------------------------------------------------------------------------------------------------------

    @Test
    fun `a large file opens a session and sends 256 KiB aligned chunks with content ranges`() = runTest {
        val file = source(SIZE)

        val result = client().upload(request(file))

        val init = server.requests.single { it.method == "POST" && it.query["uploadType"] == "resumable" }
        assertThat(init.headers["x-upload-content-type"]).isEqualTo("application/pdf")
        assertThat(init.headers["x-upload-content-length"]).isEqualTo(SIZE.toString())
        val metadata = Json.parseToJsonElement(init.text).jsonObject
        assertThat(metadata["appProperties"]!!.jsonObject["os_hash"]!!.jsonPrimitive.content)
            .isEqualTo(sha256(file.readBytes()))
        assertThat(contentRanges()).containsExactly(
            "bytes 0-262143/$SIZE",
            "bytes 262144-524287/$SIZE",
            "bytes 524288-${SIZE - 1}/$SIZE",
        ).inOrder()
        val stored = server.uploadedFiles().single()
        assertThat(stored.content).isEqualTo(file.readBytes())
        assertThat(result).isEqualTo(UploadResult.Stored(stored.id, SIZE.toLong()))
    }

    @Test
    fun `a 308 that holds fewer bytes than were sent makes the next chunk start where Drive stopped`() = runTest {
        val file = source(SIZE)
        server.fault(matches = { chunkFrom(it, 0) }) { request ->
            server.chunk(request, keep = 100_000)
        }

        val result = client().upload(request(file))

        assertThat(contentRanges()).containsExactly(
            "bytes 0-262143/$SIZE",
            "bytes 100000-362143/$SIZE",
            "bytes 362144-624287/$SIZE",
            "bytes 624288-${SIZE - 1}/$SIZE",
        ).inOrder()
        assertThat(result).isInstanceOf(UploadResult.Stored::class.java)
        assertThat(server.uploadedFiles().single().content).isEqualTo(file.readBytes())
    }

    @Test
    fun `a dropped chunk is followed by a status query and the transfer continues from Drive's offset`() = runTest {
        val file = source(SIZE)
        server.fault(matches = { chunkFrom(it, 262_144) }) { request ->
            server.chunk(request, keep = 50_000)
            Response.Drop
        }

        val result = client().upload(request(file))

        assertThat(contentRanges()).containsExactly(
            "bytes 0-262143/$SIZE",
            "bytes 262144-524287/$SIZE",
            "bytes */$SIZE",
            "bytes 312144-574287/$SIZE",
            "bytes 574288-${SIZE - 1}/$SIZE",
        ).inOrder()
        assertThat(result).isInstanceOf(UploadResult.Stored::class.java)
        assertThat(server.uploadedFiles().single().content).isEqualTo(file.readBytes())
    }

    @Test
    fun `a server error on a chunk is treated like a drop`() = runTest {
        val file = source(SIZE)
        server.fault(matches = { chunkFrom(it, 262_144) }) {
            server.json(503, """{"error":{"code":503}}""")
        }

        val result = client().upload(request(file))

        assertThat(server.requests.count(::isStatus)).isEqualTo(1)
        assertThat(result).isInstanceOf(UploadResult.Stored::class.java)
        assertThat(server.uploadedFiles().single().content).isEqualTo(file.readBytes())
    }

    @Test
    fun `a transfer that keeps failing hands back its session, and the next attempt resumes it`() = runTest {
        val file = source(SIZE)
        server.fault(times = 100, matches = { isChunk(it) && !it.headers["content-range"]!!.startsWith("bytes 0-") }) {
            Response.Drop
        }

        val first = client().upload(request(file))

        assertThat(first).isInstanceOf(UploadResult.Partial::class.java)
        val partial = first as UploadResult.Partial
        assertThat(partial.sentBytes).isEqualTo(CHUNK.toLong())
        assertThat(partial.resumeToken).contains("${server.base}/upload/drive/v3/files?")
        assertThat(server.uploadedFiles()).isEmpty()

        server.faults.clear()
        server.requests.clear()
        val second = client().upload(request(file, resumeToken = partial.resumeToken))

        assertThat(contentRanges().first()).isEqualTo("bytes */$SIZE")
        assertThat(contentRanges().drop(1)).containsExactly(
            "bytes 262144-524287/$SIZE",
            "bytes 524288-${SIZE - 1}/$SIZE",
        ).inOrder()
        assertThat(server.requests.none { it.method == "GET" }).isTrue()
        assertThat(second).isInstanceOf(UploadResult.Stored::class.java)
        assertThat(server.uploadedFiles().single().content).isEqualTo(file.readBytes())
    }

    @Test
    fun `resuming a session that already finished reports the file without sending bytes`() = runTest {
        val file = source(SIZE)
        server.fault(matches = { chunkFrom(it, 524_288) }) { request ->
            server.chunk(request, keep = null)
            Response.Drop
        }
        server.fault(times = 10, matches = ::isStatus) { Response.Drop }
        val first = client().upload(request(file)) as UploadResult.Partial
        server.faults.clear()
        server.requests.clear()

        val second = client().upload(request(file, resumeToken = first.resumeToken))

        val stored = server.uploadedFiles().single()
        assertThat(second).isEqualTo(UploadResult.Stored(stored.id, SIZE.toLong()))
        assertThat(contentRanges()).containsExactly("bytes */$SIZE")
    }

    @Test
    fun `a session Drive no longer knows is started again`() = runTest {
        val file = source(SIZE)
        val stale = "${sha256(file.readBytes())}|${server.base}/upload/drive/v3/files?uploadType=resumable&upload_id=expired"

        val result = client().upload(request(file, resumeToken = stale))

        assertThat(contentRanges().first()).isEqualTo("bytes */$SIZE")
        assertThat(server.requests.count { it.query["uploadType"] == "resumable" && it.method == "POST" }).isEqualTo(1)
        assertThat(result).isInstanceOf(UploadResult.Stored::class.java)
        assertThat(server.uploadedFiles().single().content).isEqualTo(file.readBytes())
    }

    @Test
    fun `a resume token for another host is never contacted`() = runTest {
        val file = source(SIZE)

        val result = client().upload(request(file, resumeToken = "${sha256(file.readBytes())}|https://attacker.example/upload?upload_id=1"))

        assertThat(result).isInstanceOf(UploadResult.Stored::class.java)
        assertThat(audit.entries().map { it.destination }.toSet()).containsExactly("127.0.0.1")
    }

    @Test
    fun `a session at an untrusted address is refused`() = runTest {
        server.fault(matches = { it.method == "POST" && it.query["uploadType"] == "resumable" }) {
            Response.Http(200, mapOf("Location" to "http://127.0.0.2:1/elsewhere"))
        }

        val result = client().upload(request(source(SIZE)))

        assertThat(result).isEqualTo(UploadResult.Failed(DriveReasons.BAD_REPLY))
        assertThat(server.requests.none { it.method == "PUT" }).isTrue()
    }

    // ------------------------------------------------------------------------------------------------------------
    // Errors
    // ------------------------------------------------------------------------------------------------------------

    @Test
    fun `a 401 refreshes the token once and the request succeeds`() = runTest {
        server.fault(matches = ::isMultipart) { server.json(401, """{"error":{"code":401}}""") }

        val result = client().upload(request(source(100)))

        assertThat(result).isInstanceOf(UploadResult.Stored::class.java)
        assertThat(server.requestsTo("/token")).hasSize(2)
        val uploads = server.requests.filter(::isMultipart)
        assertThat(uploads.map { it.headers["authorization"] })
            .containsExactly("Bearer access-1", "Bearer access-2")
            .inOrder()
    }

    @Test
    fun `a second 401 means sign in again`() = runTest {
        server.fault(times = 2, matches = ::isMultipart) { server.json(401, """{"error":{"code":401}}""") }

        val result = client().upload(request(source(100)))

        assertThat(result).isEqualTo(UploadResult.NeedsSignIn)
        assertThat(server.uploadedFiles()).isEmpty()
    }

    @Test
    fun `a 401 on a folder lookup also refreshes`() = runTest {
        server.fault(matches = { it.method == "GET" }) { server.json(401, """{"error":{"code":401}}""") }

        val result = client().upload(request(source(100)))

        assertThat(result).isInstanceOf(UploadResult.Stored::class.java)
        assertThat(server.requestsTo("/token")).hasSize(2)
    }

    @Test
    fun `a revoked sign-in found while refreshing means sign in again`() = runTest {
        server.validRefreshTokens.clear()

        val result = client().upload(request(source(100)))

        assertThat(result).isEqualTo(UploadResult.NeedsSignIn)
        assertThat(vault.read(DriveVaultNames.SIGN_IN_AGAIN)).isNotNull()
    }

    @Test
    fun `a 403 rate limit asks for a retry and honours Retry-After`() = runTest {
        server.fault(matches = ::isMultipart) {
            Response.Http(403, mapOf("Retry-After" to "12"), rateError("rateLimitExceeded"))
        }

        val result = client().upload(request(source(100)))

        assertThat(result).isEqualTo(UploadResult.Retry(DriveReasons.RATE_LIMITED, afterMillis = 12_000))
    }

    @Test
    fun `a 403 user rate limit without Retry-After uses the queue's backoff`() = runTest {
        server.fault(matches = ::isMultipart) { Response.Http(403, body = rateError("userRateLimitExceeded")) }

        assertThat(client().upload(request(source(100))))
            .isEqualTo(UploadResult.Retry(DriveReasons.RATE_LIMITED, null))
    }

    @Test
    fun `a 403 for a full Drive is a failure, not a retry`() = runTest {
        server.fault(matches = ::isMultipart) { Response.Http(403, body = rateError("storageQuotaExceeded")) }

        assertThat(client().upload(request(source(100)))).isEqualTo(UploadResult.Failed(DriveReasons.STORAGE_FULL))
    }

    @Test
    fun `a 403 for missing permissions means sign in again`() = runTest {
        server.fault(matches = ::isMultipart) { Response.Http(403, body = rateError("insufficientPermissions")) }

        assertThat(client().upload(request(source(100)))).isEqualTo(UploadResult.NeedsSignIn)
    }

    @Test
    fun `a 403 for one file the account may not change refuses that file and does not ask for a sign-in`() = runTest {
        server.fault(matches = ::isMultipart) { Response.Http(403, body = rateError("insufficientFilePermissions")) }

        assertThat(client().upload(request(source(100)))).isEqualTo(UploadResult.Failed(DriveReasons.REFUSED))
    }

    @Test
    fun `a 429 asks for a retry after the seconds Drive gave`() = runTest {
        server.fault(matches = ::isMultipart) { Response.Http(429, mapOf("Retry-After" to "7")) }

        assertThat(client().upload(request(source(100))))
            .isEqualTo(UploadResult.Retry(DriveReasons.RATE_LIMITED, 7_000))
    }

    @Test
    fun `a 5xx asks for a retry`() = runTest {
        server.fault(matches = ::isMultipart) { server.json(500, """{"error":{"code":500}}""") }

        assertThat(client().upload(request(source(100)))).isEqualTo(UploadResult.Retry(DriveReasons.UNAVAILABLE, null))
    }

    @Test
    fun `a rate limit in the middle of a transfer keeps the session`() = runTest {
        server.fault(matches = { chunkFrom(it, 262_144) }) {
            Response.Http(429, mapOf("Retry-After" to "3"))
        }

        val result = client().upload(request(source(SIZE)))

        assertThat(result).isInstanceOf(UploadResult.Partial::class.java)
        assertThat((result as UploadResult.Partial).sentBytes).isEqualTo(CHUNK.toLong())
    }

    @Test
    fun `an unreachable Drive asks for a retry`() = runTest {
        val client = client()
        server.close()

        assertThat(client.upload(request(source(100)))).isEqualTo(UploadResult.Retry(DriveReasons.NETWORK))
    }

    @Test
    fun `without consent nothing is sent and the upload fails as blocked`() = runTest {
        val result = client(consent = EgressConsent.DownloadsOnly).upload(request(source(100)))

        assertThat(result).isEqualTo(UploadResult.Failed("egress_blocked"))
        assertThat(server.requests).isEmpty()
        assertThat(audit.entries().map { it.outcome }).containsExactly(EgressOutcome.BLOCKED)
    }

    @Test
    fun `a folder deleted in Drive is found again on the next attempt`() = runTest {
        val client = client()
        client.upload(request(source(100, seed = 1)))
        server.files.clear()
        val next = source(100, seed = 2)

        val first = client.upload(request(next))
        val second = client.upload(request(next))

        assertThat(first).isEqualTo(UploadResult.Retry(DriveReasons.FOLDER_GONE))
        assertThat(second).isInstanceOf(UploadResult.Stored::class.java)
        assertThat(server.folder("OpenScanner")).isNotNull()
    }

    @Test
    fun `a file that is gone fails without a request`() = runTest {
        val missing = File(temp.root, "missing.pdf")

        val result = client().upload(UploadRequest(missing, "x.pdf", "application/pdf", "h", null, null))

        assertThat(result).isEqualTo(UploadResult.Failed(DriveReasons.FILE_MISSING))
        assertThat(server.requests).isEmpty()
    }

    @Test
    fun `a chunk size that is not a multiple of 256 KiB is refused`() {
        assertThrows(IllegalArgumentException::class.java) {
            DriveClient(
                loopbackHttp(audit),
                object : AccessTokenSource {
                    override suspend fun accessToken(forceRefresh: Boolean, rejected: String?) = AccessToken.Granted("t")
                },
                chunkBytes = 1_000_000,
            )
        }
    }

    // ------------------------------------------------------------------------------------------------------------ The
    // ledger
    // ------------------------------------------------------------------------------------------------------------

    @Test
    fun `every request is in the egress ledger with its purpose and outcome`() = runTest {
        val file = source(SIZE)
        server.fault(matches = { chunkFrom(it, 262_144) }) { Response.Drop }

        client().upload(request(file))

        val entries = audit.entries().asReversed()
        assertThat(entries).hasSize(server.requests.size)
        val tokenRequests = server.requestsTo("/token").size
        assertThat(entries.count { it.purpose == EgressPurpose.DESTINATION_AUTH }).isEqualTo(tokenRequests)
        assertThat(entries.count { it.purpose == EgressPurpose.DESTINATION_UPLOAD })
            .isEqualTo(server.requests.size - tokenRequests)
        assertThat(entries.count { it.outcome == EgressOutcome.FAILED }).isEqualTo(1)
        assertThat(entries.count { it.outcome == EgressOutcome.ALLOWED }).isEqualTo(entries.size - 1)
        assertThat(entries.first().purpose).isEqualTo(EgressPurpose.DESTINATION_AUTH)
        // The chunks' bytes are counted where they left: the ledger holds at least the file's size in sent bytes.
        assertThat(entries.sumOf { it.bytesSent }).isAtLeast(SIZE.toLong())
        assertThat(entries.map { it.destination }.toSet()).containsExactly("127.0.0.1")
    }

    // ------------------------------------------------------------------------------------------------------------
    // Conflicts (D5): a different file of the same name is the policy's choice; a retry of the same content never is
    // ------------------------------------------------------------------------------------------------------------

    @Test
    fun `a different file of the same name is kept beside the first under a free name`() = runTest {
        val client = client()

        client.upload(request(source(1_000, seed = 1)))
        client.upload(request(source(1_000, seed = 2)))
        client.upload(request(source(1_000, seed = 3)))

        assertThat(server.uploadedFiles().map { it.name })
            .containsExactly("Receipt 12.pdf", "Receipt 12 (2).pdf", "Receipt 12 (3).pdf")
            .inOrder()
    }

    @Test
    fun `replace updates the existing file's content and hash in place`() = runTest {
        val client = client()
        val before = client.upload(request(source(1_000, seed = 1))) as UploadResult.Stored
        server.requests.clear()
        val second = source(1_200, seed = 2)

        val result = client.upload(request(second, conflict = ConflictPolicy.REPLACE))

        assertThat(result).isEqualTo(UploadResult.Stored(before.remoteId, 1_200))
        val update = server.requests.single { it.method == "PATCH" }
        assertThat(update.path).isEqualTo("/upload/drive/v3/files/${before.remoteId}")
        assertThat(update.query["uploadType"]).isEqualTo("multipart")
        val contentType = update.headers["content-type"]!!
        val parts = MultipartParts.split(update.body, contentType.substringAfter("boundary="))!!
        val metadata = Json.parseToJsonElement(parts[0].second.toString(Charsets.UTF_8)).jsonObject
        assertThat(metadata.containsKey("parents")).isFalse()
        assertThat(metadata["appProperties"]!!.jsonObject["os_hash"]!!.jsonPrimitive.content)
            .isEqualTo(sha256(second.readBytes()))
        val stored = server.uploadedFiles()
        assertThat(stored).hasSize(1)
        assertThat(stored.single().id).isEqualTo(before.remoteId)
        assertThat(stored.single().content).isEqualTo(second.readBytes())
        assertThat(stored.single().appProperties["os_hash"]).isEqualTo(sha256(second.readBytes()))
    }

    @Test
    fun `replace of a large file is a resumable update of the existing file`() = runTest {
        val client = client()
        val before = client.upload(request(source(SIZE, seed = 1))) as UploadResult.Stored
        server.requests.clear()
        val second = source(SIZE, seed = 2)

        val result = client.upload(request(second, conflict = ConflictPolicy.REPLACE))

        val session = server.requests.single { it.method == "PATCH" }
        assertThat(session.path).isEqualTo("/upload/drive/v3/files/${before.remoteId}")
        assertThat(session.query["uploadType"]).isEqualTo("resumable")
        assertThat(contentRanges()).containsExactly(
            "bytes 0-262143/$SIZE",
            "bytes 262144-524287/$SIZE",
            "bytes 524288-${SIZE - 1}/$SIZE",
        ).inOrder()
        assertThat(result).isEqualTo(UploadResult.Stored(before.remoteId, SIZE.toLong()))
        val stored = server.uploadedFiles()
        assertThat(stored).hasSize(1)
        assertThat(stored.single().content).isEqualTo(second.readBytes())
    }

    @Test
    fun `skip leaves the existing file alone and reports it as stored`() = runTest {
        val client = client()
        val before = client.upload(request(source(1_000, seed = 1))) as UploadResult.Stored
        server.requests.clear()

        val result = client.upload(request(source(900, seed = 2), conflict = ConflictPolicy.SKIP))

        assertThat(result).isEqualTo(UploadResult.Stored(before.remoteId, 1_000))
        assertThat(server.requests.none { it.method == "POST" || it.method == "PATCH" || it.method == "PUT" }).isTrue()
        assertThat(server.uploadedFiles().map { it.id }).containsExactly(before.remoteId)
    }

    @Test
    fun `a retry of the same content is recognised under every policy`() = runTest {
        val file = source(500)
        val first = client().upload(request(file))
        server.requests.clear()

        for (policy in ConflictPolicy.entries) {
            assertThat(client().upload(request(file, conflict = policy))).isEqualTo(first)
        }

        assertThat(server.requests.none { it.method == "PATCH" }).isTrue()
        assertThat(server.requests.none(::isMultipart)).isTrue()
        assertThat(server.uploadedFiles()).hasSize(1)
    }

    @Test
    fun `a copy is numbered before the extension, and a name with none is numbered at its end`() {
        assertThat(DriveClient.numbered("Scan.pdf", 2)).isEqualTo("Scan (2).pdf")
        assertThat(DriveClient.numbered("a.b.pdf", 3)).isEqualTo("a.b (3).pdf")
        assertThat(DriveClient.numbered("Scan", 2)).isEqualTo("Scan (2)")
        assertThat(DriveClient.numbered(".hidden", 2)).isEqualTo(".hidden (2)")
    }

    // ------------------------------------------------------------------------------------------------------------
    // Converted bodies (FR-SND-014): the Google type is in the metadata, the body is the media
    // ------------------------------------------------------------------------------------------------------------

    @Test
    fun `a converted body names the Google type in its metadata and is sent as the media type`() = runTest {
        val html = "<p>Total 12.50</p>".toByteArray(Charsets.UTF_8)
        val upload = DriveUpload(
            name = "Receipt 12",
            subfolder = null,
            contentHash = sha256(html),
            media = Media.bytes("text/html", html),
            conflict = ConflictPolicy.KEEP_BOTH,
            convertTo = "application/vnd.google-apps.document",
        )

        val result = client().store(upload, resumeToken = null)

        val post = server.requests.single(::isMultipart)
        val parts = MultipartParts.split(post.body, post.headers["content-type"]!!.substringAfter("boundary="))!!
        val metadata = Json.parseToJsonElement(parts[0].second.toString(Charsets.UTF_8)).jsonObject
        assertThat(metadata["mimeType"]!!.jsonPrimitive.content).isEqualTo("application/vnd.google-apps.document")
        assertThat(parts[1].first).isEqualTo("Content-Type: text/html")
        val stored = server.uploadedFiles().single()
        assertThat(stored.mimeType).isEqualTo("application/vnd.google-apps.document")
        assertThat(stored.content).isEqualTo(html)
        assertThat(result).isEqualTo(UploadResult.Stored(stored.id, html.size.toLong()))
    }

    @Test
    fun `a converted body that is already there is not written again`() = runTest {
        val csv = "a,b\r\n1,2\r\n".toByteArray(Charsets.UTF_8)
        val upload = DriveUpload(
            name = "Table",
            subfolder = "Receipts",
            contentHash = sha256(csv),
            media = Media.bytes("text/csv", csv),
            conflict = ConflictPolicy.KEEP_BOTH,
            convertTo = "application/vnd.google-apps.spreadsheet",
        )
        val client = client()
        val first = client.store(upload, resumeToken = null)
        server.requests.clear()

        val second = client.store(upload, resumeToken = null)

        assertThat(second).isEqualTo(first)
        assertThat(server.requests.none(::isMultipart)).isTrue()
        assertThat(server.uploadedFiles().single().mimeType).isEqualTo("application/vnd.google-apps.spreadsheet")
    }

    private fun rateError(reason: String): ByteArray =
        """{"error":{"errors":[{"domain":"usageLimits","reason":"$reason","message":"m"}],"code":403,"message":"m"}}"""
            .toByteArray()

    private companion object {
        const val CHUNK = DriveClient.CHUNK_GRANULE
        const val SIZE = 700_000
    }
}
