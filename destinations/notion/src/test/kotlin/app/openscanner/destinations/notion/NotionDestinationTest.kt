// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.notion

import app.openscanner.core.security.EgressConsent
import app.openscanner.core.security.InMemoryEgressAuditLog
import app.openscanner.feature.sendto.api.DestinationConnection
import app.openscanner.feature.sendto.api.ReasonKeys
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import kotlin.time.Instant

class NotionDestinationTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val server = FakeNotionServer()
    private val vault = InMemorySecretVault()
    private val audit = InMemoryEgressAuditLog()
    private var document: NotionDocument? = sampleDocument()

    private val documents = object : NotionDocuments {
        override suspend fun read(documentId: String?): NotionDocument? = document
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun destination(consent: EgressConsent = EgressConsent.Destinations): NotionDestination = NotionDestination(
        vault = vault,
        client = NotionClient(loopbackHttp(audit, consent), server.apiBase),
        documents = documents,
        now = System::currentTimeMillis,
    )

    /** Sets up and checks a connection the way the setup screen and the settings' resume do. */
    private suspend fun connect(): NotionDestination {
        val destination = destination()
        NotionVault.stage(vault, FakeNotionServer.TOKEN, FakeNotionServer.PAGE_ID)
        assertThat(destination.finishConnect()).isTrue()
        return destination
    }

    private fun file(name: String, bytes: ByteArray): File = temp.newFile(name).apply { writeBytes(bytes) }

    private fun request(file: File, displayName: String = "Invoice.pdf"): UploadRequest = UploadRequest(
        file = file,
        displayName = displayName,
        mimeType = "application/pdf",
        contentHash = sha256(file.readBytes()),
        resumeToken = null,
        subfolder = null,
    )

    @Test
    fun finishConnectKeepsAVerifiedSetupAndForgetsThePendingOne() = runTest {
        val destination = connect()

        assertThat(vault.values[NotionVaultNames.TOKEN]).isEqualTo(FakeNotionServer.TOKEN)
        assertThat(vault.values[NotionVaultNames.PAGE]).isEqualTo(FakeNotionServer.PAGE_ID)
        assertThat(vault.values[NotionVaultNames.BOT_ID]).isEqualTo(FakeNotionServer.BOT_ID)
        assertThat(vault.values.containsKey(NotionVaultNames.PENDING_TOKEN)).isFalse()
        assertThat(vault.values.containsKey(NotionVaultNames.PENDING_PAGE)).isFalse()
        assertThat(destination.connection()).isEqualTo(DestinationConnection.Connected(FakeNotionServer.WORKSPACE))
    }

    @Test
    fun finishConnectRefusesATokenNotionDoesNotKnow() = runTest {
        val destination = destination()
        NotionVault.stage(vault, "ntn_wrong", FakeNotionServer.PAGE_ID)

        assertThat(destination.finishConnect()).isFalse()

        assertThat(vault.values.containsKey(NotionVaultNames.TOKEN)).isFalse()
        assertThat(vault.values[NotionVaultNames.LAST_ERROR]).isEqualTo(NotionReasons.TOKEN_REJECTED)
        assertThat(vault.values.containsKey(NotionVaultNames.PENDING_TOKEN)).isFalse()
        assertThat(destination.connection()).isEqualTo(DestinationConnection.NotConnected)
    }

    @Test
    fun finishConnectReportsAPageTheIntegrationCannotSee() = runTest {
        val destination = destination()
        NotionVault.stage(vault, FakeNotionServer.TOKEN, "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")

        assertThat(destination.finishConnect()).isFalse()

        assertThat(vault.values[NotionVaultNames.LAST_ERROR]).isEqualTo(NotionReasons.PAGE_NOT_SHARED)
        assertThat(vault.values.containsKey(NotionVaultNames.TOKEN)).isFalse()
    }

    @Test
    fun finishConnectWithNothingPendingChangesNothing() = runTest {
        val destination = destination()

        assertThat(destination.finishConnect()).isFalse()

        assertThat(server.requests).isEmpty()
    }

    @Test
    fun uploadCreatesOnePageWithTheFileFactsAndText() = runTest {
        val destination = connect()
        val bytes = ByteArray(4096) { (it % 251).toByte() }
        val file = file("scan.pdf", bytes)

        val result = destination.upload(request(file))

        assertThat(result).isInstanceOf(UploadResult.Stored::class.java)
        val stored = result as UploadResult.Stored
        val pages = server.pagesUnder(FakeNotionServer.PAGE_ID)
        assertThat(pages).hasSize(1)
        assertThat(stored.remoteId).isEqualTo(pages.single().id)
        assertThat(pages.single().title).isEqualTo("Invoice")

        val upload = server.uploads.values.single()
        assertThat(upload.single!!.contentEquals(bytes)).isTrue()
        assertThat(upload.filename).isEqualTo("Invoice.pdf")
        assertThat(upload.contentType).isEqualTo("application/pdf")

        val children = pages.single().children
        assertThat(children.first().jsonObject["type"]!!.jsonPrimitive.content).isEqualTo("file")
        assertThat(fileUploadId(children.first().jsonObject)).isEqualTo(upload.id)
        assertThat(paragraphText(children[1].jsonObject)).isEqualTo("Type: receipt · 3 pages · Tags: tax, home")
        // Under the facts, the short footer that lets a retry recognise this page as its own.
        assertThat(paragraphText(children[2].jsonObject)).startsWith("Scanned with OpenScanner · ")
        assertThat(paragraphText(children[3].jsonObject)).isEqualTo("Total 12.00")
    }

    @Test
    fun longTextIsChunkedIntoRichTextItemsOfAtMost2000Characters() = runTest {
        val destination = connect()
        val longLine = "x".repeat(4500)
        document = sampleDocument(text = "Short line\n$longLine")

        destination.upload(request(file("scan.pdf", ByteArray(10))))

        val children = server.pagesUnder(FakeNotionServer.PAGE_ID).single().children
        val longBlock = children.last().jsonObject
        val items = longBlock["paragraph"]!!.jsonObject["rich_text"]!!.jsonArray
        assertThat(items.map { it.jsonObject["text"]!!.jsonObject["content"]!!.jsonPrimitive.content.length })
            .containsExactly(2000, 2000, 500).inOrder()
    }

    @Test
    fun aFileOverTwentyMegabytesIsSentInPartsAndCompleted() = runTest {
        val destination = connect()
        val size = 21 * 1024 * 1024
        val bytes = ByteArray(size) { (it % 253).toByte() }
        val file = file("big.pdf", bytes)

        val result = destination.upload(request(file))

        assertThat(result).isInstanceOf(UploadResult.Stored::class.java)
        val upload = server.uploads.values.single()
        assertThat(upload.parts).isEqualTo(3)
        assertThat(upload.held.keys).containsExactly(1, 2, 3)
        assertThat(upload.completed!!.contentEquals(bytes)).isTrue()
        assertThat(server.requestsTo("POST", "/v1/file_uploads/${upload.id}/complete")).hasSize(1)
    }

    @Test
    fun aRetryOfTheSameSendDoesNotMakeASecondPage() = runTest {
        val destination = connect()
        val file = file("scan.pdf", ByteArray(100))

        val first = destination.upload(request(file)) as UploadResult.Stored
        val second = destination.upload(request(file)) as UploadResult.Stored

        assertThat(second.remoteId).isEqualTo(first.remoteId)
        assertThat(server.pagesUnder(FakeNotionServer.PAGE_ID)).hasSize(1)
    }

    @Test
    fun aSecondDocumentWithTheSameTitleAndOtherContentMakesItsOwnPage() = runTest {
        val destination = connect()

        val first = destination.upload(request(file("a.pdf", ByteArray(100)))) as UploadResult.Stored
        val second = destination.upload(request(file("b.pdf", ByteArray(101)))) as UploadResult.Stored

        assertThat(second.remoteId).isNotEqualTo(first.remoteId)
        assertThat(server.pagesUnder(FakeNotionServer.PAGE_ID)).hasSize(2)
    }

    @Test
    fun aRateLimitIsRetriedAfterTheWaitItAsks() = runTest {
        val destination = connect()
        server.fault(matches = { it.method == "GET" && it.path.startsWith("/v1/blocks/") }) {
            FakeNotionServer.Response(429, mapOf("Retry-After" to "2"), """{"object":"error","code":"rate_limited"}""")
        }

        val result = destination.upload(request(file("scan.pdf", ByteArray(10))))

        assertThat(result).isEqualTo(UploadResult.Retry(NotionReasons.RATE_LIMITED, 2_000L))
        assertThat(server.pagesUnder(FakeNotionServer.PAGE_ID)).isEmpty()
    }

    @Test
    fun aRefusedTokenNeedsSignInAgain() = runTest {
        val destination = connect()
        server.validTokens.clear()

        val result = destination.upload(request(file("scan.pdf", ByteArray(10))))

        assertThat(result).isEqualTo(UploadResult.NeedsSignIn)
        assertThat(vault.values[NotionVaultNames.SIGN_IN_AGAIN]).isEqualTo("1")
        assertThat(destination.connection()).isEqualTo(DestinationConnection.SignInAgain)
    }

    @Test
    fun aSendWithoutTheDestinationsConsentIsBlockedBeforeAnyRequest() = runTest {
        connect()
        val blocked = destination(consent = EgressConsent.None)

        val result = blocked.upload(request(file("scan.pdf", ByteArray(10))))

        assertThat(result).isEqualTo(UploadResult.Failed(ReasonKeys.EGRESS_BLOCKED))
        assertThat(server.pagesUnder(FakeNotionServer.PAGE_ID)).isEmpty()
    }

    @Test
    fun aSendWithNoParentPageSaysSo() = runTest {
        vault.write(NotionVaultNames.TOKEN, FakeNotionServer.TOKEN)
        vault.write(NotionVaultNames.BOT_ID, FakeNotionServer.BOT_ID)

        val result = destination().upload(request(file("scan.pdf", ByteArray(10))))

        assertThat(result).isEqualTo(UploadResult.Failed(NotionReasons.NOT_CHOSEN))
    }

    @Test
    fun disconnectForgetsTheTokenAndThePage() = runTest {
        val destination = connect()

        destination.disconnect()

        assertThat(vault.values).isEmpty()
        assertThat(destination.connection()).isEqualTo(DestinationConnection.NotConnected)
    }

    private fun fileUploadId(block: JsonObject): String =
        block["file"]!!.jsonObject["file_upload"]!!.jsonObject["id"]!!.jsonPrimitive.content

    private fun paragraphText(block: JsonObject): String = block["paragraph"]!!.jsonObject["rich_text"]!!.jsonArray
        .joinToString("") { it.jsonObject["text"]!!.jsonObject["content"]!!.jsonPrimitive.content }

    private fun sampleDocument(text: String = "Total 12.00\n\nThank you"): NotionDocument = NotionDocument(
        title = "Invoice",
        createdAt = Instant.parse("2026-10-19T10:00:00Z"),
        docType = "receipt",
        pageCount = 3,
        tags = listOf("tax", "home"),
        text = text,
    )

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
