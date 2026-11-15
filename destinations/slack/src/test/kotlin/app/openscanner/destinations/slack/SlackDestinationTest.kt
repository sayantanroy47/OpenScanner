// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.slack

import app.openscanner.core.security.EgressConsent
import app.openscanner.core.security.InMemoryEgressAuditLog
import app.openscanner.feature.sendto.api.DestinationConnection
import app.openscanner.feature.sendto.api.ReasonKeys
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SlackDestinationTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val server = FakeSlackServer()
    private val vault = InMemorySecretVault()
    private val audit = InMemoryEgressAuditLog()
    private val logged = mutableListOf<String>()
    private var text = "Total 12.00\nThank you"

    private val documents = object : SlackDocuments {
        override suspend fun textOf(documentId: String?): String = text
    }

    @After
    fun tearDown() {
        server.close()
    }

    /** A destination that reaches the loopback server; its upload addresses are the server's own host. */
    private fun destination(
        consent: EgressConsent = EgressConsent.Destinations,
        uploadHosts: Set<String> = setOf(server.hostPort),
        uploadScheme: String = "http",
    ): SlackDestination = SlackDestination(
        vault = vault,
        client = SlackClient(
            loopbackHttp(audit, consent),
            apiBase = server.apiBase,
            uploadHosts = uploadHosts,
            uploadScheme = uploadScheme,
        ),
        documents = documents,
        log = { logged += it },
    )

    /** Sets up and checks a connection the way the setup screen and the settings' resume do. */
    private suspend fun connect(): SlackDestination {
        val destination = destination()
        SlackVault.stage(vault, FakeSlackServer.TOKEN, FakeSlackServer.CHANNEL)
        assertThat(destination.finishConnect()).isTrue()
        return destination
    }

    private fun file(name: String, bytes: ByteArray): File = temp.newFile(name).apply { writeBytes(bytes) }

    private fun request(file: File, displayName: String = "Invoice.pdf"): UploadRequest = UploadRequest(
        file = file,
        displayName = displayName,
        mimeType = "application/pdf",
        contentHash = "unused",
        resumeToken = null,
        subfolder = null,
    )

    @Test
    fun finishConnectKeepsAVerifiedChannelAndNamesIt() = runTest {
        val destination = connect()

        assertThat(vault.values[SlackVaultNames.TOKEN]).isEqualTo(FakeSlackServer.TOKEN)
        assertThat(vault.values[SlackVaultNames.CHANNEL]).isEqualTo(FakeSlackServer.CHANNEL)
        assertThat(vault.values[SlackVaultNames.ACCOUNT]).isEqualTo("Acme · #receipts")
        assertThat(vault.values.containsKey(SlackVaultNames.PENDING_TOKEN)).isFalse()
        assertThat(destination.connection()).isEqualTo(DestinationConnection.Connected("Acme · #receipts"))
    }

    @Test
    fun finishConnectRefusesARevokedToken() = runTest {
        val destination = destination()
        server.validTokens.clear()
        SlackVault.stage(vault, FakeSlackServer.TOKEN, FakeSlackServer.CHANNEL)

        assertThat(destination.finishConnect()).isFalse()

        assertThat(vault.values.containsKey(SlackVaultNames.TOKEN)).isFalse()
        assertThat(vault.values[SlackVaultNames.LAST_ERROR]).isEqualTo(SlackReasons.TOKEN_REJECTED)
    }

    @Test
    fun finishConnectRefusesAChannelSlackCannotFind() = runTest {
        val destination = destination()
        SlackVault.stage(vault, FakeSlackServer.TOKEN, "C9999999999")

        assertThat(destination.finishConnect()).isFalse()

        assertThat(vault.values[SlackVaultNames.LAST_ERROR]).isEqualTo(SlackReasons.CHANNEL_NOT_FOUND)
        assertThat(vault.values.containsKey(SlackVaultNames.TOKEN)).isFalse()
    }

    @Test
    fun finishConnectAcceptsAChannelTheTokenMayNotRead() = runTest {
        val destination = destination()
        server.fault(matches = { it.path == "/api/conversations.info" }) {
            FakeSlackServer.Response(200, body = """{"ok":false,"error":"missing_scope"}""")
        }
        SlackVault.stage(vault, FakeSlackServer.TOKEN, FakeSlackServer.CHANNEL)

        assertThat(destination.finishConnect()).isTrue()

        assertThat(vault.values[SlackVaultNames.CHANNEL]).isEqualTo(FakeSlackServer.CHANNEL)
        assertThat(vault.values[SlackVaultNames.ACCOUNT]).isEqualTo("Acme")
    }

    @Test
    fun uploadRunsTheThreeCallsAndSharesTheFileWithItsTitleAndText() = runTest {
        val destination = connect()
        val bytes = ByteArray(3000) { (it % 97).toByte() }
        val file = file("scan.pdf", bytes)

        val result = destination.upload(request(file))

        assertThat(result).isEqualTo(UploadResult.Stored(remoteId = "F1", remoteSize = 3000L))
        assertThat(server.received["F1"]!!.contentEquals(bytes)).isTrue()
        assertThat(server.requestsTo("/api/files.getUploadURLExternal")).hasSize(1)
        val share = server.shares.single()
        assertThat(share["channel_id"]).isEqualTo(FakeSlackServer.CHANNEL)
        assertThat(share["initial_comment"]).isEqualTo("Invoice\n\nTotal 12.00\nThank you")
        val files = Json.parseToJsonElement(share["files"]!!).jsonArray
        assertThat(files.single().jsonObject["id"]!!.jsonPrimitive.content).isEqualTo("F1")
        assertThat(files.single().jsonObject["title"]!!.jsonPrimitive.content).isEqualTo("Invoice")
    }

    @Test
    fun aFileSlackAlreadyShares_afterALostReply_isTakenAsSentAndNotUploadedAgain() = runTest {
        val destination = connect()
        val file = file("scan.pdf", ByteArray(3000) { 1 })
        server.uploadedFiles += "F-SHARED"
        server.sharedFiles += "F-SHARED"
        vault.write(SlackVaultNames.PENDING_FILE + request(file).contentHash, "F-SHARED")

        val result = destination.upload(request(file))

        assertThat(result).isEqualTo(UploadResult.Stored(remoteId = "F-SHARED", remoteSize = 3000L))
        assertThat(server.requestsTo("/api/files.getUploadURLExternal")).isEmpty()
        assertThat(server.shares).isEmpty()
    }

    @Test
    fun aFileUploadedButNotShared_afterALostReply_isSharedWithoutAnotherUpload() = runTest {
        val destination = connect()
        val file = file("scan.pdf", ByteArray(3000) { 2 })
        server.uploadedFiles += "F-PENDING"
        vault.write(SlackVaultNames.PENDING_FILE + request(file).contentHash, "F-PENDING")

        val result = destination.upload(request(file))

        assertThat(result).isEqualTo(UploadResult.Stored(remoteId = "F-PENDING", remoteSize = 3000L))
        assertThat(server.requestsTo("/api/files.getUploadURLExternal")).isEmpty()
        assertThat(server.shares.single()["files"]).contains("F-PENDING")
    }

    @Test
    fun aCommentWithNoTextIsJustTheTitle() = runTest {
        val destination = connect()
        text = ""

        destination.upload(request(file("scan.pdf", ByteArray(10))))

        assertThat(server.shares.single()["initial_comment"]).isEqualTo("Invoice")
    }

    @Test
    fun anUploadAddressOutsideSlacksFileHostIsRefusedBeforeAnyByteIsSent() = runTest {
        val destination = destination(uploadHosts = setOf("files.slack.com"), uploadScheme = "https")
        SlackVault.stage(vault, FakeSlackServer.TOKEN, FakeSlackServer.CHANNEL)
        assertThat(destination.finishConnect()).isTrue()
        server.uploadUrl = "https://evil.example/upload/F1"

        val result = destination.upload(request(file("scan.pdf", ByteArray(10))))

        assertThat(result).isEqualTo(UploadResult.Failed(SlackReasons.UPLOAD_REFUSED))
        assertThat(server.received).isEmpty()
        assertThat(server.shares).isEmpty()
        assertThat(logged.single()).contains("outside its file host")
    }

    @Test
    fun aLookalikeHostIsRefusedToo() = runTest {
        val destination = destination(uploadHosts = setOf("files.slack.com"), uploadScheme = "https")
        SlackVault.stage(vault, FakeSlackServer.TOKEN, FakeSlackServer.CHANNEL)
        destination.finishConnect()
        server.uploadUrl = "https://files.slack.com.example/upload/F1"

        assertThat(destination.upload(request(file("scan.pdf", ByteArray(10)))))
            .isEqualTo(UploadResult.Failed(SlackReasons.UPLOAD_REFUSED))
        assertThat(server.received).isEmpty()
    }

    @Test
    fun aRateLimitIsRetriedAfterTheWaitSlackAsks() = runTest {
        val destination = connect()
        server.fault(matches = { it.path == "/api/files.getUploadURLExternal" }) {
            FakeSlackServer.Response(200, mapOf("Retry-After" to "3"), """{"ok":false,"error":"ratelimited"}""")
        }

        val result = destination.upload(request(file("scan.pdf", ByteArray(10))))

        assertThat(result).isEqualTo(UploadResult.Retry(SlackReasons.RATE_LIMITED, 3_000L))
    }

    @Test
    fun aShareSlackAsksToWaitForIsSharedOnRetryWithoutUploadingTheBytesAgain() = runTest {
        val destination = connect()
        server.fault(times = 1, matches = { it.path == "/api/files.completeUploadExternal" }) {
            FakeSlackServer.Response(200, mapOf("Retry-After" to "3"), """{"ok":false,"error":"ratelimited"}""")
        }
        val file = file("scan.pdf", ByteArray(3000) { 4 })

        val first = destination.upload(request(file))
        val second = destination.upload(request(file))

        assertThat(first).isEqualTo(UploadResult.Retry(SlackReasons.RATE_LIMITED, 3_000L))
        assertThat(second).isInstanceOf(UploadResult.Stored::class.java)
        assertThat(server.requestsTo("/api/files.getUploadURLExternal")).hasSize(1)
        assertThat(server.shares).hasSize(1)
    }

    @Test
    fun aRevokedTokenAtUploadNeedsSignInAgain() = runTest {
        val destination = connect()
        server.validTokens.clear()

        val result = destination.upload(request(file("scan.pdf", ByteArray(10))))

        assertThat(result).isEqualTo(UploadResult.NeedsSignIn)
        assertThat(vault.values[SlackVaultNames.SIGN_IN_AGAIN]).isEqualTo("1")
        assertThat(destination.connection()).isEqualTo(DestinationConnection.SignInAgain)
    }

    @Test
    fun aBotNotInTheChannelFailsWithTheChannelReason() = runTest {
        val destination = connect()
        server.completeError = "not_in_channel"

        assertThat(destination.upload(request(file("scan.pdf", ByteArray(10)))))
            .isEqualTo(UploadResult.Failed(SlackReasons.CHANNEL))
    }

    @Test
    fun anErrorTheAppDoesNotNameFailsAndIsLogged() = runTest {
        val destination = connect()
        server.completeError = "something_new"

        assertThat(destination.upload(request(file("scan.pdf", ByteArray(10)))))
            .isEqualTo(UploadResult.Failed(SlackReasons.REFUSED))
        assertThat(logged.single()).contains("something_new")
    }

    @Test
    fun aSendWithoutTheDestinationsConsentIsBlockedBeforeAnyRequest() = runTest {
        connect()
        val blocked = destination(consent = EgressConsent.None)

        assertThat(blocked.upload(request(file("scan.pdf", ByteArray(10)))))
            .isEqualTo(UploadResult.Failed(ReasonKeys.EGRESS_BLOCKED))
        assertThat(server.shares).isEmpty()
    }

    @Test
    fun disconnectForgetsTheTokenAndTheChannel() = runTest {
        val destination = connect()

        destination.disconnect()

        assertThat(vault.values).isEmpty()
        assertThat(destination.connection()).isEqualTo(DestinationConnection.NotConnected)
    }
}
