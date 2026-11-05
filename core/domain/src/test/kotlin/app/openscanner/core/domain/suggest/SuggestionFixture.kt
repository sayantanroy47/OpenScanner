// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.suggest

import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.tag.TagRepository
import app.openscanner.core.database.IssuerValueRow
import app.openscanner.core.domain.correspondent.CorrespondentRepository
import app.openscanner.core.domain.extract.EVAL_TODAY
import app.openscanner.core.domain.extract.MetadataField
import app.openscanner.core.domain.fields.CustomFieldRepository
import app.openscanner.core.domain.learn.ClassifierRepository
import app.openscanner.core.domain.naming.DocumentNamingStage
import app.openscanner.core.domain.naming.ExtractedFieldRepository
import app.openscanner.core.domain.naming.NamingPolicy
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Ids
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.FakeSuggestStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrOutcome
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrRequest
import app.openscanner.engine.ocr.RecognizerRegistry
import app.openscanner.engine.ocr.TextRecognizer
import java.util.Locale

/**
 * Every repository of the suggestion layer, wired over the in-memory stores, with the real logic on top (test code only).
 *
 * A document is made the way the naming tests make one: its pages are given the text OCR is taken to have read, the text is recorded
 * through a scripted recogniser, and the stages then read that recorded text, so every test runs the same reading path as the app.
 */
internal class SuggestionFixture(
    private val temp: TemporaryFileStoreRule,
    /** The rules engine a test stands in for, when the test settles held rule matches. */
    private val held: HeldRuleActions? = null,
) {
    val dispatchers = TestDispatchers(eager = true)
    val store = FakeDocumentStore()
    private val documentIds = mutableListOf<DocumentId>()
    private var counter = 0

    /** Ids made by the fixture's repositories, so tests can tell them apart from the ones they expect. */
    fun nextId(): String = "id-${++counter}"

    val suggestStore = FakeSuggestStore(issuers = {
        documentIds.flatMap { id ->
            extracted.get(id).filter { it.field == MetadataField.ISSUER }.map { IssuerValueRow(id.value, it.value) }
        }
    })

    val documents = DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers, search = store.search)
    val extracted = ExtractedFieldRepository(store.extractedFields, dispatchers, now = { 1_000L })
    val suggestions = SuggestionRepository(
        suggestStore.suggestions,
        suggestStore.history,
        dispatchers,
        now = { 2_000L },
        newId = { nextId() },
    )
    val classifier = ClassifierRepository(suggestStore.classifier, dispatchers, now = { 3_000L })
    val correspondents = CorrespondentRepository(suggestStore.correspondents, dispatchers, now = { 4_000L }, newId = { nextId() })
    val fields = CustomFieldRepository(suggestStore.customFields, dispatchers, now = { 5_000L }, newId = { nextId() })
    val tags = TagRepository(tags = store.tags, dispatchers = dispatchers)
    val folders = FolderRepository(folders = store.folders, documents = store.documents, dispatchers = dispatchers)

    /** Reads recorded text only: it has no recogniser of its own, as in the naming stage's tests. */
    val ocr = OcrJob(RecognizerRegistry(emptyList()), temp.store, { OsResult.success(Unit) }, dispatchers)
    val text = DocumentText(documents, ocr)
    val actions = SuggestionActions(
        store = suggestions,
        documents = documents,
        tags = tags,
        folders = folders,
        correspondents = correspondents,
        fields = fields,
        classifier = classifier,
        extracted = extracted,
        text = text,
        held = held,
    )

    fun stage(
        sources: List<SuggestionSource>,
        letterhead: suspend (DocumentId) -> Long? = { null },
        aiAllowed: () -> Boolean = { true },
    ): SuggestionStage = SuggestionStage(
        documents = documents,
        text = text,
        extracted = extracted,
        store = suggestions,
        actions = actions,
        correspondents = correspondents,
        tags = tags,
        sources = sources,
        letterhead = letterhead,
        aiAllowed = aiAllowed,
    )

    fun naming(policy: NamingPolicy = NamingPolicy()): DocumentNamingStage = DocumentNamingStage(
        documents = documents,
        ocr = ocr,
        fields = extracted,
        policy = { policy },
        locale = { Locale.forLanguageTag("en-GB") },
        today = { EVAL_TODAY },
        suggestions = suggestions,
    )

    /** A recogniser that answers each page with the lines it was given, in the order the pages are read. */
    private class Scripted(private val pages: MutableList<List<OcrLine>>) : TextRecognizer {
        override val engine = "scripted"
        override val engineVersion = "1"
        override val isAvailable = true
        override val supportedLanguages = emptySet<String>()

        override suspend fun recognize(request: OcrRequest): OcrOutcome =
            OcrOutcome.Recognised(OcrPageResult(request.pageId, pages.removeAt(0), "en", engine, engineVersion))
    }

    /** A document with one page per list of [lines] (the text OCR is taken to have read). */
    suspend fun document(
        vararg lines: List<OcrLine>,
        title: String = "Scan 14:03",
        draft: Boolean = false,
        lockTitle: Boolean = false,
    ): DocumentId {
        val script = lines.toMutableList()
        val recording = OcrJob(RecognizerRegistry(listOf(Scripted(script))), temp.store, { OsResult.success(Unit) }, dispatchers)
        val document = documents.create(title = title, isDraft = draft, lockTitle = lockTitle)
        lines.forEach { _ ->
            val id = Ids.page()
            val original = temp.store.originalFile(document.id, id).apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf(1, 2, 3))
            }
            documents.addPage(document.id, original.absolutePath, "h", "capture", pageId = id, width = 10, height = 10)
            recording.recognize(documents.page(id)!!)
        }
        documentIds += document.id
        return document.id
    }
}
