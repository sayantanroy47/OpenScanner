// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.datastore.SettingsStoreFactory
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.domain.export.Exporter
import app.openscanner.core.domain.export.ExportArtifact
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportPage
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.domain.export.ExporterRegistry
import app.openscanner.core.domain.export.FilenameTemplate
import app.openscanner.core.domain.export.OriginalPageSource
import app.openscanner.core.domain.export.PresetRepository
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.domain.ocr.OcrRecord
import app.openscanner.core.domain.ocr.OcrSaver
import app.openscanner.core.domain.pdf.PdfPasswords
import app.openscanner.core.domain.pii.PiiKind
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Point
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.ocr.OcrDocumentCodec
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrWord
import app.openscanner.engine.ocr.RecognizerRegistry
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The share sheet's share-safe state (FR-SND-018): what is offered, what a masked copy hides, and what the export is told.
 *
 * The export is recorded rather than encoded: [RecordingExporter] keeps every spec it is asked for, so the test can read the
 * masks, the text-layer switch and the file name the sheet built. The page source is the real originals.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
class ShareViewModelPiiTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val store = FakeDocumentStore()
    private val dispatchers = TestDispatchers(eager = true)
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers)
    }
    private val exporter = RecordingExporter()
    private val protector by lazy { FakeSendSource(temp.cacheDir) }

    @Before
    fun main() {
        // The sheet debounces its build by real time (ShareViewModel.ESTIMATE_DEBOUNCE_MS). A test dispatcher's clock only moves
        // when a test advances it, and these tests wait under runBlocking, so the build would never run. Unconfined runs the
        // coroutines eagerly and lets the debounce use the real clock.
        Dispatchers.setMain(Dispatchers.Unconfined)
    }

    @After
    fun resetMain() {
        Dispatchers.resetMain()
    }

    @Test
    fun a_document_with_a_card_and_an_iban_offers_a_masked_copy_before_the_share_button() = runBlocking {
        val documentId = documentWithText(listOf("Card 4111 1111 1111 1111", "IBAN GB82 WEST 1234 5698 7654 32"))
        val viewModel = viewModelFor(documentId)

        val offered = withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.shareSafeOffered } }

        assertThat(offered.piiFindings.map { it.kind }).containsExactly(PiiKind.CARD_NUMBER, PiiKind.IBAN).inOrder()
        assertThat(offered.maskedIds).isEqualTo(offered.piiFindings.map { it.id }.toSet())
        assertThat(offered.maskedCopy).isFalse()
    }

    @Test
    fun a_share_waits_for_the_answer_to_the_offer_before_the_share_button_is_enabled() = runBlocking {
        // A10a-012: with something found, Share and Save stay off until "Use masked" or "Use original" is tapped.
        val documentId = documentWithText(listOf("Card 4111 1111 1111 1111"))
        val viewModel = viewModelFor(documentId)

        val offered = withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.shareSafeOffered } }
        assertThat(offered.canExport).isFalse()

        viewModel.onAction(ShareAction.UseOriginal)
        val answered = withTimeout(TIMEOUT_MS) { viewModel.uiState.first { !it.shareSafeOffered && it.artifact != null } }
        assertThat(answered.canExport).isTrue()
    }

    @Test
    fun a_document_with_no_personal_numbers_offers_nothing() = runBlocking {
        val documentId = documentWithText(listOf("Invoice 2024 0012 3456", "Total 1,250.00 EUR"))
        val viewModel = viewModelFor(documentId)

        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.artifact != null } }

        assertThat(viewModel.uiState.value.piiFindings).isEmpty()
        assertThat(viewModel.uiState.value.shareSafeOffered).isFalse()
    }

    @Test
    fun a_share_is_ready_only_once_the_check_has_read_the_pages() = runBlocking {
        val documentId = documentWithText(listOf("Invoice 2024 0012 3456", "Total 1,250.00 EUR"))
        val viewModel = viewModelFor(documentId)

        // The quick share and the share button wait for the check (A10a-001): a share is not ready until the pages have been read.
        val ready = withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.piiChecked && it.artifact != null } }

        assertThat(ready.canExport).isTrue()
        assertThat(ready.shareSafeOffered).isFalse()
    }

    @Test
    fun a_document_that_has_gone_stops_estimating_instead_of_spinning() = runBlocking {
        // The document was deleted while the sheet is open: there is no file to build, so the sheet says nothing is being estimated.
        val viewModel = viewModelFor(DocumentId("document-that-is-gone"))

        val settled = withTimeout(TIMEOUT_MS) { viewModel.uiState.first { !it.loading && !it.estimating } }

        assertThat(settled.artifact).isNull()
    }

    @Test
    fun a_masked_copy_hides_every_offered_item_and_is_built_without_its_text_layer_under_a_masked_name() = runBlocking {
        val documentId = documentWithText(listOf("Card 4111 1111 1111 1111", "IBAN GB82 WEST 1234 5698 7654 32"))
        val viewModel = viewModelFor(documentId)
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.shareSafeOffered } }

        viewModel.onAction(ShareAction.UseMaskedCopy)
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.maskedCopy && it.artifact != null } }

        val spec = exporter.specs.last()
        assertThat(spec.masks).hasSize(1)
        assertThat(spec.masks.single().pageIndex).isEqualTo(0)
        // One region per offered item, so both the card and the IBAN are blacked out.
        assertThat(spec.masks.single().regions).hasSize(2)
        assertThat(spec.includeTextLayer).isFalse()
        assertThat(spec.filename).endsWith("(masked)")
        assertThat(viewModel.uiState.value.artifact!!.displayName).contains("(masked)")
        assertThat(viewModel.uiState.value.shareSafeOffered).isFalse()
    }

    @Test
    fun sharing_as_it_is_builds_the_original_with_no_masks() = runBlocking {
        val documentId = documentWithText(listOf("Card 4111 1111 1111 1111"))
        val viewModel = viewModelFor(documentId)
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.shareSafeOffered } }

        viewModel.onAction(ShareAction.UseMaskedCopy)
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.maskedCopy && it.artifact != null } }
        viewModel.onAction(ShareAction.UseOriginal)
        // The unmasked export was built before the offer, so it is served from the cache: the name it carries is the proof.
        val original = withTimeout(TIMEOUT_MS) { viewModel.uiState.first { !it.maskedCopy && it.artifact != null } }

        assertThat(original.masking).isFalse()
        assertThat(original.artifact!!.displayName).doesNotContain("(masked)")
        assertThat(exporter.specs.filter { it.masks.isNotEmpty() }).hasSize(1)
    }

    @Test
    fun a_masked_copy_with_every_item_unticked_is_not_built() = runBlocking {
        val documentId = documentWithText(listOf("Card 4111 1111 1111 1111"))
        val viewModel = viewModelFor(documentId)
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.shareSafeOffered } }

        viewModel.onAction(ShareAction.UseMaskedCopy)
        viewModel.uiState.value.piiFindings.forEach { viewModel.onAction(ShareAction.ToggleFinding(it.id)) }
        val blocked = withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.messageKey == "share_safe_none_selected" } }

        assertThat(blocked.artifact).isNull()
        assertThat(exporter.specs.none { it.masks.isEmpty() && it.filename?.endsWith("(masked)") == true }).isTrue()
    }

    @Test
    fun ticking_an_item_back_in_brings_its_region_into_the_masked_copy() = runBlocking {
        val documentId = documentWithText(listOf("Card 4111 1111 1111 1111", "IBAN GB82 WEST 1234 5698 7654 32"))
        val viewModel = viewModelFor(documentId)
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.shareSafeOffered } }
        val card = viewModel.uiState.value.piiFindings.first { it.kind == PiiKind.CARD_NUMBER }

        viewModel.onAction(ShareAction.UseMaskedCopy)
        viewModel.onAction(ShareAction.ToggleFinding(card.id))
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.maskedCopy && it.artifact != null && it.maskPlan.isNotEmpty() } }
        assertThat(viewModel.uiState.value.maskPlan.single().regions).hasSize(1)

        viewModel.onAction(ShareAction.ToggleFinding(card.id))
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.maskPlan.single().regions.size == 2 } }
        assertThat(viewModel.uiState.value.maskedIds).contains(card.id)
    }

    @Test
    fun choosing_a_text_format_returns_the_sheet_to_the_original() = runBlocking {
        val documentId = documentWithText(listOf("Card 4111 1111 1111 1111"))
        val viewModel = viewModelFor(documentId)
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.shareSafeOffered } }

        viewModel.onAction(ShareAction.UseMaskedCopy)
        assertThat(viewModel.uiState.value.format).isEqualTo(ExportFormat.PDF)
        viewModel.onAction(ShareAction.SetFormat(ExportFormat.TXT))

        assertThat(viewModel.uiState.value.maskedCopy).isFalse()
        assertThat(viewModel.uiState.value.format).isEqualTo(ExportFormat.TXT)
    }

    @Test
    fun a_text_format_after_a_masked_copy_asks_again_so_the_numbers_do_not_go_out_unasked() = runBlocking {
        // The masked copy was the answer. Text cannot be masked, so without a new answer a saved place would take the original at a tap.
        val documentId = documentWithText(listOf("Card 4111 1111 1111 1111"))
        val viewModel = viewModelFor(documentId)
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.shareSafeOffered } }

        viewModel.onAction(ShareAction.UseMaskedCopy)
        viewModel.onAction(ShareAction.SetFormat(ExportFormat.TXT))

        assertThat(viewModel.uiState.value.shareSafeOffered).isTrue()
        assertThat(viewModel.uiState.value.placeCanSend).isFalse()
        assertThat(viewModel.uiState.value.canExport).isFalse()

        // Back to a format a picture can carry: the offer stays open until it is answered, and the answer may be the masked copy again.
        viewModel.onAction(ShareAction.SetFormat(ExportFormat.PDF))
        assertThat(viewModel.uiState.value.shareSafeOffered).isTrue()
        viewModel.onAction(ShareAction.UseMaskedCopy)
        assertThat(viewModel.uiState.value.shareSafeOffered).isFalse()
        assertThat(viewModel.uiState.value.maskedCopy).isTrue()
    }

    @Test
    fun a_masked_copy_can_be_saved_from_the_sheet_once_it_is_built() = runBlocking {
        // Save to phone with a masked copy saves the sheet's own file (DT6-A6): the sheet may export, though the queue may not send.
        val documentId = documentWithText(listOf("Card 4111 1111 1111 1111"))
        val viewModel = viewModelFor(documentId)
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.shareSafeOffered } }

        viewModel.onAction(ShareAction.UseMaskedCopy)
        val built = withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.maskedCopy && it.artifact != null && !it.estimating } }

        assertThat(built.placeCanSend).isFalse()
        assertThat(built.canExport).isTrue()
        assertThat(requireNotNull(viewModel.buildNow()).displayName).contains("(masked)")
    }

    @Test
    fun turning_the_check_off_clears_the_offer_and_keeps_the_choice() = runBlocking {
        val documentId = documentWithText(listOf("Card 4111 1111 1111 1111"))
        val settings = settingsStore(SendToSettings())
        val viewModel = viewModelFor(documentId, settings)
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.shareSafeOffered } }

        viewModel.onAction(ShareAction.SetShareSafeCheck(false))
        val off = withTimeout(TIMEOUT_MS) { viewModel.uiState.first { !it.shareSafeCheck && !it.shareSafeOffered } }

        assertThat(off.piiFindings).isEmpty()
        assertThat(off.maskedCopy).isFalse()
        // The write is asynchronous, so the test waits for the store to report it rather than reading the file at once.
        assertThat(withTimeout(TIMEOUT_MS) { settings.flow.first { !it.shareSafeCheck } }.shareSafeCheck).isFalse()
    }

    @Test
    fun a_check_that_was_turned_off_before_the_sheet_opened_finds_nothing() = runBlocking {
        val documentId = documentWithText(listOf("Card 4111 1111 1111 1111"))
        val viewModel = viewModelFor(documentId, settingsStore(SendToSettings(shareSafeCheck = false)))

        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.artifact != null } }

        assertThat(viewModel.uiState.value.shareSafeCheck).isFalse()
        assertThat(viewModel.uiState.value.piiFindings).isEmpty()
        assertThat(viewModel.uiState.value.shareSafeOffered).isFalse()
    }

    @Test
    fun the_offer_is_not_shown_again_once_the_person_has_answered_it() = runBlocking {
        val documentId = documentWithText(listOf("Card 4111 1111 1111 1111"))
        val viewModel = viewModelFor(documentId)
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.shareSafeOffered } }

        viewModel.onAction(ShareAction.UseOriginal)

        assertThat(viewModel.uiState.value.shareSafeOffered).isFalse()
        assertThat(viewModel.uiState.value.piiFindings).hasSize(1)
    }

    @Test
    fun a_one_off_password_holds_the_share_until_it_matches_and_then_shares_the_protected_copy() = runBlocking {
        // A10b-103: PDF only, never saved, and never a fallback to the open file.
        val documentId = documentWithText(listOf("Invoice 2024"))
        val viewModel = viewModelFor(documentId)
        val open = withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.artifact != null && it.piiChecked } }.artifact!!

        viewModel.onAction(ShareAction.SetProtect(true))
        assertThat(viewModel.uiState.value.canExport).isFalse()
        assertThat(viewModel.buildNow()).isNull()

        viewModel.onAction(ShareAction.SetOneOffPassword("harbour lamp 7"))
        viewModel.onAction(ShareAction.SetOneOffConfirm("harbour lamp"))
        assertThat(viewModel.uiState.value.passwordProblem).isEqualTo(PdfPasswords.REASON_MISMATCH)
        assertThat(viewModel.uiState.value.canExport).isFalse()

        viewModel.onAction(ShareAction.SetOneOffConfirm("harbour lamp 7"))
        assertThat(viewModel.uiState.value.canExport).isTrue()
        val shared = requireNotNull(viewModel.buildNow())

        assertThat(shared.path).isNotEqualTo(open.path)
        assertThat(shared.path).endsWith(".protected.pdf")
        assertThat(protector.protections).containsExactly("harbour lamp 7")

        // Turning it off forgets the password, and the open file is shared again.
        viewModel.onAction(ShareAction.SetProtect(false))
        assertThat(viewModel.uiState.value.oneOffPassword).isEmpty()
        assertThat(viewModel.buildNow()?.path).isEqualTo(open.path)
    }

    @Test
    fun a_password_that_cannot_be_applied_shares_nothing_and_says_so() = runBlocking {
        val documentId = documentWithText(listOf("Invoice 2024"))
        val viewModel = viewModelFor(documentId)
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.artifact != null && it.piiChecked } }
        protector.protectFails = true

        viewModel.onAction(ShareAction.SetProtect(true))
        viewModel.onAction(ShareAction.SetOneOffPassword("harbour lamp 7"))
        viewModel.onAction(ShareAction.SetOneOffConfirm("harbour lamp 7"))

        assertThat(viewModel.buildNow()).isNull()
        assertThat(viewModel.uiState.value.messageKey).isEqualTo(ShareViewModel.MESSAGE_PROTECT_FAILED)
    }

    @Test
    fun the_offer_lists_each_finding_by_its_last_digits_and_page_and_never_the_whole_number() = runBlocking {
        // The offer must name what it found, so the person can decide, without the number itself reaching the sheet.
        val documentId = documentWithText(listOf("Card 4111 1111 1111 1111"))
        val viewModel = viewModelFor(documentId)

        val offered = withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.shareSafeOffered } }

        val finding = offered.piiFindings.single()
        assertThat(finding.kind).isEqualTo(PiiKind.CARD_NUMBER)
        assertThat(finding.last4).isEqualTo("1111")
        assertThat(finding.pageIndex).isEqualTo(0)
    }

    @Test
    fun a_saved_place_is_not_sent_while_the_offer_is_open_and_is_sent_once_it_is_answered_as_it_is() = runBlocking {
        // The queue sends a saved place's pages as they are, so a tap on a place must not send while the choice is open. The tap opens the
        // place instead, and the place's own step carries "Share as it is". Once that is answered the place may take the pages.
        val documentId = documentWithText(listOf("Card 4111 1111 1111 1111"))
        val viewModel = viewModelFor(documentId)
        val offered = withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.shareSafeOffered } }
        assertThat(offered.placeCanSend).isFalse()

        viewModel.onAction(ShareAction.UseOriginal)
        val answered = withTimeout(TIMEOUT_MS) { viewModel.uiState.first { !it.shareSafeOffered && it.piiChecked } }

        assertThat(answered.placeCanSend).isTrue()
    }

    @Test
    fun a_saved_place_is_not_sent_while_a_masked_copy_is_chosen_because_a_place_cannot_carry_the_masks() = runBlocking {
        val documentId = documentWithText(listOf("Card 4111 1111 1111 1111"))
        val viewModel = viewModelFor(documentId)
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.shareSafeOffered } }

        viewModel.onAction(ShareAction.UseMaskedCopy)
        assertThat(viewModel.uiState.value.placeCanSend).isFalse()

        viewModel.onAction(ShareAction.UseOriginal)
        assertThat(viewModel.uiState.value.placeCanSend).isTrue()
    }

    @Test
    fun a_hand_off_or_recent_app_builds_nothing_while_the_offer_is_open_and_says_why() = runBlocking {
        // The email and recent-app rows reach buildNow without the sheet's own button. With the offer open they get no file, and the sheet
        // says what to do. Answered, the same route builds the file.
        val documentId = documentWithText(listOf("Card 4111 1111 1111 1111"))
        val viewModel = viewModelFor(documentId)
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.shareSafeOffered } }

        assertThat(viewModel.buildNow()).isNull()
        assertThat(viewModel.uiState.value.messageKey).isEqualTo(ShareViewModel.MESSAGE_CHOOSE_FIRST)

        viewModel.onAction(ShareAction.UseOriginal)
        assertThat(viewModel.uiState.value.messageKey).isNull()
        assertThat(viewModel.buildNow()).isNotNull()
    }

    @Test
    fun a_hand_off_after_a_masked_copy_is_chosen_carries_the_masked_copy() = runBlocking {
        val documentId = documentWithText(listOf("Card 4111 1111 1111 1111", "IBAN GB82 WEST 1234 5698 7654 32"))
        val viewModel = viewModelFor(documentId)
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.shareSafeOffered } }

        viewModel.onAction(ShareAction.UseMaskedCopy)
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.maskedCopy && it.artifact != null && !it.estimating } }

        val handed = requireNotNull(viewModel.buildNow())
        assertThat(handed.displayName).contains("(masked)")
    }

    @Test
    fun a_share_with_an_empty_password_says_what_is_missing_rather_than_doing_nothing() = runBlocking {
        val documentId = documentWithText(listOf("Invoice 2024"))
        val viewModel = viewModelFor(documentId)
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.artifact != null && it.piiChecked } }

        viewModel.onAction(ShareAction.SetProtect(true))

        assertThat(viewModel.uiState.value.placeCanSend).isFalse()
        assertThat(viewModel.buildNow()).isNull()
        assertThat(viewModel.uiState.value.messageKey).isEqualTo(PdfPasswords.REASON_EMPTY)
    }

    /** A document of one page whose recorded text is [lines], plus a second page with nothing recorded. */
    private suspend fun documentWithText(lines: List<String>): DocumentId {
        val document = repository.create(title = "Card and IBAN")
        val first = addPage(document, index = 0)
        addPage(document, index = 1)
        temp.store.ocrFile(document.id, first).apply { parentFile?.mkdirs() }
            .writeText(OcrDocumentCodec.encode(recognised(lines)))
        return document.id
    }

    private suspend fun addPage(document: Document, index: Int): app.openscanner.core.model.PageId {
        val id = app.openscanner.core.model.Ids.page()
        val file = temp.store.originalFile(document.id, id).apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(index.toByte(), 1, 2))
        }
        repository.addPage(document.id, file.absolutePath, "h$index", "capture", pageId = id, width = 10, height = 10)
        return id
    }

    private suspend fun settingsStore(initial: SendToSettings) =
        SettingsStoreFactory(
            context = ApplicationProvider.getApplicationContext<Application>(),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        ).create("sendto-${System.nanoTime()}", SendToSettings.serializer(), SendToSettings.Default).also {
            it.set(initial)
        }

    private suspend fun viewModelFor(
        documentId: DocumentId,
        settings: app.openscanner.core.datastore.TypedSettingsStore<SendToSettings>? = null,
    ): ShareViewModel {
        val ocr = OcrJob(
            recognizers = RecognizerRegistry(emptyList()),
            fileStore = temp.store,
            save = object : OcrSaver {
                override suspend fun save(record: OcrRecord): OsResult<Unit> = OsResult.success(Unit)
            },
            dispatchers = dispatchers,
        )
        val exportDocument = ExportDocument(
            exporters = ExporterRegistry(listOf(exporter)),
            fileStore = temp.store,
            pageSource = OriginalPageSource(temp.store, { document -> repository.pages(document.id) }, dispatchers),
            dispatchers = dispatchers,
        )
        return ShareViewModel(
            documentId = documentId,
            moreDocumentIds = emptyList(),
            pageId = null,
            repository = repository,
            exportDocument = exportDocument,
            defaultTemplate = "{title}",
            presetRepository = PresetRepository(store.exportPresets, dispatchers),
            sendTo = settings ?: settingsStore(SendToSettings()),
            ocr = ocr,
            protector = protector,
        ).also { it.onAction(ShareAction.SetMaskedSuffix(" (masked)")) }
    }

    /** One page's recognised text, one line of words per entry, each word boxed where a recogniser would put it. */
    private fun recognised(lines: List<String>): OcrPageResult = OcrPageResult(
        pageId = "recognised",
        lines = lines.mapIndexed { row, text ->
            OcrLine(
                words = text.split(' ').filter { it.isNotEmpty() }.mapIndexed { column, word ->
                    val left = 0.1f + column * 0.08f
                    val top = 0.2f + row * 0.05f
                    OcrWord(
                        text = word,
                        corners = listOf(
                            Point(left, top),
                            Point(left + 0.07f, top),
                            Point(left + 0.07f, top + 0.03f),
                            Point(left, top + 0.03f),
                        ),
                        confidence = 0.95f,
                        lineIndex = row,
                    )
                },
            )
        },
        languageTag = "en",
        engine = "test",
        engineVersion = "1",
    )

    /** Keeps every spec it is asked to write, and writes a small placeholder file where the sheet expects one. */
    private class RecordingExporter : Exporter {
        override val format: ExportFormat = ExportFormat.PDF
        val specs = CopyOnWriteArrayList<ExportSpec>()

        override suspend fun export(
            document: Document,
            pages: List<ExportPage>,
            spec: ExportSpec,
            destination: String,
        ): ExportArtifact {
            specs += spec
            val file = File(destination).apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf(1))
            }
            // Named as the real PDF exporter names it: from the spec's filename, so a masked copy's "(masked)" reaches the sheet.
            return ExportArtifact(
                path = file.absolutePath,
                format = spec.format,
                mimeType = spec.format.mimeType,
                sizeBytes = 1L,
                displayName = FilenameTemplate.withExtension(spec.filename ?: "share", spec.format),
            )
        }
    }

    @Test
    fun a_size_ceiling_still_shows_preset_estimates_scaled_from_the_spec_the_file_was_built_at() = runBlocking {
        val documentId = documentWithText(listOf("Invoice 2024 0012 3456", "Total 1,250.00 EUR"))
        val viewModel = viewModelFor(documentId)
        // The presets arrive after the first build may have run, and the estimates are made from the presets present at build time.
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.presets.isNotEmpty() } }
        viewModel.onAction(ShareAction.Rebuild)
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.artifact != null && !it.estimating } }
        assertThat(viewModel.uiState.value.presetEstimates).isNotEmpty()

        // Under a ceiling the export is built at the spec that fits, and the artifact carries that spec, so the estimates are still made.
        viewModel.onAction(ShareAction.SetSizeTarget(ONE_MEGABYTE))
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.artifact != null && !it.estimating } }
        assertThat(viewModel.uiState.value.artifact?.effectiveSpec).isNotNull()
        assertThat(viewModel.uiState.value.presetEstimates).isNotEmpty()

        viewModel.onAction(ShareAction.SetSizeTarget(null))
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.artifact != null && !it.estimating } }
        assertThat(viewModel.uiState.value.presetEstimates).isNotEmpty()
    }

    @Test
    fun a_share_marks_the_sheet_busy_until_it_is_handed_off_or_cleared() = runBlocking {
        val documentId = documentWithText(listOf("Invoice 2024 0012 3456"))
        val viewModel = viewModelFor(documentId)
        withTimeout(TIMEOUT_MS) { viewModel.uiState.first { it.artifact != null && !it.estimating } }

        viewModel.onAction(ShareAction.MarkBusy)
        assertThat(viewModel.uiState.value.busy).isTrue()
        assertThat(viewModel.uiState.value.canExport).isFalse()

        viewModel.onAction(ShareAction.HandedOff)
        assertThat(viewModel.uiState.value.busy).isFalse()

        viewModel.onAction(ShareAction.MarkBusy)
        viewModel.onAction(ShareAction.ClearBusy)
        assertThat(viewModel.uiState.value.busy).isFalse()
    }

    private companion object {
        const val ONE_MEGABYTE = 1024L * 1024L
        const val TIMEOUT_MS = 10_000L
    }
}
