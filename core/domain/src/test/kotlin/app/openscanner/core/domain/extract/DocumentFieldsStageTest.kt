// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.extract

import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.database.DocumentFieldsEntity
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentType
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** The pipeline's last stage: a card or a passport is read from the text OCR recorded, and the fields are kept. */
class DocumentFieldsStageTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val dispatchers = TestDispatchers(eager = true)
    private val store = FakeDocumentStore()
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers, search = store.search)
    }
    private val fields by lazy { DocumentFieldsRepository(store.documentFields, dispatchers) }

    /** A recogniser that answers each page with the lines it was given, in the order the pages are read. */
    private class Scripted(private val pages: MutableList<List<OcrLine>>) : TextRecognizer {
        override val engine = "scripted"
        override val engineVersion = "1"
        override val isAvailable = true
        override val supportedLanguages = emptySet<String>()

        override suspend fun recognize(request: OcrRequest): OcrOutcome =
            OcrOutcome.Recognised(OcrPageResult(request.pageId, pages.removeAt(0), "en", engine, engineVersion))
    }

    private suspend fun documentWith(type: DocumentType, vararg pages: List<OcrLine>): Document {
        val script = pages.toMutableList()
        val job = OcrJob(
            RecognizerRegistry(listOf(Scripted(script))),
            temp.store,
            { OsResult.success(Unit) },
            dispatchers,
        )
        val document = repository.create(title = "Scanned", docType = type)
        pages.forEach { _ ->
            val id = Ids.page()
            val original = temp.store.originalFile(document.id, id).apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf(1, 2, 3))
            }
            repository.addPage(document.id, original.absolutePath, "h", "capture", pageId = id, width = 10, height = 10)
            job.recognize(repository.page(id)!!)
        }
        stage = DocumentFieldsStage(repository, job, fields)
        return repository.document(document.id)!!
    }

    private lateinit var stage: DocumentFieldsStage

    private val cardFront = ocrPage(
        "Priya Raman" to 0.09f,
        "Senior Product Manager" to 0.05f,
        "Northwind Technologies Pvt Ltd" to 0.06f,
        "M: +91 98765 43210" to 0.04f,
    ).lines
    private val cardBack = ocrPage(
        "priya.raman@northwind.example" to 0.04f,
        "www.northwind.example" to 0.04f,
    ).lines

    private val passportPage = ocrPage(
        "PASSPORT" to 0.05f,
        "P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<" to 0.04f,
        "L898902C36UTO7408122F1204159ZE184226B<<<<<10" to 0.04f,
    ).lines

    @Test
    fun a_business_card_is_read_from_both_sides_and_the_fields_are_kept() = runTest {
        val document = documentWith(DocumentType.BUSINESS_CARD, cardFront, cardBack)

        assertThat(stage.run(document.id)).isTrue()

        val kept = fields.get(document.id) as DocumentFields.Contact
        assertThat(kept.draft.name).isEqualTo("Priya Raman")
        assertThat(kept.draft.phones.map { it.number }).containsExactly("+91 98765 43210")
        // The email is on the back; the front had none, so the sides are merged.
        assertThat(kept.draft.emails).containsExactly("priya.raman@northwind.example")
    }

    @Test
    fun a_passport_is_read_and_its_check_digits_are_kept_with_the_fields() = runTest {
        val document = documentWith(DocumentType.PASSPORT, passportPage)

        assertThat(stage.run(document.id)).isTrue()

        val kept = fields.observe(document.id).first() as DocumentFields.Passport
        assertThat(kept.mrz.surname).isEqualTo("ERIKSSON")
        assertThat(kept.mrz.documentNumber).isEqualTo("L898902C3")
        assertThat(kept.mrz.allValid).isTrue()
    }

    @Test
    fun a_document_of_any_other_type_is_left_alone() = runTest {
        val document = documentWith(DocumentType.DOCUMENT, passportPage)

        assertThat(stage.run(document.id)).isFalse()
        assertThat(fields.get(document.id)).isNull()
    }

    @Test
    fun a_pass_that_finds_nothing_keeps_what_an_earlier_pass_found() = runTest {
        val document = documentWith(DocumentType.PASSPORT, passportPage)
        stage.run(document.id)
        val blank = documentWith(DocumentType.PASSPORT, ocrPage("A page with no code on it" to 0.04f).lines)
        // A different document, so the first one is untouched by a blank pass over the second.
        assertThat(stage.run(blank.id)).isFalse()
        assertThat(fields.get(blank.id)).isNull()
        assertThat(fields.get(document.id)).isNotNull()
    }

    @Test
    fun a_row_this_build_cannot_read_is_no_fields() = runTest {
        val document = documentWith(DocumentType.PASSPORT, passportPage)
        store.documentFields.upsert(
            DocumentFieldsEntity(document.id.value, "passport", """{"type":"hologram"}""", 1),
        )

        assertThat(fields.get(document.id)).isNull()
    }
}
