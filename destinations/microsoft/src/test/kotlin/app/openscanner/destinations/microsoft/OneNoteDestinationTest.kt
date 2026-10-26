// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.microsoft

import app.openscanner.core.security.InMemoryEgressAuditLog
import app.openscanner.destinations.microsoft.FakeGraphServer.Named
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A scan as a OneNote page (FR-SND-014): the multipart shape, the notebook and section found or created, a chosen
 * section, the duplicate guard (a content reference in the page, matched by title and content), and the 25 MB limit.
 */
class OneNoteDestinationTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val server = FakeGraphServer()
    private val settings = server.settings()
    private val audit = InMemoryEgressAuditLog()
    private val vault = InMemorySecretVault().apply {
        write(MicrosoftSignIn.ONENOTE.vaultName(MicrosoftAuth.REFRESH_TOKEN), FakeGraphServer.REFRESH_TOKEN)
    }

    private fun destination() = OneNoteDestination(settings, vault, loopbackHttp(audit))

    @After
    fun stop() = server.close()

    private fun request(bytes: ByteArray = "%PDF-1.7 scan".toByteArray(), name: String = "Scan 1.pdf"): UploadRequest {
        val file = temp.newFile().apply { writeBytes(bytes) }
        return UploadRequest(file, name, "application/pdf", sha256(bytes), null, null)
    }

    @Test
    fun `without a chosen section the OpenScanner notebook and its Scans section are found or created`() = runTest {
        val bytes = "%PDF-1.7 scan".toByteArray()

        val result = destination().upload(request(bytes))

        val notebook = server.notebooks.single()
        assertThat(notebook.name).isEqualTo("OpenScanner")
        val section = server.sections.single()
        assertThat(section.name).isEqualTo("Scans")
        assertThat(section.parent).isEqualTo(notebook.id)
        val page = server.pages.single()
        assertThat(page.parent).isEqualTo(section.id)
        assertThat(result).isEqualTo(UploadResult.Stored(page.id, bytes.size.toLong()))
        assertThat(MicrosoftChoices(vault).defaultOneNoteSectionId()).isEqualTo(section.id)
    }

    @Test
    fun `the page is a multipart post whose presentation names the file and whose file part is the bytes`() = runTest {
        val bytes = "%PDF-1.7 scan".toByteArray()

        destination().upload(request(bytes))

        val post = server.requests.single { it.method == "POST" && it.path.endsWith("/pages") }
        val contentType = post.headers["content-type"]!!
        assertThat(contentType).startsWith("multipart/form-data; boundary=")
        val parts = MultipartParts.split(post.body, contentType.substringAfter("boundary="))!!
        assertThat(parts).hasSize(2)
        assertThat(parts[0].first).contains("name=\"Presentation\"")
        assertThat(parts[0].first).contains("Content-Type: text/html")
        assertThat(parts[1].first).contains("name=\"fileBlock\"")
        assertThat(parts[1].first).contains("Content-Type: application/pdf")
        assertThat(parts[1].second).isEqualTo(bytes)
        val page = server.pages.single()
        assertThat(page.html).contains("<title>Scan 1.pdf</title>")
        // The first line is the file's name; the duplicate guard's reference rides on its data-id, where it is not shown.
        assertThat(page.html).containsMatch("<p data-id=\"openscanner-[0-9a-f]+\">Scan 1.pdf</p>")
        assertThat(page.html)
            .contains("data-attachment=\"Scan 1.pdf\" data=\"name:fileBlock\" type=\"application/pdf\"")
        assertThat(page.file).isEqualTo(bytes)
    }

    @Test
    fun `the presentation escapes the file's name`() {
        val html = MicrosoftOneNote.presentation("Tom & <Jerry>.pdf", "application/pdf")

        assertThat(html).contains("<title>Tom &amp; &lt;Jerry&gt;.pdf</title>")
        assertThat(html).doesNotContain("<Jerry>")
    }

    @Test
    fun `a chosen section receives the page, and no notebook is looked up`() = runTest {
        MicrosoftChoices(vault).chooseOneNoteSection(MicrosoftPick(id = "sec-9", name = "Receipts"))

        val result = destination().upload(request())

        assertThat(server.requests.single { it.method == "POST" && it.path.endsWith("/pages") }.path)
            .isEqualTo("/v1.0/me/onenote/sections/sec-9/pages")
        assertThat(server.requests.none { it.path.contains("/me/onenote/notebooks") }).isTrue()
        assertThat(result).isInstanceOf(UploadResult.Stored::class.java)
    }

    @Test
    fun `the default section is remembered, so a second page needs no notebook lookup`() = runTest {
        destination().upload(request(name = "Scan 1.pdf"))
        server.requests.clear()

        destination().upload(request(name = "Scan 2.pdf"))

        assertThat(server.requests.none { it.path.contains("/me/onenote/notebooks") }).isTrue()
        assertThat(server.pages).hasSize(2)
    }

    @Test
    fun `a page with the same title made in the last day is taken for this upload`() = runTest {
        val first = destination().upload(request()) as UploadResult.Stored
        server.requests.clear()

        val second = destination().upload(request())

        assertThat(second).isEqualTo(UploadResult.Stored(first.remoteId, first.remoteSize))
        // Only page writes count: a fresh destination's token refresh is also a POST, to /token.
        assertThat(server.requests.count { it.method == "POST" && it.path.endsWith("/pages") }).isEqualTo(0)
        assertThat(server.pages).hasSize(1)
    }

    @Test
    fun `a second document with the same title and other content is made as a page of its own`() = runTest {
        val first = destination().upload(request(bytes = "%PDF-1.7 receipt one".toByteArray())) as UploadResult.Stored

        val second = destination().upload(request(bytes = "%PDF-1.7 receipt two".toByteArray())) as UploadResult.Stored

        assertThat(second.remoteId).isNotEqualTo(first.remoteId)
        assertThat(server.pages.count { it.name == "Scan 1.pdf" }).isEqualTo(2)
    }

    @Test
    fun `a page of that title from before the window is not taken for this upload`() = runTest {
        MicrosoftChoices(vault).chooseOneNoteSection(MicrosoftPick(id = "sec-9", name = "Receipts"))
        server.pages += Named(
            id = "old-page",
            name = "Scan 1.pdf",
            parent = "sec-9",
            createdDateTime = "2020-01-01T00:00:00Z",
            html = null,
            file = null,
        )

        val result = destination().upload(request())

        assertThat(result).isInstanceOf(UploadResult.Stored::class.java)
        assertThat((result as UploadResult.Stored).remoteId).isNotEqualTo("old-page")
        assertThat(server.requests.count { it.method == "POST" && it.path.endsWith("/pages") }).isEqualTo(1)
    }

    @Test
    fun `a file over the part limit is refused without a request`() = runTest {
        val account = MicrosoftAccount(MicrosoftSignIn.ONENOTE, settings, vault, loopbackHttp(audit))
        val oneNote = MicrosoftOneNote(account.graph, account.choices, maxPartBytes = 10)

        val result = oneNote.upload(request(ByteArray(100) { 1 }))

        assertThat(result).isEqualTo(UploadResult.Failed(MicrosoftReasons.ONENOTE_TOO_LARGE))
        assertThat(server.requests).isEmpty()
    }

    @Test
    fun `a section that is gone is forgotten and the attempt asks for a retry`() = runTest {
        MicrosoftChoices(vault).chooseOneNoteSection(MicrosoftPick(id = "sec-gone", name = "Old"))
        server.fault(matches = { it.method == "POST" && it.path.endsWith("/pages") }) { server.json(404, "{}") }

        val result = destination().upload(request())

        assertThat(result).isEqualTo(UploadResult.Retry(MicrosoftReasons.LOCATION_GONE))
    }

    @Test
    fun `it is not offered without a client id, and sends nothing`() = runTest {
        val unconfigured = OneNoteDestination(settings.copy(clientId = ""), vault, loopbackHttp(audit))

        assertThat(unconfigured.isOffered()).isFalse()
        assertThat(unconfigured.upload(request())).isEqualTo(UploadResult.Failed(MicrosoftReasons.CLIENT_REFUSED))
        assertThat(server.requests).isEmpty()
    }

    @Test
    fun `it is offered under the onenote id`() {
        assertThat(destination().isOffered()).isTrue()
        assertThat(destination().id).isEqualTo("onenote")
    }
}
