// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.naming

import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.extract.EVAL_TODAY
import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.core.domain.extract.MetadataField
import app.openscanner.core.domain.extract.ocrLine
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Ids
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrOutcome
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrRequest
import app.openscanner.engine.ocr.RecognizerRegistry
import app.openscanner.engine.ocr.TextRecognizer
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.util.Locale

/** The naming stage: a saved document is named from its text, once, and never a name the person chose. */
class DocumentNamingStageTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val dispatchers = TestDispatchers(eager = true)
    private val store = FakeDocumentStore()
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers, search = store.search)
    }
    private val fields by lazy { ExtractedFieldRepository(store.extractedFields, dispatchers, now = { 1_000L }) }
    private var policy = NamingPolicy()
    private val gb = Locale.forLanguageTag("en-GB")

    /** A recogniser that answers each page with the lines it was given, in the order the pages are read. */
    private class Scripted(private val pages: MutableList<List<OcrLine>>) : TextRecognizer {
        override val engine = "scripted"
        override val engineVersion = "1"
        override val isAvailable = true
        override val supportedLanguages = emptySet<String>()

        override suspend fun recognize(request: OcrRequest): OcrOutcome =
            OcrOutcome.Recognised(OcrPageResult(request.pageId, pages.removeAt(0), "en", engine, engineVersion))
    }

    private val invoice = listOf(
        ocrLine("Acme Ltd", top = 0.03f, height = 0.045f),
        ocrLine("Invoice INV-1042", top = 0.1f, height = 0.03f),
        ocrLine("Invoice date: 14/03/2026", top = 0.16f, height = 0.025f),
        ocrLine("Total due £240.00", top = 0.6f, height = 0.03f),
    )

    /** A document with one page per list of [lines] (the text OCR is taken to have read), and the stage that names it. */
    private suspend fun document(
        vararg lines: List<OcrLine>,
        title: String = "Scan 14:03",
        draft: Boolean = false,
        lockTitle: Boolean = false,
    ): DocumentId {
        val script = lines.toMutableList()
        val job = OcrJob(RecognizerRegistry(listOf(Scripted(script))), temp.store, { OsResult.success(Unit) }, dispatchers)
        val document = repository.create(title = title, isDraft = draft, lockTitle = lockTitle)
        lines.forEach { _ ->
            val id = Ids.page()
            val original = temp.store.originalFile(document.id, id).apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf(1, 2, 3))
            }
            repository.addPage(document.id, original.absolutePath, "h", "capture", pageId = id, width = 10, height = 10)
            job.recognize(repository.page(id)!!)
        }
        return document.id
    }

    /**
     * The stage. It only reads the text OCR recorded (the recorded result is what the store holds, whichever job wrote it), so
     * it is given a reader with no recogniser at all.
     */
    private val naming by lazy {
        DocumentNamingStage(
            documents = repository,
            ocr = OcrJob(RecognizerRegistry(emptyList()), temp.store, { OsResult.success(Unit) }, dispatchers),
            fields = fields,
            policy = { policy },
            locale = { gb },
            today = { EVAL_TODAY },
        )
    }

    /** Runs the stage for [id], on the OCR the document was read with. */
    private suspend fun run(id: DocumentId): Boolean = naming.run(id)

    private suspend fun titleOf(id: DocumentId): String = repository.document(id)!!.title

    // ------------------------------------------------------------------ naming

    @Test
    fun `an unnamed document is named from its date and issuer when it is saved`() = runTest {
        val id = document(invoice)
        assertThat(run(id)).isTrue()
        assertThat(titleOf(id)).isEqualTo("2026-03-14 Acme Ltd")
    }

    @Test
    fun `a pdf is named from the text it is given, and a person's file name keeps its title but not its values`() = runTest {
        // A9-D02: a PDF document has no page records; its own text is handed to the stage.
        val scan = repository.create(title = "scan_0012").id
        val lease = repository.create(title = "Lease agreement").id
        val text = listOf(ExtractionPage("pdf:x", 0, OcrPageResult("pdf:x", invoice, "und", "pdf-text-layer", "1")))

        assertThat(naming.runOnText(scan, text, mayRename = true)).isTrue()
        assertThat(naming.runOnText(lease, text, mayRename = false)).isFalse()

        assertThat(titleOf(scan)).isEqualTo("2026-03-14 Acme Ltd")
        assertThat(titleOf(lease)).isEqualTo("Lease agreement")
        assertThat(fields.get(lease).map { it.field }).contains(MetadataField.ISSUER)
    }

    @Test
    fun `naming twice gives the same name, and the second run changes nothing`() = runTest {
        val id = document(invoice)
        assertThat(run(id)).isTrue()
        assertThat(run(id)).isFalse()
        assertThat(titleOf(id)).isEqualTo("2026-03-14 Acme Ltd")
    }

    @Test
    fun `a document whose title is already the name it would get is not written again`() = runTest {
        val id = document(invoice, title = "2026-03-14 Acme Ltd")
        assertThat(run(id)).isFalse()
    }

    @Test
    fun `the values read are kept with their page and box, and are the ones naming used`() = runTest {
        val id = document(invoice)
        run(id)
        val kept = fields.get(id).associateBy { it.field }
        assertThat(kept.getValue(MetadataField.DATE).value).isEqualTo("2026-03-14")
        assertThat(kept.getValue(MetadataField.ISSUER).value).isEqualTo("Acme Ltd")
        assertThat(kept.getValue(MetadataField.ISSUER).literal).isEqualTo("Acme Ltd")
        assertThat(kept.getValue(MetadataField.DATE).pageIndex).isEqualTo(0)
    }

    @Test
    fun `a document with no date is named from the rest`() = runTest {
        val id = document(listOf(ocrLine("Acme Ltd", top = 0.03f, height = 0.045f), ocrLine("Thank you", top = 0.2f, height = 0.03f)))
        run(id)
        assertThat(titleOf(id)).isEqualTo("Acme Ltd")
    }

    @Test
    fun `a name that is only the first line of the page is not applied on its own`() = runTest {
        // Nothing here reads as a company, a date or a document kind, so the name would be the first line, which has no confidence.
        val id = document(
            listOf(
                ocrLine("Dear Sam", top = 0.03f, height = 0.045f),
                ocrLine("Thank you for your letter", top = 0.2f, height = 0.03f),
            ),
        )
        assertThat(run(id)).isFalse()
        assertThat(titleOf(id)).isEqualTo("Scan 14:03")
    }

    @Test
    fun `a document with no text is left with the title it had`() = runTest {
        val id = document(emptyList(), title = "Scan 14:03")
        assertThat(run(id)).isFalse()
        assertThat(titleOf(id)).isEqualTo("Scan 14:03")
        assertThat(fields.get(id)).isEmpty()
    }

    @Test
    fun `a counter makes two documents with the same name different`() = runTest {
        policy = NamingPolicy(template = "{date:yyyy-MM-dd} {issuer} {counter}")
        val first = document(invoice)
        val second = document(invoice)
        run(first)
        run(second)
        assertThat(titleOf(first)).isEqualTo("2026-03-14 Acme Ltd 1")
        assertThat(titleOf(second)).isEqualTo("2026-03-14 Acme Ltd 2")
    }

    @Test
    fun `a template the person chose is used in place of the default`() = runTest {
        policy = NamingPolicy(template = "{issuer} {date:dd.MM.yyyy}")
        val id = document(invoice)
        run(id)
        assertThat(titleOf(id)).isEqualTo("Acme Ltd 14.03.2026")
    }

    // ------------------------------------------------------------------ what it must not touch

    @Test
    fun `a document the person has renamed is never renamed again`() = runTest {
        val id = document(invoice)
        repository.rename(id, "Lease for the flat")
        assertThat(run(id)).isFalse()
        assertThat(titleOf(id)).isEqualTo("Lease for the flat")
    }

    @Test
    fun `a renamed document still has its values read, so the details sheet can show them`() = runTest {
        val id = document(invoice)
        repository.rename(id, "Lease for the flat")
        run(id)
        assertThat(fields.get(id).map { it.field }).contains(MetadataField.DATE)
    }

    @Test
    fun `a title taken from a file name is locked, and is not renamed`() = runTest {
        val id = document(invoice, title = "scan-0042.pdf", lockTitle = true)
        assertThat(run(id)).isFalse()
        assertThat(titleOf(id)).isEqualTo("scan-0042.pdf")
    }

    @Test
    fun `a draft is not named, because its name is taken when it is saved`() = runTest {
        val id = document(invoice, draft = true)
        assertThat(run(id)).isFalse()
        assertThat(titleOf(id)).isEqualTo("Scan 14:03")
        assertThat(fields.get(id)).isEmpty()
    }

    @Test
    fun `with naming turned off the document keeps its title, and its values are still read`() = runTest {
        policy = NamingPolicy(enabled = false)
        val id = document(invoice)
        assertThat(run(id)).isFalse()
        assertThat(titleOf(id)).isEqualTo("Scan 14:03")
        assertThat(fields.get(id)).isNotEmpty()
    }

    @Test
    fun `the repository refuses an automatic name over a rename that landed first`() = runTest {
        val id = document(invoice)
        repository.rename(id, "Mine")
        assertThat(repository.nameAutomatically(id, "2026-03-14 Acme Ltd")).isFalse()
        assertThat(titleOf(id)).isEqualTo("Mine")
    }

    @Test
    fun `the counter steps past the titles of other live documents only`() = runTest {
        policy = NamingPolicy(template = "{issuer} {counter}")
        val other = document(invoice, title = "Acme Ltd 1")
        val mine = document(invoice)
        repository.trash(other)
        run(mine)
        assertThat(titleOf(mine)).isEqualTo("Acme Ltd 1")
    }

    @Test
    fun `a date the person settled survives a later reading of the same text`() = runTest {
        val id = document(invoice)
        run(id)
        fields.settle(id, MetadataField.DATE, "2026-05-01", 1f)
        // A processing run (after a page is turned, say) reads the same text again.
        run(id)
        assertThat(fields.valueOf(id, MetadataField.DATE)?.value).isEqualTo("2026-05-01")
        assertThat(fields.valueOf(id, MetadataField.DATE)?.confidence).isEqualTo(1f)
        // The name follows the value the person settled, not the one the text gave.
        assertThat(titleOf(id)).isEqualTo("2026-05-01 Acme Ltd")
    }
}
