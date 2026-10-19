// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.drive

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.security.InMemoryEgressAuditLog
import app.openscanner.feature.sendto.api.DestinationConnection
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import app.openscanner.engine.ocr.table.Table
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.time.Instant

/**
 * Google Docs and Google Sheets against a loopback Drive (FR-SND-014): the body each makes from the library, the conversion
 * Drive is asked for, the failures for a document with nothing to make it from, and the retry that is not written twice.
 */
class GoogleDestinationsTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val server = FakeDriveServer()
    private val vault = InMemorySecretVault().apply {
        write(DriveVaultNames.REFRESH_TOKEN, FakeDriveServer.REFRESH_TOKEN)
    }
    private val audit = InMemoryEgressAuditLog()

    @After
    fun stop() = server.close()

    private fun drive(clientId: String = FakeDriveServer.CLIENT_ID) =
        DriveDestination(server.settings(clientId), vault, loopbackHttp(audit))

    private fun docs(content: DocumentContent, clientId: String = FakeDriveServer.CLIENT_ID) =
        GoogleDocsDestination(drive(clientId), content) { number -> "Page $number" }

    private fun sheets(content: DocumentContent, clientId: String = FakeDriveServer.CLIENT_ID) =
        GoogleSheetsDestination(drive(clientId), content)

    private fun request(documentId: String? = "doc-1", displayName: String = "Receipt 12.pdf") = UploadRequest(
        // The exported file the queue prepared: a Google file is made from the document, so this one is never read.
        file = File(temp.root, "export.pdf"),
        displayName = displayName,
        mimeType = "application/pdf",
        contentHash = "export-hash",
        resumeToken = null,
        subfolder = "Receipts",
        documentId = documentId,
    )

    private fun document(title: String = "Receipt 12") = Document(
        id = DocumentId("doc-1"),
        title = title,
        createdAt = Instant.fromEpochMilliseconds(0),
        updatedAt = Instant.fromEpochMilliseconds(0),
    )

    private fun content(
        document: Document? = document(),
        texts: List<String> = listOf("Coffee 3.50", "Total 3.50"),
        tables: List<List<Table>> = listOf(emptyList(), emptyList()),
    ) = FakeContent(document, texts, tables)

    private class FakeContent(
        private val document: Document?,
        private val texts: List<String>,
        private val tables: List<List<Table>>,
    ) : DocumentContent {
        override suspend fun document(id: DocumentId): Document? = document

        override suspend fun pageTexts(id: DocumentId): List<String> = texts

        override suspend fun pageTables(id: DocumentId): List<List<Table>> = tables
    }

    private fun uploaded() = server.uploadedFiles().single()

    private fun multipartMetadata(): kotlinx.serialization.json.JsonObject {
        val post = server.requests.single { it.method == "POST" && it.query["uploadType"] == "multipart" }
        val parts = MultipartParts.split(post.body, post.headers["content-type"]!!.substringAfter("boundary="))!!
        return Json.parseToJsonElement(parts[0].second.toString(Charsets.UTF_8)).jsonObject
    }

    // ------------------------------------------------------------------------------------------------------------
    // Google Docs
    // ------------------------------------------------------------------------------------------------------------

    @Test
    fun `a document's text is sent as a Google Doc under the same folder, named without the extension`() = runTest {
        val result = docs(content()).upload(request())

        val metadata = multipartMetadata()
        assertThat(metadata["mimeType"]!!.jsonPrimitive.content).isEqualTo("application/vnd.google-apps.document")
        assertThat(metadata["name"]!!.jsonPrimitive.content).isEqualTo("Receipt 12")
        assertThat(metadata["parents"]!!.toString()).contains(server.folder("Receipts", server.folder("OpenScanner")!!.id)!!.id)
        val doc = uploaded()
        assertThat(doc.mimeType).isEqualTo("application/vnd.google-apps.document")
        assertThat(result).isEqualTo(UploadResult.Stored(doc.id, doc.content.size.toLong()))
    }

    @Test
    fun `the body is the title and the page text, escaped, with a heading for each page`() = runTest {
        docs(content(document = document("Shop & Co"), texts = listOf("Tom & Jerry <3", "VAT 20%")))
            .upload(request())

        val html = uploaded().content.toString(Charsets.UTF_8)
        assertThat(html).contains("<h1>Shop &amp; Co</h1>")
        assertThat(html).contains("<h2>Page 1</h2>")
        assertThat(html).contains("<p>Tom &amp; Jerry &lt;3</p>")
        assertThat(html).contains("<h2>Page 2</h2>")
        assertThat(html).contains("<p>VAT 20%</p>")
        assertThat(html).doesNotContain("Tom & Jerry")
        val contentType = server.requests.single { it.method == "POST" && it.query["uploadType"] == "multipart" }
            .headers["content-type"]!!
        assertThat(contentType).startsWith("multipart/related")
    }

    @Test
    fun `a page with no text has no heading and no paragraph`() = runTest {
        docs(content(texts = listOf("Coffee 3.50", "", "Total 3.50"))).upload(request())

        val html = uploaded().content.toString(Charsets.UTF_8)
        assertThat(html).contains("<h2>Page 1</h2>")
        assertThat(html).doesNotContain("<h2>Page 2</h2>")
        assertThat(html).contains("<h2>Page 3</h2>")
    }

    @Test
    fun `a document with no recognised text is not sent`() = runTest {
        val result = docs(content(texts = listOf("", "  "))).upload(request())

        assertThat(result).isEqualTo(UploadResult.Failed(DriveReasons.DOCS_NO_TEXT))
        assertThat(server.requests).isEmpty()
    }

    @Test
    fun `a send with no document id fails, and so does a document that is gone`() = runTest {
        assertThat(docs(content()).upload(request(documentId = null)))
            .isEqualTo(UploadResult.Failed(DriveReasons.DOCUMENT_MISSING))
        assertThat(docs(content(document = null)).upload(request()))
            .isEqualTo(UploadResult.Failed(DriveReasons.DOCUMENT_MISSING))
        assertThat(server.requests).isEmpty()
    }

    @Test
    fun `a retry of the same text is recognised and not written again`() = runTest {
        val first = docs(content()).upload(request())
        server.requests.clear()

        val second = docs(content()).upload(request())

        assertThat(second).isEqualTo(first)
        assertThat(server.requests.none { it.method == "POST" && it.query["uploadType"] == "multipart" }).isTrue()
        assertThat(server.uploadedFiles()).hasSize(1)
    }

    @Test
    fun `a corrected text is a different body, so it is written beside the first under a free name`() = runTest {
        docs(content(texts = listOf("Coffee 3.5"))).upload(request())

        docs(content(texts = listOf("Coffee 3.50"))).upload(request())

        assertThat(server.uploadedFiles().map { it.name }).containsExactly("Receipt 12", "Receipt 12 (2)").inOrder()
    }

    // ------------------------------------------------------------------------------------------------------------
    // Google Sheets
    // ------------------------------------------------------------------------------------------------------------

    @Test
    fun `the document's tables are sent as a Google Sheet, every table in the one sheet`() = runTest {
        val tables = listOf(
            listOf(Table.of(listOf(listOf("Item", "Price"), listOf("Tea", "1.50")))),
            listOf(Table.of(listOf(listOf("Total", "1.50")))),
        )
        val result = sheets(content(tables = tables)).upload(request())

        val metadata = multipartMetadata()
        assertThat(metadata["mimeType"]!!.jsonPrimitive.content).isEqualTo("application/vnd.google-apps.spreadsheet")
        val sheet = uploaded()
        assertThat(sheet.mimeType).isEqualTo("application/vnd.google-apps.spreadsheet")
        assertThat(sheet.content.toString(Charsets.UTF_8)).isEqualTo(
            "Item,Price\r\nTea,1.50\r\n,\r\nTotal,1.50\r\n",
        )
        assertThat(result).isEqualTo(UploadResult.Stored(sheet.id, sheet.content.size.toLong()))
    }

    @Test
    fun `a document with no table is not sent`() = runTest {
        val empty = Table.of(emptyList())

        val result = sheets(content(tables = listOf(listOf(empty), emptyList()))).upload(request())

        assertThat(result).isEqualTo(UploadResult.Failed(DriveReasons.SHEETS_NO_TABLE))
        assertThat(server.requests).isEmpty()
    }

    @Test
    fun `a retry of the same tables is recognised and not written again`() = runTest {
        val tables = listOf(listOf(Table.of(listOf(listOf("A", "B")))))
        val first = sheets(content(tables = tables)).upload(request())
        server.requests.clear()

        val second = sheets(content(tables = tables)).upload(request())

        assertThat(second).isEqualTo(first)
        assertThat(server.requests.none { it.method == "POST" && it.query["uploadType"] == "multipart" }).isTrue()
    }

    // ------------------------------------------------------------------------------------------------------------
    // The sign-in they share with Drive
    // ------------------------------------------------------------------------------------------------------------

    @Test
    fun `both are offered only when Drive is, and they report Drive's connection`() = runTest {
        assertThat(docs(content()).isOffered()).isTrue()
        assertThat(sheets(content()).isOffered()).isTrue()
        assertThat(docs(content()).connection()).isEqualTo(DestinationConnection.Connected(null))
        assertThat(sheets(content()).connection()).isEqualTo(DestinationConnection.Connected(null))

        assertThat(docs(content(), clientId = "").isOffered()).isFalse()
        assertThat(sheets(content(), clientId = "").isOffered()).isFalse()
        assertThat(sheets(content(), clientId = "").upload(request()))
            .isEqualTo(UploadResult.Failed(DriveReasons.CLIENT_REFUSED))
        assertThat(server.requests).isEmpty()
    }

    @Test
    fun `their ids are the ones the share sheet and the queue use`() {
        assertThat(docs(content()).id).isEqualTo(DestinationIds.GOOGLE_DOCS)
        assertThat(sheets(content()).id).isEqualTo(DestinationIds.GOOGLE_SHEETS)
    }
}
