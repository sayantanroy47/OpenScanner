// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.data.signature.SignatureAssetRecord
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.PdfImageOverlay
import app.openscanner.engine.pdf.PdfTextOverlay
import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.form.FormFieldScripts
import app.openscanner.engine.pdf.form.FormFieldType
import app.openscanner.engine.pdf.forms.FlatMarkKind
import app.openscanner.engine.pdf.forms.FlatMarks
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.util.GregorianCalendar

class FillSignSessionTest {
    private val documentId = DocumentId("doc-1")

    /** Noon on 18 October 2026, local time, so the date reads the same whatever the zone. */
    private val october18 = GregorianCalendar(2026, 9, 18, 12, 0).timeInMillis

    private fun TestScope.session(
        pdf: FakeFormPdf,
        library: FakeFillSignLibrary = FakeFillSignLibrary(),
        active: Boolean = true,
        written: MutableList<Int> = ArrayList(),
        onFlattenRefused: () -> Unit = {},
    ): FillSignSession {
        val created = FillSignSession(
            documentId = documentId,
            forms = pdf,
            annotations = pdf,
            pages = pdf,
            library = library,
            // The session reads actions for as long as its screen lives. On the test's dispatcher, so advanceUntilIdle runs its work,
            // but under a Job of its own: as a child of the test, its endless read kept runTest waiting until it timed out.
            scope = CoroutineScope(coroutineContext + Job()),
            active = active,
            onPageWritten = { page -> written += page },
            nowMillis = { october18 },
            onFlattenRefused = onFlattenRefused,
            // The scans are read on the test's dispatcher, so advanceUntilIdle runs their reads too.
            scanReadContext = coroutineContext.minusKey(Job),
        )
        created.start()
        advanceUntilIdle()
        return created
    }

    private fun TestScope.send(session: FillSignSession, action: FillSignAction): FillSignUi {
        session.onAction(action)
        advanceUntilIdle()
        return session.state.value
    }

    private fun picture(id: String, kind: String, widthPx: Int = 200, heightPx: Int = 100) = SignatureAssetRecord(
        id = id,
        kind = kind,
        label = id,
        widthPx = widthPx,
        heightPx = heightPx,
        createdAt = 0L,
    )

    @Test
    fun `typed text stays in the draft until it is committed`() = runTest {
        val pdf = FakeFormPdf(widgets = listOf(textField(1, "Name")))
        val session = session(pdf)
        send(session, FillSignAction.Focus(1))
        val typed = send(session, FillSignAction.Draft("Jane"))
        assertThat(typed.draft).isEqualTo("Jane")
        assertThat(pdf.texts).isEmpty()
        send(session, FillSignAction.Commit)
        assertThat(pdf.texts).containsExactly(1 to "Jane")
    }

    @Test
    fun `moving to the next field commits the one left and focuses the next`() = runTest {
        val pdf = FakeFormPdf(widgets = listOf(textField(1, "A", top = 10f), textField(2, "B", top = 40f)))
        val session = session(pdf)
        send(session, FillSignAction.Focus(1))
        send(session, FillSignAction.Draft("first"))
        val moved = send(session, FillSignAction.FocusNext)
        assertThat(pdf.texts).containsExactly(1 to "first")
        assertThat(moved.focusedId).isEqualTo(2)
    }

    @Test
    fun `next past the last field leaves the focus and keeps the value`() = runTest {
        val pdf = FakeFormPdf(widgets = listOf(textField(1, "A", top = 10f), textField(2, "B", top = 40f)))
        val session = session(pdf)
        send(session, FillSignAction.Focus(2))
        send(session, FillSignAction.Draft("last"))
        val left = send(session, FillSignAction.FocusNext)
        assertThat(left.focusedId).isNull()
        assertThat(pdf.texts).containsExactly(2 to "last")
    }

    @Test
    fun `focusing another field never loses what was typed in the one before`() = runTest {
        val pdf = FakeFormPdf(widgets = listOf(textField(1, "A", top = 10f), textField(2, "B", top = 40f)))
        val session = session(pdf)
        send(session, FillSignAction.Focus(1))
        send(session, FillSignAction.Draft("kept"))
        send(session, FillSignAction.Focus(2))
        assertThat(pdf.texts).containsExactly(1 to "kept")
    }

    @Test
    fun `a tap on a field focuses it and a tap on the page beside it leaves the focus`() = runTest {
        val pdf = FakeFormPdf(widgets = listOf(textField(1, "Name", top = 100f)))
        val session = session(pdf)
        val onField = send(session, FillSignAction.TapPage(page = 0, x = 150f, y = 105f))
        assertThat(onField.focusedId).isEqualTo(1)
        val beside = send(session, FillSignAction.TapPage(page = 0, x = 500f, y = 500f))
        assertThat(beside.focusedId).isNull()
    }

    @Test
    fun `a choice takes the values chosen for it`() = runTest {
        val pdf = FakeFormPdf(widgets = listOf(textField(3, "Country", type = FormFieldType.COMBO_BOX)))
        val session = session(pdf)
        send(session, FillSignAction.Focus(3))
        send(session, FillSignAction.ChooseOptions(listOf("NZ")))
        assertThat(pdf.choices).containsExactly(3 to listOf("NZ"))
    }

    @Test
    fun `a check box is ticked and cleared through the session`() = runTest {
        val pdf = FakeFormPdf(widgets = listOf(textField(4, "Agree", type = FormFieldType.CHECKBOX)))
        val session = session(pdf)
        send(session, FillSignAction.Focus(4))
        send(session, FillSignAction.SetChecked(true))
        send(session, FillSignAction.SetChecked(false))
        assertThat(pdf.ticks).containsExactly(4 to true, 4 to false).inOrder()
    }

    @Test
    fun `values typed into a field are remembered for it, newest first`() = runTest {
        val library = FakeFillSignLibrary()
        val pdf = FakeFormPdf(widgets = listOf(textField(1, "Name")))
        val session = session(pdf, library)
        send(session, FillSignAction.Focus(1))
        send(session, FillSignAction.Draft("Alice"))
        send(session, FillSignAction.Commit)
        send(session, FillSignAction.Draft("Bob"))
        val after = send(session, FillSignAction.Commit)
        assertThat(library.recents["Name"]).containsExactly("Bob", "Alice").inOrder()
        assertThat(after.recent).containsExactly("Bob", "Alice").inOrder()
    }

    @Test
    fun `what is typed into a password field is neither remembered nor offered again`() = runTest {
        val library = FakeFillSignLibrary()
        val password = textField(1, "Secret").copy(flags = app.openscanner.engine.pdf.form.PdfFormField.FLAG_PASSWORD)
        val pdf = FakeFormPdf(widgets = listOf(password))
        val session = session(pdf, library)
        send(session, FillSignAction.Focus(1))
        send(session, FillSignAction.Draft("hunter2"))
        val committed = send(session, FillSignAction.Commit)
        assertThat(library.recents["Secret"]).isNull()
        assertThat(committed.recent).isEmpty()
        val refocused = send(session, FillSignAction.Focus(1))
        assertThat(refocused.recent).isEmpty()
    }

    @Test
    fun `a profile value is offered for a matching field and fills the draft only when chosen`() = runTest {
        val library = FakeFillSignLibrary(profileValues = mapOf("FULL_NAME" to "Jane Doe"))
        val pdf = FakeFormPdf(widgets = listOf(textField(1, "Applicant", tooltip = "Full name")))
        val session = session(pdf, library)
        val focused = send(session, FillSignAction.Focus(1))
        assertThat(focused.suggestions).containsExactly(FillSuggestion("FULL_NAME", "Jane Doe"))
        val filled = send(session, FillSignAction.UseValue("Jane Doe"))
        assertThat(filled.draft).isEqualTo("Jane Doe")
        assertThat(pdf.texts).isEmpty()
    }

    @Test
    fun `a value the form refuses is not committed and the screen says so`() = runTest {
        val pdf = FakeFormPdf(widgets = listOf(textField(1, "Name")))
        pdf.refuseWrites = true
        val session = session(pdf)
        send(session, FillSignAction.Focus(1))
        send(session, FillSignAction.Draft("x"))
        val failed = send(session, FillSignAction.Commit)
        assertThat(pdf.texts).isEmpty()
        assertThat(failed.message).isEqualTo(FillSignMessage.WRITE_FAILED)
        assertThat(failed.draft).isEqualTo("x")
    }

    @Test
    fun `a refused value keeps its field focused, so moving on does not drop the typed text`() = runTest {
        val pdf = FakeFormPdf(widgets = listOf(textField(1, "Name"), textField(2, "Email")))
        pdf.refuseWrites = true
        val session = session(pdf)
        send(session, FillSignAction.Focus(1))
        send(session, FillSignAction.Draft("x"))

        val moved = send(session, FillSignAction.Focus(2))

        assertThat(moved.focusedId).isEqualTo(1)
        assertThat(moved.draft).isEqualTo("x")
        assertThat(moved.message).isEqualTo(FillSignMessage.WRITE_FAILED)
        assertThat(pdf.texts).isEmpty()
    }

    @Test
    fun `a text mark is pending until it is placed, then written and undone`() = runTest {
        val pdf = FakeFormPdf()
        val session = session(pdf)
        send(session, FillSignAction.SelectTool(FillTool.TEXT))
        val pending = send(session, FillSignAction.TapPage(page = 0, x = 50f, y = 60f))
        assertThat(pending.pendingText).isNotNull()
        assertThat(pdf.annotations).isEmpty()
        send(session, FillSignAction.TypePending("Hi"))
        val placed = send(session, FillSignAction.PlacePending)
        assertThat(placed.pendingText).isNull()
        assertThat(pdf.annotations.single().kind).isEqualTo(AnnotationKind.FREE_TEXT)
        assertThat(pdf.annotations.single().contents).isEqualTo("Hi")
        assertThat(placed.undoable).isTrue()
        val undone = send(session, FillSignAction.Undo)
        assertThat(pdf.annotations).isEmpty()
        assertThat(undone.undoable).isFalse()
    }

    @Test
    fun `a tick is written where the page is tapped, at once`() = runTest {
        val pdf = FakeFormPdf()
        val session = session(pdf)
        send(session, FillSignAction.SelectTool(FillTool.CHECK))
        send(session, FillSignAction.TapPage(page = 0, x = 50f, y = 60f))
        assertThat(pdf.annotations.single().kind).isEqualTo(AnnotationKind.INK)
    }

    @Test
    fun `a comb writes one mark per character and an undo takes back the whole comb`() = runTest {
        val pdf = FakeFormPdf()
        val session = session(pdf)
        send(session, FillSignAction.SelectTool(FillTool.COMB_TEXT))
        send(session, FillSignAction.TapPage(page = 0, x = 50f, y = 60f))
        send(session, FillSignAction.TypePending("ABC"))
        send(session, FillSignAction.PlacePending)
        assertThat(pdf.annotations.map { it.contents }).containsExactly("A", "B", "C").inOrder()
        send(session, FillSignAction.Undo)
        assertThat(pdf.annotations).isEmpty()
    }

    @Test
    fun `a date mark is pending with today's date and is written as text only when placed`() = runTest {
        val pdf = FakeFormPdf()
        val session = session(pdf)
        send(session, FillSignAction.SelectTool(FillTool.DATE))
        val tapped = send(session, FillSignAction.TapPage(page = 0, x = 50f, y = 60f))
        assertThat(tapped.pendingText?.text).isEqualTo("18 Oct 2026")
        assertThat(pdf.annotations).isEmpty()
        send(session, FillSignAction.PlacePending)
        assertThat(pdf.annotations.single().contents).isEqualTo("18 Oct 2026")
    }

    @Test
    fun `a day picked for a date mark becomes its text before it is placed`() = runTest {
        val pdf = FakeFormPdf()
        val session = session(pdf)
        send(session, FillSignAction.SelectTool(FillTool.DATE))
        send(session, FillSignAction.TapPage(page = 0, x = 50f, y = 60f))
        send(session, FillSignAction.ShowDatePicker(true))
        val picked = send(session, FillSignAction.PickDate(2027, 1, 5))
        assertThat(picked.datePickerOpen).isFalse()
        assertThat(picked.pendingText?.text).isEqualTo("5 Jan 2027")
        send(session, FillSignAction.PlacePending)
        assertThat(pdf.annotations.single().contents).isEqualTo("5 Jan 2027")
    }

    @Test
    fun `the date picker opens and closes through the session, and closes when fill and sign is left`() = runTest {
        val session = session(FakeFormPdf(widgets = listOf(textField(1, "Dob"))))
        assertThat(send(session, FillSignAction.ShowDatePicker(true)).datePickerOpen).isTrue()
        assertThat(send(session, FillSignAction.ShowDatePicker(false)).datePickerOpen).isFalse()
        send(session, FillSignAction.ShowDatePicker(true))
        assertThat(send(session, FillSignAction.Activate(false)).datePickerOpen).isFalse()
    }

    @Test
    fun `a day picked for a date field is written in the field's own pattern and kept like a typed value`() = runTest {
        val dateField = textField(1, "Dob").copy(scripts = FormFieldScripts(keystroke = "AFDate_KeystrokeEx(\"mm/dd/yyyy\");"))
        val pdf = FakeFormPdf(widgets = listOf(dateField))
        val session = session(pdf)
        send(session, FillSignAction.Focus(1))
        val picked = send(session, FillSignAction.PickDate(1990, 3, 12))
        assertThat(pdf.texts).containsExactly(1 to "03/12/1990")
        assertThat(picked.focused?.value).isEqualTo("03/12/1990")
        assertThat(picked.datePickerOpen).isFalse()
    }

    @Test
    fun `a day picked for a date field whose format script names another pattern is shown in that format`() = runTest {
        val dateField = textField(1, "Dob").copy(scripts = FormFieldScripts(format = "AFDate_FormatEx(\"d mmmm yyyy\");"))
        val pdf = FakeFormPdf(widgets = listOf(dateField))
        val session = session(pdf)
        send(session, FillSignAction.Focus(1))
        send(session, FillSignAction.PickDate(1990, 3, 12))
        assertThat(pdf.texts).containsExactly(1 to "12 March 1990")
    }

    @Test
    fun `a day picked for a field that takes no date says so and writes nothing`() = runTest {
        val pdf = FakeFormPdf(widgets = listOf(textField(1, "Name")))
        val session = session(pdf)
        send(session, FillSignAction.Focus(1))
        val refused = send(session, FillSignAction.PickDate(2026, 10, 18))
        assertThat(refused.message).isEqualTo(FillSignMessage.NOT_A_DATE)
        assertThat(pdf.texts).isEmpty()
    }

    @Test
    fun `a picked day with a date field's value unchanged is not written again`() = runTest {
        val dateField = textField(1, "Dob", value = "03/12/1990")
            .copy(scripts = FormFieldScripts(keystroke = "AFDate_KeystrokeEx(\"mm/dd/yyyy\");"))
        val pdf = FakeFormPdf(widgets = listOf(dateField))
        val session = session(pdf)
        send(session, FillSignAction.Focus(1))
        send(session, FillSignAction.PickDate(1990, 3, 12))
        assertThat(pdf.texts).isEmpty()
    }

    @Test
    fun `a mark the file refuses leaves the page as it was and says so`() = runTest {
        val pdf = FakeFormPdf()
        pdf.refuseAnnotations = true
        val session = session(pdf)
        send(session, FillSignAction.SelectTool(FillTool.CROSS))
        val failed = send(session, FillSignAction.TapPage(page = 0, x = 50f, y = 60f))
        assertThat(pdf.annotations).isEmpty()
        assertThat(failed.message).isEqualTo(FillSignMessage.WRITE_FAILED)
    }

    @Test
    fun `a mark whose write fails in another way is taken back too, so no half-written mark is left on the page`() = runTest {
        val pdf = FakeFormPdf()
        pdf.failAnnotationsUnexpectedlyAfter = 1
        val session = session(pdf)
        send(session, FillSignAction.SelectTool(FillTool.COMB_TEXT))
        send(session, FillSignAction.TapPage(page = 0, x = 50f, y = 60f))
        send(session, FillSignAction.TypePending("ABC"))
        val failed = send(session, FillSignAction.PlacePending)
        // The first cell was written before the write failed; it is taken back with the rest.
        assertThat(pdf.annotations).isEmpty()
        assertThat(failed.message).isEqualTo(FillSignMessage.WRITE_FAILED)
    }

    @Test
    fun `initials are placed only once the initials are chosen, and then written to the file`() = runTest {
        val library = FakeFillSignLibrary(
            signatureRecords = listOf(picture("ini", "INITIALS"), picture("sig", "SIGNATURE")),
            pictures = mapOf("ini" to byteArrayOf(1, 2, 3), "sig" to byteArrayOf(4)),
        )
        val pdf = FakeFormPdf()
        val session = session(pdf, library)
        send(session, FillSignAction.SelectTool(FillTool.INITIALS))
        val refused = send(session, FillSignAction.TapPage(page = 0, x = 500f, y = 700f))
        assertThat(refused.message).isEqualTo(FillSignMessage.PICK_PICTURE)
        assertThat(refused.pendingPictures).isEmpty()

        send(session, FillSignAction.ChoosePicture("ini"))
        val placed = send(session, FillSignAction.TapPage(page = 0, x = 500f, y = 700f))
        assertThat(placed.pendingPictures).hasSize(1)
        val written = send(session, FillSignAction.WritePictures)
        assertThat(written.pendingPictures).isEmpty()
        assertThat(written.message).isEqualTo(FillSignMessage.WRITTEN)
        assertThat(library.drawn).hasSize(1)
        assertThat(library.drawn.single().single()).isInstanceOf(PdfImageOverlay::class.java)
    }

    @Test
    fun `a signature made in the signature step is read from the library, chosen, and placed by the next tap`() = runTest {
        val library = FakeFillSignLibrary(
            signatureRecords = listOf(picture("old", "SIGNATURE")),
            pictures = mapOf("old" to byteArrayOf(1), "new" to byteArrayOf(2)),
        )
        val pdf = FakeFormPdf()
        val session = session(pdf, library)
        send(session, FillSignAction.SelectTool(FillTool.SIGNATURE))
        // The maker kept a new signature in the library; the session is told its id.
        library.signatureRecords = library.signatureRecords + picture("new", "SIGNATURE")
        val made = send(session, FillSignAction.SignatureMade("new"))
        assertThat(made.pictures.map { it.assetId }).containsExactly("old", "new")
        assertThat(made.chosenPictureId).isEqualTo("new")
        assertThat(made.message).isEqualTo(FillSignMessage.MADE_TAP_TO_PLACE)
        val placed = send(session, FillSignAction.TapPage(page = 0, x = 300f, y = 400f))
        assertThat(placed.pendingPictures.single().assetId).isEqualTo("new")
    }

    @Test
    fun `a signature field is signed with a saved signature fitted and centred in its box, and written into the file`() = runTest {
        val library = FakeFillSignLibrary(signatureRecords = listOf(picture("sig", "SIGNATURE")), pictures = mapOf("sig" to byteArrayOf(1)))
        // The field's box is 200 by 16 points at the top of the page, and the signature is 2 to 1 (200 by 100 pixels).
        val field = textField(1, "Sign here", type = app.openscanner.engine.pdf.form.FormFieldType.SIGNATURE)
        val session = session(FakeFormPdf(widgets = listOf(field)), library)
        assertThat(send(session, FillSignAction.Focus(1)).focused?.id).isEqualTo(1)
        val signed = send(session, FillSignAction.SignField("sig"))
        assertThat(signed.message).isEqualTo(FillSignMessage.WRITTEN)
        val overlay = library.drawn.single().single() as PdfImageOverlay
        assertThat(overlay.pageIndex).isEqualTo(0)
        assertThat(overlay.rect.height).isWithin(0.01f).of(16f)
        assertThat(overlay.rect.width).isWithin(0.01f).of(32f)
        assertThat((overlay.rect.left + overlay.rect.right) / 2f).isWithin(0.01f).of(200f)
        assertThat((overlay.rect.top + overlay.rect.bottom) / 2f).isWithin(0.01f).of(108f)
    }

    @Test
    fun `a signature field with no signature to choose places nothing and says so`() = runTest {
        val library = FakeFillSignLibrary(signatureRecords = listOf(picture("ini", "INITIALS")))
        val field = textField(1, "Sign here", type = app.openscanner.engine.pdf.form.FormFieldType.SIGNATURE)
        val session = session(FakeFormPdf(widgets = listOf(field)), library)
        send(session, FillSignAction.Focus(1))
        val refused = send(session, FillSignAction.SignField("ini"))
        assertThat(refused.message).isEqualTo(FillSignMessage.PICK_PICTURE)
        assertThat(library.drawn).isEmpty()
    }

    @Test
    fun `a made signature the library no longer lists chooses nothing`() = runTest {
        val library = FakeFillSignLibrary(signatureRecords = listOf(picture("old", "SIGNATURE")))
        val session = session(FakeFormPdf(), library)
        send(session, FillSignAction.ChoosePicture("old"))
        val made = send(session, FillSignAction.SignatureMade("gone"))
        assertThat(made.chosenPictureId).isEqualTo("old")
        assertThat(made.message).isNull()
    }

    @Test
    fun `a stamp goes on every selected page with the date beside its words`() = runTest {
        val library = FakeFillSignLibrary()
        val pdf = FakeFormPdf(pages = 3)
        val session = session(pdf, library)
        send(session, FillSignAction.ApplyToPages(pages = "1-2", stamp = FillStamp.SELF_ATTESTED, pictureId = null))
        val done = send(session, FillSignAction.ConfirmApplyToPages)
        assertThat(done.message).isEqualTo(FillSignMessage.APPLIED)
        val overlays = library.drawn.single()
        assertThat(overlays.map { it.pageIndex }).containsExactly(0, 1).inOrder()
        overlays.forEach { overlay ->
            assertThat((overlay as PdfTextOverlay).text).isEqualTo("Self-attested  18 Oct 2026")
        }
    }

    @Test
    fun `a true copy stamp is written as its own words`() = runTest {
        val library = FakeFillSignLibrary()
        val session = session(FakeFormPdf(pages = 2), library)
        send(session, FillSignAction.ApplyToPages(pages = "all", stamp = FillStamp.TRUE_COPY, pictureId = null))
        send(session, FillSignAction.ConfirmApplyToPages)
        assertThat((library.drawn.single().first() as PdfTextOverlay).text).isEqualTo("True copy  18 Oct 2026")
        assertThat(library.drawn.single()).hasSize(2)
    }

    @Test
    fun `a scan with no PDF copy is sent to the copy step, not told its file could not be written`() = runTest {
        val library = FakeFillSignLibrary().apply {
            drawFails = true
            scanNeedsCopy = true
        }
        val session = session(FakeFormPdf(pages = 2), library)
        send(session, FillSignAction.ApplyToPages(pages = "all", stamp = FillStamp.TRUE_COPY, pictureId = null))
        val refused = send(session, FillSignAction.ConfirmApplyToPages)
        assertThat(refused.message).isEqualTo(FillSignMessage.NEEDS_COPY)
    }

    @Test
    fun `a refused write to a PDF that has a file stays a write failure`() = runTest {
        val library = FakeFillSignLibrary().apply { drawFails = true }
        val session = session(FakeFormPdf(pages = 2), library)
        send(session, FillSignAction.ApplyToPages(pages = "all", stamp = FillStamp.TRUE_COPY, pictureId = null))
        val refused = send(session, FillSignAction.ConfirmApplyToPages)
        assertThat(refused.message).isEqualTo(FillSignMessage.WRITE_FAILED)
    }

    @Test
    fun `an apply with a page list the document does not have writes nothing`() = runTest {
        val library = FakeFillSignLibrary()
        val session = session(FakeFormPdf(pages = 2), library)
        val refused = send(session, FillSignAction.ApplyToPages(pages = "9", stamp = FillStamp.TRUE_COPY, pictureId = null))
        assertThat(refused.message).isEqualTo(FillSignMessage.NO_PAGES)
        assertThat(library.drawn).isEmpty()
    }

    @Test
    fun `an apply of initials with no picture chosen asks for one`() = runTest {
        val library = FakeFillSignLibrary(signatureRecords = listOf(picture("ini", "INITIALS")), pictures = mapOf("ini" to byteArrayOf(1)))
        val session = session(FakeFormPdf(pages = 2), library)
        send(session, FillSignAction.ApplyToPages(pages = "all", stamp = FillStamp.INITIALS, pictureId = null))
        val asked = send(session, FillSignAction.ConfirmApplyToPages)
        assertThat(asked.message).isEqualTo(FillSignMessage.PICK_PICTURE)
        assertThat(library.drawn).isEmpty()
    }

    @Test
    fun `an apply asks how many pages first and writes nothing until it is confirmed`() = runTest {
        val library = FakeFillSignLibrary()
        val session = session(FakeFormPdf(pages = 3), library)
        val asked = send(session, FillSignAction.ApplyToPages(pages = "1-2", stamp = FillStamp.TRUE_COPY, pictureId = null))
        assertThat(asked.pendingApply?.pageCount).isEqualTo(2)
        assertThat(library.drawn).isEmpty()
    }

    @Test
    fun `cancelling an apply writes nothing and clears the question`() = runTest {
        val library = FakeFillSignLibrary()
        val session = session(FakeFormPdf(pages = 2), library)
        send(session, FillSignAction.ApplyToPages(pages = "all", stamp = FillStamp.TRUE_COPY, pictureId = null))
        val cancelled = send(session, FillSignAction.CancelApplyToPages)
        assertThat(cancelled.pendingApply).isNull()
        assertThat(library.drawn).isEmpty()
    }

    @Test
    fun `a confirmed apply is written once, and a second confirm writes nothing more`() = runTest {
        val library = FakeFillSignLibrary()
        val session = session(FakeFormPdf(pages = 2), library)
        send(session, FillSignAction.ApplyToPages(pages = "all", stamp = FillStamp.TRUE_COPY, pictureId = null))
        val done = send(session, FillSignAction.ConfirmApplyToPages)
        assertThat(done.pendingApply).isNull()
        assertThat(done.message).isEqualTo(FillSignMessage.APPLIED)
        send(session, FillSignAction.ConfirmApplyToPages)
        assertThat(library.drawn).hasSize(1)
    }

    @Test
    fun `closing the apply sheet drops a question that is waiting`() = runTest {
        val session = session(FakeFormPdf(pages = 2), FakeFillSignLibrary())
        send(session, FillSignAction.ShowApply(true))
        send(session, FillSignAction.ApplyToPages(pages = "all", stamp = FillStamp.TRUE_COPY, pictureId = null))
        val closed = send(session, FillSignAction.ShowApply(false))
        assertThat(closed.pendingApply).isNull()
    }

    @Test
    fun `save writes the changes once and says when there was nothing to write`() = runTest {
        val pdf = FakeFormPdf(widgets = listOf(textField(1, "Name")))
        val session = session(pdf)
        send(session, FillSignAction.Focus(1))
        send(session, FillSignAction.Draft("x"))
        val saved = send(session, FillSignAction.Save)
        assertThat(saved.message).isEqualTo(FillSignMessage.SAVED)
        assertThat(pdf.saves).isEqualTo(1)
        val again = send(session, FillSignAction.Save)
        assertThat(again.message).isEqualTo(FillSignMessage.NOTHING_TO_SAVE)
    }

    @Test
    fun `a save that cannot keep a version of the file writes nothing and says so`() = runTest {
        val pdf = FakeFormPdf(widgets = listOf(textField(1, "Name")))
        val library = FakeFillSignLibrary().apply { versionKept = false }
        val session = session(pdf, library)
        send(session, FillSignAction.Focus(1))
        send(session, FillSignAction.Draft("x"))
        val saved = send(session, FillSignAction.Save)
        assertThat(saved.message).isEqualTo(FillSignMessage.WRITE_FAILED)
        assertThat(pdf.saves).isEqualTo(0)
    }

    @Test
    fun `reset clears the form and says so`() = runTest {
        val pdf = FakeFormPdf(widgets = listOf(textField(1, "Name")))
        val written = ArrayList<Int>()
        val session = session(pdf, written = written)
        val done = send(session, FillSignAction.ResetForm)
        assertThat(pdf.resets).isEqualTo(1)
        assertThat(done.message).isEqualTo(FillSignMessage.RESET)
        assertThat(written).containsExactly(0)
    }

    @Test
    fun `flatten writes a flattened copy and replaces the file with it`() = runTest {
        val library = FakeFillSignLibrary()
        val session = session(FakeFormPdf(widgets = listOf(textField(1, "Name"))), library)
        val done = send(session, FillSignAction.Flatten)
        assertThat(done.message).isEqualTo(FillSignMessage.FLATTENED)
        assertThat(library.replacedWith).isNotNull()
        assertThat(library.replacedWith!!.readText()).isEqualTo("%PDF-flattened")
    }

    @Test
    fun `leaving fill and sign commits what is typed and turns the mode off`() = runTest {
        val pdf = FakeFormPdf(widgets = listOf(textField(1, "Name")))
        val session = session(pdf)
        send(session, FillSignAction.Focus(1))
        send(session, FillSignAction.Draft("kept"))
        val off = send(session, FillSignAction.Activate(false))
        assertThat(pdf.texts).containsExactly(1 to "kept")
        assertThat(off.active).isFalse()
        assertThat(off.focusedId).isNull()
    }

    @Test
    fun `a message is shown until the next action and no longer`() = runTest {
        val session = session(FakeFormPdf())
        val nothing = send(session, FillSignAction.Save)
        assertThat(nothing.message).isEqualTo(FillSignMessage.NOTHING_TO_SAVE)
        val next = send(session, FillSignAction.SelectTool(FillTool.DOT))
        assertThat(next.message).isNull()
    }

    @Test
    fun `a session that starts inactive stays inactive until it is turned on`() = runTest {
        val session = session(FakeFormPdf(), active = false)
        assertThat(session.state.value.active).isFalse()
        val on = send(session, FillSignAction.Activate(true))
        assertThat(on.active).isTrue()
    }

    @Test
    fun `a value read off a scan is offered when the profile keeps none for the field`() = runTest {
        val library = FakeFillSignLibrary(scanned = mapOf("PASSPORT_NUMBER" to ScannedValue("X1234567", "Passport scan")))
        val pdf = FakeFormPdf(widgets = listOf(textField(1, "Passport", tooltip = "Passport number")))
        val session = session(pdf, library)
        val focused = send(session, FillSignAction.Focus(1))
        assertThat(focused.suggestions)
            .containsExactly(FillSuggestion("PASSPORT_NUMBER", "X1234567", scanned = true, source = "Passport scan"))
    }

    @Test
    fun `the profile is offered before a scan for the same field`() = runTest {
        val library = FakeFillSignLibrary(
            profileValues = mapOf("PASSPORT_NUMBER" to "P999"),
            scanned = mapOf("PASSPORT_NUMBER" to ScannedValue("X1234567", "Passport scan")),
        )
        val pdf = FakeFormPdf(widgets = listOf(textField(1, "Passport", tooltip = "Passport number")))
        val session = session(pdf, library)
        val focused = send(session, FillSignAction.Focus(1))
        assertThat(focused.suggestions).containsExactly(FillSuggestion("PASSPORT_NUMBER", "P999"))
    }

    @Test
    fun `a dynamic XFA form is said to be one, and an ordinary form is not`() = runTest {
        // A12a-017: an XFA form's fields do not behave as the form intends here, and the person is told why.
        assertThat(session(FakeFormPdf(xfa = true)).state.value.dynamicXfa).isTrue()
        assertThat(session(FakeFormPdf(widgets = listOf(textField(1, "A")))).state.value.dynamicXfa).isFalse()
    }

    @Test
    fun `the fields the form holds are read on start and count the scripts the app does not run`() = runTest {
        val session = session(FakeFormPdf(widgets = listOf(textField(1, "A"), textField(2, "B"))))
        assertThat(session.state.value.fields.map { it.id }).containsExactly(1, 2).inOrder()
        assertThat(session.state.value.unsupportedFields).isEqualTo(0)
        assertThat(session.state.value.focused).isNull()
    }

    @Test
    fun `a comb tapped again keeps the cell count the person chose and is drawn with that many cells`() = runTest {
        val session = session(FakeFormPdf())
        send(session, FillSignAction.SelectTool(FillTool.COMB_TEXT))
        send(session, FillSignAction.TapPage(page = 0, x = 50f, y = 60f))
        repeat(4) { send(session, FillSignAction.CombCount(1)) }
        val moved = send(session, FillSignAction.TapPage(page = 0, x = 120f, y = 200f))
        val pending = moved.pendingText!!
        assertThat(pending.combCount).isEqualTo(10)
        assertThat(pending.rect).isEqualTo(FlatMarks.defaultRect(FlatMarkKind.COMB_TEXT, 120f, 200f, 10))
    }

    @Test
    fun `a flatten takes the undo away, since the marks it would undo are baked into the pages`() = runTest {
        val session = session(FakeFormPdf())
        send(session, FillSignAction.SelectTool(FillTool.CROSS))
        val marked = send(session, FillSignAction.TapPage(page = 0, x = 50f, y = 60f))
        assertThat(marked.undoable).isTrue()
        val flattened = send(session, FillSignAction.Flatten)
        assertThat(flattened.message).isEqualTo(FillSignMessage.FLATTENED)
        assertThat(flattened.undoable).isFalse()
    }

    @Test
    fun `a form that cannot be read still runs the actions sent after it`() = runTest {
        val pdf = FakeFormPdf(widgets = listOf(textField(1, "Name")))
        pdf.failReads = true
        val session = session(pdf)
        assertThat(session.state.value.fields).isEmpty()
        send(session, FillSignAction.SelectTool(FillTool.TEXT))
        val tapped = send(session, FillSignAction.TapPage(page = 0, x = 50f, y = 60f))
        assertThat(tapped.pendingText).isNotNull()
    }

    @Test
    fun `a picture with no width is placed square, so its height is a real length`() = runTest {
        val library = FakeFillSignLibrary(signatureRecords = listOf(picture("ini", "INITIALS", widthPx = 0, heightPx = 100)))
        val session = session(FakeFormPdf(), library)
        send(session, FillSignAction.SelectTool(FillTool.INITIALS))
        send(session, FillSignAction.ChoosePicture("ini"))
        val placed = send(session, FillSignAction.TapPage(page = 0, x = 500f, y = 700f))
        assertThat(placed.pendingPictures.single().heightPt).isEqualTo(FillSignSession.INITIALS_WIDTH_PT)
    }

    @Test
    fun `a stamp applied while a field holds a typed value writes that value into the file with the stamp`() = runTest {
        val pdf = FakeFormPdf(widgets = listOf(textField(1, "Name")))
        val library = FakeFillSignLibrary()
        val session = session(pdf, library)
        send(session, FillSignAction.Focus(1))
        send(session, FillSignAction.Draft("Ann"))
        send(session, FillSignAction.ApplyToPages("all", FillStamp.SELF_ATTESTED, null))
        val done = send(session, FillSignAction.ConfirmApplyToPages)
        assertThat(done.message).isEqualTo(FillSignMessage.APPLIED)
        // The value is in the document before the stamp is drawn on the file, so a reopen from the file keeps both.
        assertThat(pdf.texts).containsExactly(1 to "Ann")
        assertThat(library.drawn).hasSize(1)
    }

    @Test
    fun `abandoning fill and sign drops what is typed without writing it, and leaving afterwards writes nothing`() = runTest {
        val pdf = FakeFormPdf(widgets = listOf(textField(1, "Name")))
        val session = session(pdf)
        send(session, FillSignAction.Focus(1))
        send(session, FillSignAction.Draft("lost"))
        val dropped = session.abandon()
        advanceUntilIdle()
        assertThat(dropped).isTrue()
        assertThat(pdf.texts).isEmpty()
        assertThat(pdf.saves).isEqualTo(0)
        // The document this session held is closed by the time it is left: nothing is written from it.
        assertThat(session.finish()).isTrue()
        assertThat(pdf.saves).isEqualTo(0)
    }

    @Test
    fun `leaving fill and sign reports a save the document fails on instead of throwing`() = runTest {
        val pdf = FakeFormPdf(widgets = listOf(textField(1, "Name")))
        val session = session(pdf)
        send(session, FillSignAction.Focus(1))
        send(session, FillSignAction.Draft("x"))
        pdf.failSaves = true
        // Thrown out of here, it would end the coroutine that closes the document and saves the place.
        assertThat(session.finish()).isFalse()
    }

    @Test
    fun `saving on stop writes the unsaved values, and a refused save keeps them on screen and says so`() = runTest {
        val pdf = FakeFormPdf(widgets = listOf(textField(1, "Name")))
        val session = session(pdf)
        send(session, FillSignAction.Focus(1))
        send(session, FillSignAction.Draft("x"))
        pdf.failSaves = true
        // Refused: the screen stays with the value and the refusal, and the session stays open.
        assertThat(session.saveUnsaved()).isFalse()
        advanceUntilIdle()
        assertThat(session.state.value.message).isEqualTo(FillSignMessage.WRITE_FAILED)
        assertThat(session.state.value.draft).isEqualTo("x")
        assertThat(session.state.value.active).isTrue()
        // Once the file takes the write, the same values are saved, and nothing is written twice.
        pdf.failSaves = false
        assertThat(session.saveUnsaved()).isTrue()
        assertThat(pdf.saves).isEqualTo(1)
        assertThat(pdf.texts).containsExactly(1 to "x")
    }

    @Test
    fun `a flatten the file refuses asks for the document to be read again from the file`() = runTest {
        val library = FakeFillSignLibrary().apply { replaceFails = true }
        var asked = 0
        val session = session(FakeFormPdf(widgets = listOf(textField(1, "Name"))), library, onFlattenRefused = { asked++ })
        val done = send(session, FillSignAction.Flatten)
        assertThat(done.message).isEqualTo(FillSignMessage.WRITE_FAILED)
        assertThat(asked).isEqualTo(1)
    }

    @Test
    fun `a flatten that replaces the file does not ask for a reread`() = runTest {
        var asked = 0
        val session = session(FakeFormPdf(widgets = listOf(textField(1, "Name"))), onFlattenRefused = { asked++ })
        val done = send(session, FillSignAction.Flatten)
        assertThat(done.message).isEqualTo(FillSignMessage.FLATTENED)
        assertThat(asked).isEqualTo(0)
    }

    @Test
    fun `focusing a text field does not wait for the scans to be read, and the suggestions come when they are`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val library = FakeFillSignLibrary(scanned = mapOf("PASSPORT_NUMBER" to ScannedValue("X1234567", "Passport scan")))
            .apply { scanGate = gate }
        val pdf = FakeFormPdf(widgets = listOf(textField(1, "Passport", tooltip = "Passport number")))
        val session = session(pdf, library)
        // The read is still waiting on the gate, and the focus is shown all the same, with no suggestion yet.
        val focused = send(session, FillSignAction.Focus(1))
        assertThat(focused.focusedId).isEqualTo(1)
        assertThat(focused.suggestions).isEmpty()
        // Typing is not held up by the read either.
        val typed = send(session, FillSignAction.Draft("X"))
        assertThat(typed.draft).isEqualTo("X")
        gate.complete(Unit)
        advanceUntilIdle()
        val offered = session.state.value
        assertThat(offered.suggestions)
            .containsExactly(FillSuggestion("PASSPORT_NUMBER", "X1234567", scanned = true, source = "Passport scan"))
        // Filling the suggestions in leaves what was typed as it was.
        assertThat(offered.draft).isEqualTo("X")
    }
}
