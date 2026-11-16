// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl



import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.engine.pdf.PdfContentEdit
import app.openscanner.engine.pdf.PdfContentResult
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfReadResult
import app.openscanner.engine.pdf.PdfRgb
import app.openscanner.engine.pdf.annot.PdfImage
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import app.openscanner.core.domain.pdf.ContentEditOutcome
import app.openscanner.core.domain.pdf.PdfToolActions
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.time.Instant

/**
 * The content editor's ViewModel (phase 5.5, FR-PDF-012): the page it shows, the taps that choose a line, a picture or a place, the
 * changes it queues, and the save and undo that go through the tools. The engine, the tools and the library are fakes; nothing is
 * written. Written, not run.
 */
class ContentEditViewModelTest {
    private val id = DocumentId("doc")
    private lateinit var library: FakeViewerLibrary
    private lateinit var tools: FakeContentTools
    private lateinit var engine: FakeContentEngine

    private val font = byteArrayOf(9, 8, 7)
    private val sample = PdfImage(jpeg = byteArrayOf(1, 2, 3), aspect = 2f)

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        library = FakeViewerLibrary(file = File("doc.pdf"), titles = mapOf(id to "Contract"))
        tools = FakeContentTools().apply {
            linesByPage[0] = listOf(line("Hello", top = 20f), line("World", top = 40f), line("Empty", top = 50f, left = 10f, right = 10f))
        }
        engine = FakeContentEngine(pageCount = 2)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private val recovery = FileAnnotationRecovery(kotlin.io.path.createTempDirectory("recovery").toFile())

    private fun model() = ContentEditViewModel(id, library, tools, engine, recovery)

    @Test
    fun `a_queued_text_edit_comes_back_when_the_editor_opens_again_after_the_process_was_killed`() {
        val first = model()
        first.onAction(ContentEditAction.Tap(20f, 30f))
        first.onAction(ContentEditAction.SetDraftText("Hi there"))
        first.onAction(ContentEditAction.QueueText)

        val second = model()

        assertThat(second.state.value.queued).hasSize(1)
        assertThat((second.state.value.queued.single() as PendingEdit.AddText).text).isEqualTo("Hi there")
        assertThat(second.state.value.restoredNotKept).isEqualTo(0)
    }

    @Test
    fun `a_picture_queued_when_the_editor_closed_is_not_put_back_and_the_person_is_told`() {
        val first = model()
        first.onAction(ContentEditAction.SetMode(ContentEditMode.ADD_IMAGE))
        first.onAction(ContentEditAction.Tap(20f, 30f))
        first.onAction(ContentEditAction.PickImage(sample))

        val second = model()
        assertThat(second.state.value.queued).isEmpty()
        assertThat(second.state.value.restoredNotKept).isEqualTo(1)

        second.onAction(ContentEditAction.DismissMessage)
        assertThat(second.state.value.restoredNotKept).isEqualTo(0)
    }

    /** A model open on page 0 with the given pictures, ready to be tapped. */
    private fun readyModel(vararg pictures: app.openscanner.engine.pdf.PdfImageInfo): ContentEditViewModel {
        tools.imagesAnswer = PdfReadResult.Read(pictures.toList())
        return model()
    }

    // ------------------------------------------------------------------ opening

    @Test
    fun `opening shows the first page with its title, its lines and its own pictures`() {
        tools.imagesAnswer = PdfReadResult.Read(listOf(picture(0, "A"), picture(1, "B")))

        val model = model()
        val s = model.state.value

        assertThat(s.status).isEqualTo(ContentEditStatus.READY)
        assertThat(s.title).isEqualTo("Contract")
        assertThat(s.pageCount).isEqualTo(2)
        assertThat(s.pageIndex).isEqualTo(0)
        assertThat(s.lines.map { it.text }).containsExactly("Hello", "World", "Empty").inOrder()
        assertThat(s.images.map { it.resourceName }).containsExactly("A")
    }

    @Test
    fun `the page is drawn at the page scale and its size is kept in points`() {
        val s = model().state.value

        assertThat(s.pageWidthPt).isEqualTo(200f)
        assertThat(s.pageHeightPt).isEqualTo(300f)
        assertThat(s.page!!.width).isEqualTo(400)
        assertThat(s.page!!.height).isEqualTo(600)
    }

    @Test
    fun `an encrypted file asks for its password and is not opened`() {
        tools.inspectAnswer = PdfOpenResult.PasswordRequired

        val model = model()

        assertThat(model.state.value.status).isEqualTo(ContentEditStatus.PASSWORD_REQUIRED)
        assertThat(engine.openedWith).isEmpty()
    }

    @Test
    fun `a wrong password is reported`() {
        tools.inspectAnswer = PdfOpenResult.WrongPassword

        assertThat(model().state.value.status).isEqualTo(ContentEditStatus.WRONG_PASSWORD)
    }

    @Test
    fun `unlocking opens the file with the password that was typed`() {
        tools.inspectAnswer = PdfOpenResult.PasswordRequired
        val model = model()

        tools.inspectAnswer = PdfOpenResult.Opened(pdfInfo(pages = 2))
        model.onAction(ContentEditAction.Unlock("open-sesame"))

        assertThat(model.state.value.status).isEqualTo(ContentEditStatus.READY)
        assertThat(engine.openedWith).containsExactly("open-sesame")
    }

    @Test
    fun `a file the tools cannot read fails with their reason`() {
        tools.inspectAnswer = PdfOpenResult.Unreadable("pdf_unreadable")

        val model = model()

        assertThat(model.state.value.status).isEqualTo(ContentEditStatus.FAILED)
        assertThat(model.state.value.errorKey).isEqualTo("pdf_unreadable")
    }

    @Test
    fun `a file the engine cannot open fails as unreadable`() {
        engine.failure = PdfOpenFailure.WRONG_PASSWORD

        val model = model()

        assertThat(model.state.value.status).isEqualTo(ContentEditStatus.FAILED)
        assertThat(model.state.value.errorKey).isEqualTo("pdf_unreadable")
    }

    @Test
    fun `a document with no PDF file fails as missing`() {
        library.file = null

        val model = model()

        assertThat(model.state.value.status).isEqualTo(ContentEditStatus.FAILED)
        assertThat(model.state.value.errorKey).isEqualTo("pdf_missing")
    }

    @Test
    fun `a scan with no PDF copy is told it needs the copy, not that its file is missing`() {
        library = UncopiedScan()

        val model = model()

        assertThat(model.state.value.status).isEqualTo(ContentEditStatus.FAILED)
        assertThat(model.state.value.errorKey).isEqualTo("pdf_needs_copy")
    }

    @Test
    fun `a file whose pictures cannot be read still opens for its text`() {
        tools.imagesAnswer = PdfReadResult.Unreadable("pdf_unreadable")

        val model = model()

        assertThat(model.state.value.status).isEqualTo(ContentEditStatus.READY)
        assertThat(model.state.value.images).isEmpty()
        assertThat(model.state.value.lines).hasSize(3)
    }

    @Test
    fun `showing another page lists its own lines and pictures`() {
        tools.linesByPage[1] = listOf(line("Second", top = 30f))
        tools.imagesAnswer = PdfReadResult.Read(listOf(picture(1, "B")))
        val model = model()

        model.onAction(ContentEditAction.ShowPage(1))

        assertThat(model.state.value.pageIndex).isEqualTo(1)
        assertThat(model.state.value.lines.map { it.text }).containsExactly("Second")
        assertThat(model.state.value.images.map { it.resourceName }).containsExactly("B")
    }

    @Test
    fun `showing a page that does not exist changes nothing`() {
        val model = model()

        model.onAction(ContentEditAction.ShowPage(5))
        model.onAction(ContentEditAction.ShowPage(-1))

        assertThat(model.state.value.pageIndex).isEqualTo(0)
    }

    @Test
    fun `the page switcher is free again once a page has been read, even when the page does not exist`() {
        val model = model()

        model.onAction(ContentEditAction.ShowPage(1))
        assertThat(model.state.value.pageIndex).isEqualTo(1)
        assertThat(model.state.value.pageLoading).isFalse()

        model.onAction(ContentEditAction.ShowPage(5))
        assertThat(model.state.value.pageLoading).isFalse()
    }

    @Test
    fun `a page that cannot be drawn says so, and its lines can still be edited`() {
        engine.drawable = false
        val model = model()

        assertThat(model.state.value.page).isNull()
        assertThat(model.state.value.errorKey).isEqualTo(PdfToolActions.REASON_UNREADABLE)
        assertThat(model.state.value.lines.map { it.text }).containsExactly("Hello", "World", "Empty").inOrder()
    }

    // ------------------------------------------------------------------ taps and modes

    @Test
    fun `a tap in edit-text mode selects the line under it and fills the draft with its text`() {
        val model = model()
        model.onAction(ContentEditAction.SetMode(ContentEditMode.EDIT_TEXT))

        model.onAction(ContentEditAction.Tap(30f, 25f))

        assertThat(model.state.value.selectedLine).isEqualTo(0)
        assertThat(model.state.value.draftText).isEqualTo("Hello")
    }

    @Test
    fun `a tap between lines clears the selection`() {
        val model = model()
        model.onAction(ContentEditAction.SetMode(ContentEditMode.EDIT_TEXT))
        model.onAction(ContentEditAction.Tap(30f, 25f))

        model.onAction(ContentEditAction.Tap(300f, 280f))

        assertThat(model.state.value.selectedLine).isNull()
        assertThat(model.state.value.draftText).isEmpty()
    }

    @Test
    fun `a tap in replace-picture mode selects the picture under it`() {
        val model = readyModel(picture(0, "A"))
        model.onAction(ContentEditAction.SetMode(ContentEditMode.REPLACE_IMAGE))

        model.onAction(ContentEditAction.Tap(60f, 110f))

        assertThat(model.state.value.selectedImage).isEqualTo("A")
    }

    @Test
    fun `a tap off every picture clears the picture selection`() {
        val model = readyModel(picture(0, "A"))
        model.onAction(ContentEditAction.SetMode(ContentEditMode.REPLACE_IMAGE))
        model.onAction(ContentEditAction.Tap(60f, 110f))

        model.onAction(ContentEditAction.Tap(5f, 5f))

        assertThat(model.state.value.selectedImage).isNull()
    }

    @Test
    fun `a tap in add-text mode marks where the text goes and does not select a line`() {
        val model = model()

        model.onAction(ContentEditAction.Tap(12f, 34f))

        assertThat(model.state.value.placeX).isEqualTo(12f)
        assertThat(model.state.value.placeY).isEqualTo(34f)
        assertThat(model.state.value.selectedLine).isNull()
    }

    @Test
    fun `changing the mode clears the place and the selection`() {
        val model = model()
        model.onAction(ContentEditAction.Tap(12f, 34f))
        model.onAction(ContentEditAction.SetDraftText("typed"))

        model.onAction(ContentEditAction.SetMode(ContentEditMode.EDIT_TEXT))

        assertThat(model.state.value.placeX).isNull()
        assertThat(model.state.value.placeY).isNull()
        assertThat(model.state.value.draftText).isEmpty()
    }

    @Test
    fun `the text size is kept inside the range the writer draws`() {
        val model = model()

        model.onAction(ContentEditAction.SetDraftSize(1_000f))
        assertThat(model.state.value.draftSizePt).isEqualTo(ContentEditViewModel.MAX_TEXT_PT)

        model.onAction(ContentEditAction.SetDraftSize(-3f))
        assertThat(model.state.value.draftSizePt).isEqualTo(ContentEditViewModel.MIN_TEXT_PT)
    }

    // ------------------------------------------------------------------ queueing text

    @Test
    fun `new text without a place is refused and nothing is queued`() {
        val model = model()
        model.onAction(ContentEditAction.SetDraftText("Note"))

        model.onAction(ContentEditAction.QueueText)

        assertThat(model.state.value.queued).isEmpty()
        assertThat(model.state.value.errorKey).isEqualTo(ContentEditViewModel.REASON_NO_POINT)
    }

    @Test
    fun `blank text is refused`() {
        val model = model()
        model.onAction(ContentEditAction.Tap(12f, 34f))
        model.onAction(ContentEditAction.SetDraftText("   "))

        model.onAction(ContentEditAction.QueueText)

        assertThat(model.state.value.queued).isEmpty()
        assertThat(model.state.value.errorKey).isEqualTo(ContentEditViewModel.REASON_EMPTY_TEXT)
    }

    @Test
    fun `new text at the tapped place is queued with its size and the draft is cleared`() {
        val model = model()
        model.onAction(ContentEditAction.Tap(12f, 34f))
        model.onAction(ContentEditAction.SetDraftSize(18f))
        model.onAction(ContentEditAction.SetDraftText("  Note  "))

        model.onAction(ContentEditAction.QueueText)

        val queued = model.state.value.queued.single() as PendingEdit.AddText
        assertThat(queued.text).isEqualTo("Note")
        assertThat(queued.sizePt).isEqualTo(18f)
        assertThat(queued.x).isEqualTo(12f)
        assertThat(queued.y).isEqualTo(34f)
        assertThat(model.state.value.draftText).isEmpty()
        assertThat(model.state.value.placeX).isNull()
    }

    @Test
    fun `typed text at a chosen place is an unsaved change, and Save saves it without Add to changes`() {
        // DT5-A5-03: the person tapped the page and typed; Save stayed off, and leaving dropped the text without a word.
        val model = model()
        model.onAction(ContentEditAction.Tap(12f, 34f))
        assertThat(model.state.value.hasDraft).isFalse()
        model.onAction(ContentEditAction.SetDraftText("Signed"))

        assertThat(model.state.value.hasDraft).isTrue()
        assertThat(model.state.value.unsavedCount).isEqualTo(1)

        model.onAction(ContentEditAction.Save(font))

        val (_, edits) = tools.contentCalls.single()
        val added = edits.single() as PdfContentEdit.AddText
        assertThat(added.text).isEqualTo("Signed")
        assertThat(added.x).isEqualTo(12f)
        assertThat(added.y).isEqualTo(34f)
        assertThat(model.state.value.hasDraft).isFalse()
    }

    @Test
    fun `typed text with no place is not a change`() {
        val model = model()
        model.onAction(ContentEditAction.SetDraftText("Signed"))

        assertThat(model.state.value.hasDraft).isFalse()
        assertThat(model.state.value.unsavedCount).isEqualTo(0)
    }

    @Test
    fun `a selected line is a change only once its text was changed, and Save takes the change`() {
        val model = model()
        model.onAction(ContentEditAction.SetMode(ContentEditMode.EDIT_TEXT))
        model.onAction(ContentEditAction.Tap(30f, 25f))
        assertThat(model.state.value.hasDraft).isFalse()

        model.onAction(ContentEditAction.SetDraftText("Hi"))
        assertThat(model.state.value.hasDraft).isTrue()

        model.onAction(ContentEditAction.Save(font))

        val (_, edits) = tools.contentCalls.single()
        assertThat((edits.single() as PdfContentEdit.ReplaceTextRun).text).isEqualTo("Hi")
    }

    @Test
    fun `a draft that cannot be queued is not saved, and says why`() {
        val model = model()
        model.onAction(ContentEditAction.SetMode(ContentEditMode.EDIT_TEXT))
        model.onAction(ContentEditAction.Tap(10f, 55f))
        model.onAction(ContentEditAction.SetDraftText("x"))

        model.onAction(ContentEditAction.Save(font))

        assertThat(tools.contentCalls).isEmpty()
        assertThat(model.state.value.errorKey).isEqualTo(ContentEditViewModel.REASON_NO_ROOM)
    }

    @Test
    fun `replacing a line queues the run with its box and a baseline inside it`() {
        val model = model()
        model.onAction(ContentEditAction.SetMode(ContentEditMode.EDIT_TEXT))
        model.onAction(ContentEditAction.Tap(30f, 25f))
        model.onAction(ContentEditAction.SetDraftText("Hi"))

        model.onAction(ContentEditAction.QueueText)

        val queued = model.state.value.queued.single() as PendingEdit.ReplaceRun
        assertThat(queued.line.text).isEqualTo("Hello")
        assertThat(queued.text).isEqualTo("Hi")
        assertThat(queued.x).isEqualTo(10f)
        assertThat(queued.y).isWithin(0.01f).of(20f + 12f * ContentEditViewModel.BASELINE_RATIO)
        assertThat(model.state.value.selectedLine).isNull()
    }

    @Test
    fun `a line with no room to be replaced is refused`() {
        val model = model()
        model.onAction(ContentEditAction.SetMode(ContentEditMode.EDIT_TEXT))
        model.onAction(ContentEditAction.Tap(10f, 55f))
        model.onAction(ContentEditAction.SetDraftText("x"))

        model.onAction(ContentEditAction.QueueText)

        assertThat(model.state.value.queued).isEmpty()
        assertThat(model.state.value.errorKey).isEqualTo(ContentEditViewModel.REASON_NO_ROOM)
    }

    @Test
    fun `replacing text with no line selected is refused`() {
        val model = model()
        model.onAction(ContentEditAction.SetMode(ContentEditMode.EDIT_TEXT))
        model.onAction(ContentEditAction.SetDraftText("x"))

        model.onAction(ContentEditAction.QueueText)

        assertThat(model.state.value.queued).isEmpty()
        assertThat(model.state.value.errorKey).isEqualTo(ContentEditViewModel.REASON_NO_TARGET)
    }

    @Test
    fun `removing a queued change keeps the others in their order`() {
        val model = model()
        model.onAction(ContentEditAction.Tap(12f, 34f))
        model.onAction(ContentEditAction.SetDraftText("first"))
        model.onAction(ContentEditAction.QueueText)
        model.onAction(ContentEditAction.Tap(12f, 60f))
        model.onAction(ContentEditAction.SetDraftText("second"))
        model.onAction(ContentEditAction.QueueText)
        model.onAction(ContentEditAction.Tap(12f, 90f))
        model.onAction(ContentEditAction.SetDraftText("third"))
        model.onAction(ContentEditAction.QueueText)

        model.onAction(ContentEditAction.RemoveQueued(1))

        assertThat(model.state.value.queued.map { (it as PendingEdit.AddText).text }).containsExactly("first", "third").inOrder()
    }

    // ------------------------------------------------------------------ redaction

    @Test
    fun `a box dragged in redact mode is queued as a redaction, kept on the page, and sent to the tools when saved`() {
        val model = model()
        model.onAction(ContentEditAction.SetMode(ContentEditMode.REDACT))

        model.onAction(ContentEditAction.DrawRedaction(left = 10f, top = 20f, right = 60f, bottom = 50f))
        model.onAction(ContentEditAction.Save(font))

        val (_, edits) = tools.contentCalls.single()
        val redaction = edits.single() as PdfContentEdit.Redact
        assertThat(redaction.pageIndex).isEqualTo(0)
        assertThat(redaction.left).isEqualTo(10f)
        assertThat(redaction.right).isEqualTo(60f)
    }

    @Test
    fun `a redaction box is clamped to the page, and a sliver or a tap is not queued`() {
        val model = model()
        model.onAction(ContentEditAction.SetMode(ContentEditMode.REDACT))

        model.onAction(ContentEditAction.DrawRedaction(left = -5f, top = 290f, right = 250f, bottom = 400f))
        model.onAction(ContentEditAction.DrawRedaction(left = 30f, top = 30f, right = 31f, bottom = 90f))
        model.onAction(ContentEditAction.DrawRedaction(left = 30f, top = 30f, right = 30f, bottom = 30f))

        val queued = model.state.value.queued.single() as PendingEdit.Redact
        assertThat(queued.left).isEqualTo(0f)
        assertThat(queued.top).isEqualTo(290f)
        assertThat(queued.right).isEqualTo(200f)
        assertThat(queued.bottom).isEqualTo(300f)
    }

    @Test
    fun `dragging a box outside redact mode queues nothing`() {
        val model = model()

        model.onAction(ContentEditAction.DrawRedaction(left = 10f, top = 20f, right = 60f, bottom = 50f))

        assertThat(model.state.value.queued).isEmpty()
    }

    // ------------------------------------------------------------------ pictures

    @Test
    fun `a picture chosen in add-picture mode is placed at the tapped place, kept in its shape`() {
        val model = model()
        model.onAction(ContentEditAction.SetMode(ContentEditMode.ADD_IMAGE))
        model.onAction(ContentEditAction.Tap(20f, 40f))

        model.onAction(ContentEditAction.PickImage(sample))

        val queued = model.state.value.queued.single() as PendingEdit.AddImage
        assertThat(queued.width).isEqualTo(200f)
        assertThat(queued.height).isEqualTo(100f)
        assertThat(queued.y).isEqualTo(40f)
        assertThat(model.state.value.placeX).isNull()
    }

    @Test
    fun `a picture placed near the edge is moved back onto the page`() {
        val model = model()
        model.onAction(ContentEditAction.SetMode(ContentEditMode.ADD_IMAGE))
        model.onAction(ContentEditAction.Tap(20f, 40f))

        model.onAction(ContentEditAction.PickImage(sample))

        val queued = model.state.value.queued.single() as PendingEdit.AddImage
        assertThat(queued.x).isEqualTo(0f)
    }

    @Test
    fun `a picture with no tap is centred on the page`() {
        val model = model()
        model.onAction(ContentEditAction.SetMode(ContentEditMode.ADD_IMAGE))

        model.onAction(ContentEditAction.PickImage(sample))

        val queued = model.state.value.queued.single() as PendingEdit.AddImage
        assertThat(queued.x).isEqualTo(0f)
        assertThat(queued.y).isEqualTo(100f)
    }

    @Test
    fun `replacing a picture needs a picture to be selected`() {
        val model = readyModel(picture(0, "A"))
        model.onAction(ContentEditAction.SetMode(ContentEditMode.REPLACE_IMAGE))

        model.onAction(ContentEditAction.PickImage(sample))

        assertThat(model.state.value.queued).isEmpty()
        assertThat(model.state.value.errorKey).isEqualTo(ContentEditViewModel.REASON_NO_TARGET)
    }

    @Test
    fun `a chosen picture replaces the selected one and clears the selection`() {
        val model = readyModel(picture(0, "A"))
        model.onAction(ContentEditAction.SetMode(ContentEditMode.REPLACE_IMAGE))
        model.onAction(ContentEditAction.Tap(60f, 110f))

        model.onAction(ContentEditAction.PickImage(sample))

        val queued = model.state.value.queued.single() as PendingEdit.ReplaceImage
        assertThat(queued.resourceName).isEqualTo("A")
        assertThat(queued.image).isSameInstanceAs(sample)
        assertThat(model.state.value.selectedImage).isNull()
    }

    @Test
    fun `a picture that cannot be read reports it and queues nothing`() {
        val model = model()

        model.onAction(ContentEditAction.PictureUnreadable)

        assertThat(model.state.value.queued).isEmpty()
        assertThat(model.state.value.errorKey).isEqualTo(ContentEditViewModel.REASON_PICTURE)
    }

    // ------------------------------------------------------------------ saving

    @Test
    fun `saving sends every queued change in order with the font, then clears the queue and keeps an undo`() {
        val model = model()
        model.onAction(ContentEditAction.Tap(12f, 34f))
        model.onAction(ContentEditAction.SetDraftText("one"))
        model.onAction(ContentEditAction.QueueText)
        model.onAction(ContentEditAction.Tap(12f, 60f))
        model.onAction(ContentEditAction.SetDraftText("two"))
        model.onAction(ContentEditAction.QueueText)

        model.onAction(ContentEditAction.Save(font))

        val (password, edits) = tools.contentCalls.single()
        assertThat(password).isNull()
        assertThat(edits.map { (it as PdfContentEdit.AddText).text }).containsExactly("one", "two").inOrder()
        assertThat((edits[0] as PdfContentEdit.AddText).fontBytes).isEqualTo(font)
        val s = model.state.value
        assertThat(s.queued).isEmpty()
        assertThat(s.applied).isTrue()
        assertThat(s.canUndo).isTrue()
        assertThat(s.busy).isFalse()
        assertThat(s.errorKey).isNull()
    }

    @Test
    fun `a saved file is reopened, so the page drawn is the saved one`() {
        val model = model()
        model.onAction(ContentEditAction.Tap(12f, 34f))
        model.onAction(ContentEditAction.SetDraftText("one"))
        model.onAction(ContentEditAction.QueueText)

        model.onAction(ContentEditAction.Save(font))

        assertThat(engine.openedWith).hasSize(2)
        assertThat(engine.documents.first().closed).isTrue()
        assertThat(engine.documents.last().closed).isFalse()
    }

    @Test
    fun `saving with nothing queued does nothing`() {
        val model = model()

        model.onAction(ContentEditAction.Save(font))

        assertThat(tools.contentCalls).isEmpty()
    }

    @Test
    fun `saving is not possible until the file is open`() {
        tools.inspectAnswer = PdfOpenResult.PasswordRequired
        val model = model()

        model.onAction(ContentEditAction.Save(font))

        assertThat(tools.contentCalls).isEmpty()
    }

    @Test
    fun `a glyph the font does not have stops the save, names the character and keeps the queue`() {
        tools.contentOutcome = ContentEditOutcome(PdfContentResult.MissingGlyph("€"), "version-1")
        val model = model()
        model.onAction(ContentEditAction.Tap(12f, 34f))
        model.onAction(ContentEditAction.SetDraftText("5 €"))
        model.onAction(ContentEditAction.QueueText)

        model.onAction(ContentEditAction.Save(font))

        val s = model.state.value
        assertThat(s.missingGlyph).isEqualTo("€")
        assertThat(s.queued).hasSize(1)
        assertThat(s.applied).isFalse()
        assertThat(s.busy).isFalse()
    }

    @Test
    fun `a failed save keeps the queue and says why`() {
        tools.contentOutcome = ContentEditOutcome(PdfContentResult.Failed("pdf_snapshot_failed"), null)
        val model = model()
        model.onAction(ContentEditAction.Tap(12f, 34f))
        model.onAction(ContentEditAction.SetDraftText("one"))
        model.onAction(ContentEditAction.QueueText)

        model.onAction(ContentEditAction.Save(font))

        val s = model.state.value
        assertThat(s.errorKey).isEqualTo("pdf_snapshot_failed")
        assertThat(s.queued).hasSize(1)
        assertThat(s.canUndo).isFalse()
        assertThat(s.busy).isFalse()
    }

    @Test
    fun `a save whose version could not be kept offers no undo`() {
        tools.contentOutcome = ContentEditOutcome(PdfContentResult.Saved(sizeBytes = 1L, wholeFile = true), null)
        val model = model()
        model.onAction(ContentEditAction.Tap(12f, 34f))
        model.onAction(ContentEditAction.SetDraftText("one"))
        model.onAction(ContentEditAction.QueueText)

        model.onAction(ContentEditAction.Save(font))

        assertThat(model.state.value.applied).isTrue()
        assertThat(model.state.value.canUndo).isFalse()
    }

    @Test
    fun `a new change after a save clears the saved notice`() {
        val model = model()
        model.onAction(ContentEditAction.Tap(12f, 34f))
        model.onAction(ContentEditAction.SetDraftText("one"))
        model.onAction(ContentEditAction.QueueText)
        model.onAction(ContentEditAction.Save(font))
        assertThat(model.state.value.applied).isTrue()

        model.onAction(ContentEditAction.Tap(12f, 60f))
        model.onAction(ContentEditAction.SetDraftText("two"))
        model.onAction(ContentEditAction.QueueText)

        assertThat(model.state.value.applied).isFalse()
    }

    @Test
    fun `removing a queued change that was never saved sends nothing`() {
        val model = model()
        model.onAction(ContentEditAction.Tap(12f, 34f))
        model.onAction(ContentEditAction.SetDraftText("one"))
        model.onAction(ContentEditAction.QueueText)

        model.onAction(ContentEditAction.RemoveQueued(0))
        model.onAction(ContentEditAction.Save(font))

        assertThat(model.state.value.queued).isEmpty()
        assertThat(tools.contentCalls).isEmpty()
    }

    // ------------------------------------------------------------------ undo

    @Test
    fun `undo restores the kept version, reopens the file and offers no more undo`() {
        val model = model()
        model.onAction(ContentEditAction.Tap(12f, 34f))
        model.onAction(ContentEditAction.SetDraftText("one"))
        model.onAction(ContentEditAction.QueueText)
        model.onAction(ContentEditAction.Save(font))

        model.onAction(ContentEditAction.Undo)

        assertThat(tools.restoreCalls).containsExactly("version-1")
        assertThat(model.state.value.canUndo).isFalse()
        assertThat(model.state.value.applied).isFalse()
        assertThat(engine.openedWith).hasSize(3)
        assertThat(model.state.value.errorKey).isNull()
    }

    @Test
    fun `a failed undo keeps the undo and says why`() {
        val model = model()
        model.onAction(ContentEditAction.Tap(12f, 34f))
        model.onAction(ContentEditAction.SetDraftText("one"))
        model.onAction(ContentEditAction.QueueText)
        model.onAction(ContentEditAction.Save(font))
        tools.restoreResult = failed("pdf_restore_failed")

        model.onAction(ContentEditAction.Undo)

        assertThat(model.state.value.errorKey).isEqualTo("pdf_restore_failed")
        assertThat(model.state.value.canUndo).isTrue()
        assertThat(model.state.value.busy).isFalse()
    }

    @Test
    fun `undo with no kept version does nothing`() {
        val model = model()

        model.onAction(ContentEditAction.Undo)

        assertThat(tools.restoreCalls).isEmpty()
    }

    @Test
    fun `dismissing a message clears the error and the missing glyph`() {
        tools.contentOutcome = ContentEditOutcome(PdfContentResult.MissingGlyph("€"), "version-1")
        val model = model()
        model.onAction(ContentEditAction.Tap(12f, 34f))
        model.onAction(ContentEditAction.SetDraftText("€"))
        model.onAction(ContentEditAction.QueueText)
        model.onAction(ContentEditAction.Save(font))

        model.onAction(ContentEditAction.DismissMessage)

        assertThat(model.state.value.missingGlyph).isNull()
        assertThat(model.state.value.errorKey).isNull()
    }

    // ------------------------------------------------------------------ the pure rules

    @Test
    fun `a picture is placed at its width and its shape, and fits the page`() {
        assertThat(ContentEditViewModel.pictureBox(aspect = 2f, pageWidth = 200f, pageHeight = 300f)).isEqualTo(200f to 100f)
        assertThat(ContentEditViewModel.pictureBox(aspect = 0.5f, pageWidth = 200f, pageHeight = 300f)).isEqualTo(150f to 300f)
    }

    @Test
    fun `a picture with an invalid shape is placed square`() {
        assertThat(ContentEditViewModel.pictureBox(aspect = 0f, pageWidth = 200f, pageHeight = 300f)).isEqualTo(200f to 200f)
        assertThat(ContentEditViewModel.pictureBox(aspect = Float.NaN, pageWidth = 200f, pageHeight = 300f)).isEqualTo(200f to 200f)
    }

    @Test
    fun `a text size is clamped to the range from the smallest to the largest`() {
        assertThat(ContentEditViewModel.clampTextSize(0f)).isEqualTo(ContentEditViewModel.MIN_TEXT_PT)
        assertThat(ContentEditViewModel.clampTextSize(500f)).isEqualTo(ContentEditViewModel.MAX_TEXT_PT)
        assertThat(ContentEditViewModel.clampTextSize(12f)).isEqualTo(12f)
    }

    @Test
    fun `a line needs a box and a size to be replaced`() {
        assertThat(ContentEditViewModel.hasRoom(line("ok", top = 0f))).isTrue()
        assertThat(ContentEditViewModel.hasRoom(line("flat", top = 0f, left = 5f, right = 5f))).isFalse()
        assertThat(ContentEditViewModel.hasRoom(line("unsized", top = 0f, sizePt = 0f))).isFalse()
    }

    @Test
    fun `a replaced run becomes a redacting edit with the font and the colour black`() {
        val run = PendingEdit.ReplaceRun(pageIndex = 2, line = line("Old", top = 10f), text = "New", x = 10f, y = 20f)

        val edit = run.toEdit(font) as PdfContentEdit.ReplaceTextRun

        assertThat(edit.pageIndex).isEqualTo(2)
        assertThat(edit.left).isEqualTo(10f)
        assertThat(edit.top).isEqualTo(10f)
        assertThat(edit.right).isEqualTo(90f)
        assertThat(edit.bottom).isEqualTo(24f)
        assertThat(edit.text).isEqualTo("New")
        assertThat(edit.fontBytes).isEqualTo(font)
        assertThat(edit.color).isEqualTo(PdfRgb.BLACK)
    }

    @Test
    fun `a picture becomes an edit that carries its JPEG bytes`() {
        val add = PendingEdit.AddImage(pageIndex = 0, image = sample, x = 1f, y = 2f, width = 3f, height = 4f)
        val replace = PendingEdit.ReplaceImage(pageIndex = 1, resourceName = "A", image = sample)

        val addEdit = add.toEdit(font) as PdfContentEdit.AddImage
        val replaceEdit = replace.toEdit(font) as PdfContentEdit.ReplaceImage

        assertThat(addEdit.bytes).isEqualTo(sample.jpeg)
        assertThat(addEdit.width).isEqualTo(3f)
        assertThat(replaceEdit.resourceName).isEqualTo("A")
        assertThat(replaceEdit.bytes).isEqualTo(sample.jpeg)
    }

    @Test
    fun `the document id travels in the creation extras under its own key`() {
        val extras = ContentEditViewModel.documentIdExtras(id)

        assertThat(extras[ContentEditViewModel.DOCUMENT_ID]).isEqualTo(id)
    }

    @Test
    fun `an unknown failure reason still reads as a failure`() {
        assertThat(contentEditErrorRes("no_such_reason"))
            .isEqualTo(R.string.os_feature_viewer_impl_content_edit_error_generic)
        assertThat(contentEditErrorRes("pdf_restore_failed"))
            .isEqualTo(R.string.os_feature_viewer_impl_content_edit_error_restore)
    }

    // ------------------------------------------------------------------ zoom

    @Test
    fun `a zoomed page is drawn again at the pixels the zoom needs`() {
        val model = model()

        // 200 pt wide: 6 pixels a point is 1200 pixels, well under the cap.
        model.onAction(ContentEditAction.Sharpen(6f))

        assertThat(model.state.value.page!!.width).isEqualTo(1200)
        assertThat(model.state.value.page!!.height).isEqualTo(1800)
    }

    @Test
    fun `the longest side of a zoomed page is capped, so its memory stays bounded`() {
        val model = model()

        // 300 pt tall: 20 pixels a point would be 6000 pixels; the cap is 3000, so 10 pixels a point.
        model.onAction(ContentEditAction.Sharpen(20f))

        assertThat(model.state.value.page!!.height).isEqualTo(3000)
        assertThat(model.state.value.page!!.width).isEqualTo(2000)
    }

    @Test
    fun `a zoom that needs about the pixels the picture has is not drawn again`() {
        val model = model()
        val before = model.state.value.page

        // The picture is 2 pixels a point; 2.3 is under the 1.2 step, so the page is kept as it is.
        model.onAction(ContentEditAction.Sharpen(2.3f))

        assertThat(model.state.value.page).isSameInstanceAs(before)
    }

    @Test
    fun `a zoomed page that cannot be drawn keeps the picture that is on the screen`() {
        val model = model()
        val before = model.state.value.page
        // The open document, not the engine: the engine's switch is read when a document is opened.
        engine.documents.last().drawable = false

        model.onAction(ContentEditAction.Sharpen(8f))

        assertThat(model.state.value.page).isSameInstanceAs(before)
        assertThat(model.state.value.lines.map { it.text }).containsExactly("Hello", "World", "Empty").inOrder()
    }

    /** A scan whose PDF copy has not been made: it has no file yet, and it is still a scan. */
    private class UncopiedScan : FakeViewerLibrary() {
        override suspend fun document(id: DocumentId): Document = Document(
            id = id,
            kind = DocumentKind.SCAN,
            title = "Scan",
            createdAt = Instant.fromEpochMilliseconds(0),
            updatedAt = Instant.fromEpochMilliseconds(0),
        )
    }
}
