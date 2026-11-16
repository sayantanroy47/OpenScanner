// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.formdesigner.impl

import app.openscanner.core.domain.pdf.FormDesignOpenResult
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.form.DrawnBoxKind
import app.openscanner.engine.pdf.form.FormDesignKind
import app.openscanner.engine.pdf.form.FormFieldOption
import app.openscanner.engine.pdf.form.FormFieldType
import app.openscanner.engine.pdf.form.PdfDrawnBox
import app.openscanner.engine.pdf.forms.FdfFormat
import app.openscanner.engine.pdf.forms.FormDataEntry
import app.openscanner.engine.pdf.forms.FormDesignProblem
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class FormDesignerViewModelTest {
    private val id = DocumentId("doc")
    private lateinit var api: FakeFormDesignApi

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        api = FakeFormDesignApi()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun model(): FormDesignerViewModel = FormDesignerViewModel(id, api)

    /** Waits for a background read or write (an import or an export reads or writes on the IO dispatcher) to finish. */
    private fun FormDesignerViewModel.awaitIdle() {
        repeat(WAIT_STEPS) {
            if (!state.value.busy) return
            Thread.sleep(WAIT_STEP_MS)
        }
    }

    /** Waits for Find fields, which matches words to boxes off the main thread, to say what it found. */
    private fun FormDesignerViewModel.awaitDetected() {
        repeat(WAIT_STEPS) {
            if (state.value.notice != null || state.value.sheet != DesignSheet.NONE) return
            Thread.sleep(WAIT_STEP_MS)
        }
    }

    /** Lays [text] on one line from [left] at [top], each character six points wide and ten tall. */
    private fun layout(text: String, left: Float, top: Float): Pair<IntArray, FloatArray> {
        val codes = IntArray(text.length) { text[it].code }
        val boxes = FloatArray(4 * text.length)
        for (index in text.indices) {
            boxes[4 * index] = left + index * 6f
            boxes[4 * index + 1] = top
            boxes[4 * index + 2] = left + (index + 1) * 6f
            boxes[4 * index + 3] = top + 10f
        }
        return codes to boxes
    }

    @Test
    fun `the document opens on its first page with that page's fields`() {
        api.session.put(widget(1, 0, "Name", FormFieldType.TEXT, PdfRect(10f, 10f, 110f, 30f)))
        val state = model().state.value
        assertThat(state.status).isEqualTo(DesignerStatus.READY)
        assertThat(state.title).isEqualTo("Application")
        assertThat(state.pageCount).isEqualTo(2)
        assertThat(state.fields.map { it.name }).containsExactly("Name")
        assertThat(state.dirty).isFalse()
        assertThat(state.pageImage).isNotNull()
    }

    @Test
    fun `an encrypted document asks for its password, and opens with the right one`() {
        api.answer =
            { password -> if (password == "open") FormDesignOpenResult.Opened(api.session) else FormDesignOpenResult.PasswordRequired }
        val model = model()
        assertThat(model.state.value.status).isEqualTo(DesignerStatus.PASSWORD_REQUIRED)
        model.onAction(FormDesignerAction.Unlock("open"))
        assertThat(model.state.value.status).isEqualTo(DesignerStatus.READY)
        assertThat(api.opened).containsExactly(null, "open").inOrder()
    }

    @Test
    fun `a wrong password is said so, and the document stays closed`() {
        api.answer =
            { password -> if (password == "open") FormDesignOpenResult.Opened(api.session) else FormDesignOpenResult.WrongPassword }
        val model = model()
        model.onAction(FormDesignerAction.Unlock("nope"))
        assertThat(model.state.value.status).isEqualTo(DesignerStatus.WRONG_PASSWORD)
    }

    @Test
    fun `a file that cannot be designed reports why`() {
        api.answer = { FormDesignOpenResult.Failed("pdf_unreadable") }
        val state = model().state.value
        assertThat(state.status).isEqualTo(DesignerStatus.FAILED)
        assertThat(state.errorKey).isEqualTo("pdf_unreadable")
    }

    @Test
    fun `a tap with a text tool opens a draft at the default size, and applying it adds the field`() {
        val model = model()
        model.onAction(FormDesignerAction.SelectTool(DesignTool.TEXT))
        model.onAction(FormDesignerAction.Tapped(100f, 100f))
        val draft = model.state.value.draft
        assertThat(draft).isNotNull()
        assertThat(draft!!.id).isEqualTo(0)
        assertThat(draft.name).isEqualTo("text_field")
        assertThat(draft.rect).isEqualTo(PdfRect(100f, 100f, 260f, 120f))

        model.onAction(FormDesignerAction.ApplyDraft)
        val state = model.state.value
        assertThat(api.session.calls).containsExactly("create:0:text_field")
        assertThat(state.fields.map { it.name }).containsExactly("text_field")
        assertThat(state.selectedId).isEqualTo(state.fields.single().id)
        assertThat(state.dirty).isTrue()
        assertThat(state.notice).isEqualTo(DesignNotice.Added(1))
    }

    @Test
    fun `a drag with a box tool draws the box it covers`() {
        val model = model()
        model.onAction(FormDesignerAction.SelectTool(DesignTool.CHECKBOX))
        model.onAction(FormDesignerAction.Dragged(200f, 300f, 214f, 314f))
        val draft = model.state.value.draft!!
        assertThat(draft.kind).isEqualTo(FormDesignKind.CHECKBOX)
        assertThat(draft.rect).isEqualTo(PdfRect(200f, 300f, 214f, 314f))
        assertThat(draft.onState).isEqualTo("Yes")
    }

    @Test
    fun `a drag too small to be a box is placed at the tool's default size`() {
        val model = model()
        model.onAction(FormDesignerAction.SelectTool(DesignTool.CHECKBOX))
        model.onAction(FormDesignerAction.Dragged(200f, 300f, 201f, 301f))
        assertThat(model.state.value.draft!!.rect).isEqualTo(PdfRect(200f, 300f, 214f, 314f))
    }

    @Test
    fun `a name left blank is refused, with the reason, and nothing is added`() {
        val model = model()
        model.onAction(FormDesignerAction.SelectTool(DesignTool.TEXT))
        model.onAction(FormDesignerAction.Tapped(100f, 100f))
        model.onAction(FormDesignerAction.EditDraft(model.state.value.draft!!.copy(name = "  ")))
        model.onAction(FormDesignerAction.ApplyDraft)
        assertThat(model.state.value.problems).containsExactly(FormDesignProblem.NAME_EMPTY)
        assertThat(api.session.calls).isEmpty()
    }

    @Test
    fun `a name another field uses is refused`() {
        api.session.put(widget(1, 0, "email", FormFieldType.TEXT, PdfRect(10f, 10f, 110f, 30f)))
        val model = model()
        model.onAction(FormDesignerAction.SelectTool(DesignTool.TEXT))
        model.onAction(FormDesignerAction.Tapped(100f, 100f))
        model.onAction(FormDesignerAction.EditDraft(model.state.value.draft!!.copy(name = "email")))
        model.onAction(FormDesignerAction.ApplyDraft)
        assertThat(model.state.value.problems).containsExactly(FormDesignProblem.NAME_TAKEN)
    }

    @Test
    fun `a length that is not a number is refused as a negative length`() {
        val model = model()
        model.onAction(FormDesignerAction.SelectTool(DesignTool.TEXT))
        model.onAction(FormDesignerAction.Tapped(100f, 100f))
        model.onAction(FormDesignerAction.EditDraft(model.state.value.draft!!.copy(maxLength = "many")))
        model.onAction(FormDesignerAction.ApplyDraft)
        assertThat(model.state.value.problems).containsExactly(FormDesignProblem.MAX_LENGTH_NEGATIVE)
    }

    @Test
    fun `a tap with the select tool opens the field under it, for editing`() {
        api.session.put(widget(1, 0, "Name", FormFieldType.TEXT, PdfRect(10f, 10f, 110f, 30f)))
        val model = model()
        model.onAction(FormDesignerAction.Tapped(50f, 20f))
        val state = model.state.value
        assertThat(state.selectedId).isEqualTo(1)
        assertThat(state.draft!!.name).isEqualTo("Name")
        model.onAction(FormDesignerAction.Tapped(500f, 500f))
        assertThat(model.state.value.selectedId).isNull()
    }

    @Test
    fun `a drag of a field with the select tool moves it by the drag`() {
        api.session.put(widget(1, 0, "Name", FormFieldType.TEXT, PdfRect(100f, 100f, 200f, 120f)))
        val model = model()
        model.onAction(FormDesignerAction.Dragged(150f, 110f, 170f, 130f))
        assertThat(api.session.calls).containsExactly("update:0:1:Name")
        assertThat(model.state.value.fields.single().rect).isEqualTo(PdfRect(120f, 120f, 220f, 140f))
        assertThat(model.state.value.selectedId).isEqualTo(1)
    }

    @Test
    fun `a drag that starts away from every field moves nothing`() {
        api.session.put(widget(1, 0, "Name", FormFieldType.TEXT, PdfRect(100f, 100f, 200f, 120f)))
        val model = model()
        model.onAction(FormDesignerAction.Dragged(500f, 500f, 520f, 520f))
        assertThat(api.session.calls).isEmpty()
    }

    @Test
    fun `an edit to an existing field saves it, and delete removes it`() {
        api.session.put(widget(1, 0, "Name", FormFieldType.TEXT, PdfRect(100f, 100f, 200f, 120f)))
        val model = model()
        model.onAction(FormDesignerAction.Tapped(150f, 110f))
        model.onAction(FormDesignerAction.EditDraft(model.state.value.draft!!.copy(tooltip = "Your name")))
        model.onAction(FormDesignerAction.ApplyDraft)
        assertThat(api.session.calls).containsExactly("update:0:1:Name")
        model.onAction(FormDesignerAction.DeleteSelected)
        val state = model.state.value
        assertThat(api.session.calls).containsExactly("update:0:1:Name", "delete:0:1").inOrder()
        assertThat(state.fields).isEmpty()
        assertThat(state.notice).isEqualTo(DesignNotice.Deleted)
        assertThat(state.draft).isNull()
    }

    @Test
    fun `cancelling the draft leaves the field and the file alone`() {
        val model = model()
        model.onAction(FormDesignerAction.SelectTool(DesignTool.TEXT))
        model.onAction(FormDesignerAction.Tapped(100f, 100f))
        model.onAction(FormDesignerAction.CancelDraft)
        assertThat(model.state.value.draft).isNull()
        assertThat(api.session.calls).isEmpty()
    }

    @Test
    fun `selecting a tool clears the selection and the draft`() {
        api.session.put(widget(1, 0, "Name", FormFieldType.TEXT, PdfRect(100f, 100f, 200f, 120f)))
        val model = model()
        model.onAction(FormDesignerAction.Tapped(150f, 110f))
        model.onAction(FormDesignerAction.SelectTool(DesignTool.LIST))
        assertThat(model.state.value.selectedId).isNull()
        assertThat(model.state.value.draft).isNull()
    }

    @Test
    fun `radio options drawn one by one become one group when it is finished`() {
        val model = model()
        model.onAction(FormDesignerAction.SelectTool(DesignTool.RADIO))
        model.onAction(FormDesignerAction.Dragged(10f, 10f, 30f, 30f))
        model.onAction(FormDesignerAction.Dragged(50f, 10f, 70f, 30f))
        assertThat(model.state.value.pendingOptions).hasSize(2)
        model.onAction(FormDesignerAction.FinishRadioGroup)
        val draft = model.state.value.draft!!
        assertThat(draft.kind).isEqualTo(FormDesignKind.RADIO_GROUP)
        assertThat(draft.name).isEqualTo("radio_group")

        model.onAction(FormDesignerAction.ApplyDraft)
        val state = model.state.value
        assertThat(api.session.calls).containsExactly("group:0:radio_group:2")
        assertThat(state.fields.map { it.name }).containsExactly("radio_group", "radio_group").inOrder()
        assertThat(state.pendingOptions).isEmpty()
        assertThat(state.draft!!.name).isEqualTo("radio_group")
        assertThat(state.notice).isEqualTo(DesignNotice.Added(2))
    }

    @Test
    fun `a single radio option cannot be finished as a group`() {
        val model = model()
        model.onAction(FormDesignerAction.SelectTool(DesignTool.RADIO))
        model.onAction(FormDesignerAction.Dragged(10f, 10f, 30f, 30f))
        model.onAction(FormDesignerAction.FinishRadioGroup)
        assertThat(model.state.value.draft).isNull()
    }

    @Test
    fun `save writes the changes and clears the unsaved mark, and a refused save says so`() {
        val model = model()
        model.onAction(FormDesignerAction.SelectTool(DesignTool.TEXT))
        model.onAction(FormDesignerAction.Tapped(100f, 100f))
        model.onAction(FormDesignerAction.ApplyDraft)
        model.onAction(FormDesignerAction.Save)
        assertThat(model.state.value.dirty).isFalse()
        assertThat(model.state.value.notice).isEqualTo(DesignNotice.Saved)

        api.session.saveResult = failedSave("form_design_save_failed")
        model.onAction(FormDesignerAction.Tapped(300f, 300f))
        model.onAction(FormDesignerAction.SelectTool(DesignTool.TEXT))
        model.onAction(FormDesignerAction.Tapped(300f, 300f))
        model.onAction(FormDesignerAction.ApplyDraft)
        model.onAction(FormDesignerAction.Save)
        assertThat(model.state.value.notice).isInstanceOf(DesignNotice.Failed::class.java)
        assertThat(model.state.value.dirty).isTrue()
    }

    @Test
    fun `discard closes the document and reopens it with the same password, dropping the changes`() {
        api.answer =
            { password -> if (password == "open") FormDesignOpenResult.Opened(api.session) else FormDesignOpenResult.PasswordRequired }
        val model = model()
        model.onAction(FormDesignerAction.Unlock("open"))
        model.onAction(FormDesignerAction.SelectTool(DesignTool.TEXT))
        model.onAction(FormDesignerAction.Tapped(100f, 100f))
        model.onAction(FormDesignerAction.ApplyDraft)
        assertThat(model.state.value.dirty).isTrue()
        model.onAction(FormDesignerAction.Discard)
        assertThat(api.session.closed).isTrue()
        assertThat(api.opened.last()).isEqualTo("open")
        assertThat(model.state.value.dirty).isFalse()
        assertThat(model.state.value.notice).isEqualTo(DesignNotice.Discarded)
    }

    @Test
    fun `going to another page shows its fields, and a page outside the document is ignored`() {
        api.session.put(
            widget(1, 0, "First", FormFieldType.TEXT, PdfRect(10f, 10f, 110f, 30f)),
            widget(2, 1, "Second", FormFieldType.TEXT, PdfRect(10f, 10f, 110f, 30f)),
        )
        val model = model()
        model.onAction(FormDesignerAction.GoToPage(1))
        assertThat(model.state.value.page).isEqualTo(1)
        assertThat(model.state.value.fields.map { it.name }).containsExactly("Second")
        model.onAction(FormDesignerAction.GoToPage(5))
        assertThat(model.state.value.page).isEqualTo(1)
    }

    @Test
    fun `the tab order sheet moves a field and saves the order as one change`() {
        api.session.put(
            widget(1, 0, "A", FormFieldType.TEXT, PdfRect(10f, 10f, 110f, 30f)),
            widget(2, 0, "B", FormFieldType.TEXT, PdfRect(10f, 40f, 110f, 60f)),
        )
        val model = model()
        model.onAction(FormDesignerAction.OpenSheet(DesignSheet.TAB_ORDER))
        assertThat(model.state.value.orderRows.map { it.name }).containsExactly("A", "B").inOrder()
        model.onAction(FormDesignerAction.MoveOrderRow(1, -1))
        model.onAction(FormDesignerAction.SaveOrder)
        assertThat(api.session.calls).containsExactly("tab:0:2,1")
        assertThat(model.state.value.sheet).isEqualTo(DesignSheet.NONE)
        assertThat(model.state.value.fields.map { it.name }).containsExactly("B", "A").inOrder()
        assertThat(model.state.value.notice).isEqualTo(DesignNotice.OrderSaved)
    }

    @Test
    fun `the tab order can be sorted by position on the page`() {
        api.session.put(
            widget(1, 0, "Lower", FormFieldType.TEXT, PdfRect(10f, 300f, 110f, 320f)),
            widget(2, 0, "Upper", FormFieldType.TEXT, PdfRect(10f, 40f, 110f, 60f)),
        )
        val model = model()
        model.onAction(FormDesignerAction.OpenSheet(DesignSheet.TAB_ORDER))
        model.onAction(FormDesignerAction.SortOrderByPosition)
        assertThat(model.state.value.orderRows.map { it.name }).containsExactly("Upper", "Lower").inOrder()
    }

    @Test
    fun `the calculation sheet lists only the calculated fields, in the form's order, and saves it`() {
        val calculated = { name: String, id: Int ->
            widget(id, 0, name, FormFieldType.TEXT, PdfRect(10f, 10f + id, 110f, 30f + id)).copy(
                scripts = app.openscanner.engine.pdf.form.FormFieldScripts(calculate = "AFSimple_Calculate(\"SUM\", \"x\");"),
            )
        }
        api.session.put(
            calculated("Total", 1),
            calculated("Tax", 2),
            widget(3, 0, "Plain", FormFieldType.TEXT, PdfRect(10f, 60f, 110f, 80f)),
        )
        api.session.calculation = listOf("Tax", "Total")
        val model = model()
        model.onAction(FormDesignerAction.OpenSheet(DesignSheet.CALCULATION))
        assertThat(model.state.value.orderRows.map { it.name }).containsExactly("Tax", "Total").inOrder()
        model.onAction(FormDesignerAction.SaveOrder)
        assertThat(api.session.calls).containsExactly("co:2,1")
    }

    @Test
    fun `finding fields proposes the blanks on the page, and adding them creates the chosen ones`() {
        val (codes, boxes) = layout("Name", 10f, 100f)
        val (underscores, underscoreBoxes) = layout("______", 40f, 100f)
        api.session.text = PdfPageText(codes + underscores, boxes + underscoreBoxes)
        val model = model()
        model.onAction(FormDesignerAction.Detect)
        model.awaitDetected()
        assertThat(model.state.value.sheet).isEqualTo(DesignSheet.PROPOSALS)
        assertThat(model.state.value.proposals.map { it.proposal.name }).containsExactly("name")
        assertThat(model.state.value.proposals.single().selected).isTrue()

        model.onAction(FormDesignerAction.AddProposals)
        assertThat(api.session.calls).containsExactly("create:0:name")
        assertThat(model.state.value.sheet).isEqualTo(DesignSheet.NONE)
        assertThat(model.state.value.notice).isEqualTo(DesignNotice.Added(1))
    }

    @Test
    fun `an unticked proposal is not added`() {
        val (codes, boxes) = layout("Name", 10f, 100f)
        val (underscores, underscoreBoxes) = layout("______", 40f, 100f)
        api.session.text = PdfPageText(codes + underscores, boxes + underscoreBoxes)
        val model = model()
        model.onAction(FormDesignerAction.Detect)
        model.awaitDetected()
        model.onAction(FormDesignerAction.SetProposal(0, selected = false))
        model.onAction(FormDesignerAction.AddProposals)
        assertThat(api.session.calls).isEmpty()
    }

    @Test
    fun `a page with nothing to propose opens no sheet and says so`() {
        val model = model()
        model.onAction(FormDesignerAction.Detect)
        model.awaitDetected()
        assertThat(model.state.value.sheet).isEqualTo(DesignSheet.NONE)
        assertThat(model.state.value.notice).isEqualTo(DesignNotice.NothingFound)
    }

    @Test
    fun `a proposed box over a drawn rectangle is found as a check box`() {
        api.session.boxes = listOf(PdfDrawnBox(PdfRect(100f, 100f, 112f, 112f), DrawnBoxKind.RECTANGLE))
        val (codes, boxes) = layout("Agree", 116f, 100f)
        api.session.text = PdfPageText(codes, boxes)
        val model = model()
        model.onAction(FormDesignerAction.Detect)
        model.awaitDetected()
        assertThat(model.state.value.proposals.single().proposal.kind).isEqualTo(FormDesignKind.CHECKBOX)
    }

    @Test
    fun `an import fills the matching fields, and counts the names the form does not have`() {
        api.session.put(widget(1, 0, "Name", FormFieldType.TEXT, PdfRect(10f, 10f, 110f, 30f)))
        val bytes = FdfFormat.write(listOf(FormDataEntry("Name", listOf("Ada")), FormDataEntry("Ghost", listOf("x"))))
        val model = model()
        model.onAction(FormDesignerAction.Import(ByteArrayInputStream(bytes)))
        model.awaitIdle()
        assertThat(api.session.calls).containsExactly("text:1:Ada")
        assertThat(model.state.value.notice).isEqualTo(DesignNotice.Imported(applied = 1, unmatched = 1))
    }

    @Test
    fun `an import of a file that is not form data says so, and changes nothing`() {
        val model = model()
        model.onAction(FormDesignerAction.Import(ByteArrayInputStream("not form data".toByteArray())))
        model.awaitIdle()
        assertThat(model.state.value.notice).isEqualTo(DesignNotice.ImportInvalid)
        assertThat(api.session.calls).isEmpty()
    }

    @Test
    fun `an XFDF file is read as XFDF, because its content begins with a tag`() {
        api.session.put(widget(1, 0, "Name", FormFieldType.TEXT, PdfRect(10f, 10f, 110f, 30f)))
        val xml = """<?xml version="1.0"?><xfdf><fields><field name="Name"><value>Grace</value></field></fields></xfdf>"""
        val model = model()
        model.onAction(FormDesignerAction.Import(ByteArrayInputStream(xml.toByteArray())))
        model.awaitIdle()
        assertThat(api.session.calls).containsExactly("text:1:Grace")
    }

    @Test
    fun `an export writes the form's data as FDF`() {
        api.session.put(widget(1, 0, "Name", FormFieldType.TEXT, PdfRect(10f, 10f, 110f, 30f), value = "Ada"))
        val output = ByteArrayOutputStream()
        val model = model()
        model.onAction(FormDesignerAction.Export(output, xfdf = false))
        model.awaitIdle()
        val text = String(output.toByteArray(), Charsets.ISO_8859_1)
        assertThat(text).startsWith("%FDF")
        assertThat(text).contains("/T (Name)")
        assertThat(model.state.value.notice).isEqualTo(DesignNotice.Exported)
    }

    @Test
    fun `dismissing a notice clears it`() {
        val model = model()
        model.onAction(FormDesignerAction.Detect)
        model.awaitDetected()
        assertThat(model.state.value.notice).isNotNull()
        model.onAction(FormDesignerAction.DismissNotice)
        assertThat(model.state.value.notice).isNull()
    }

    @Test
    fun `a field with options takes its options one per line, and drops the blank lines`() {
        val model = model()
        model.onAction(FormDesignerAction.SelectTool(DesignTool.COMBO))
        model.onAction(FormDesignerAction.Tapped(100f, 100f))
        model.onAction(FormDesignerAction.EditDraft(model.state.value.draft!!.copy(options = "Red\n\n Blue \n")))
        val spec = model.state.value.draft!!.spec()
        assertThat(spec.options).containsExactly(FormFieldOption("Red", "Red"), FormFieldOption("Blue", "Blue")).inOrder()
    }

    @Test
    fun `deleting a radio group takes every box of the group, not only the one that was tapped`() {
        val model = model()
        model.onAction(FormDesignerAction.SelectTool(DesignTool.RADIO))
        model.onAction(FormDesignerAction.Dragged(10f, 10f, 30f, 30f))
        model.onAction(FormDesignerAction.Dragged(50f, 10f, 70f, 30f))
        model.onAction(FormDesignerAction.FinishRadioGroup)
        model.onAction(FormDesignerAction.ApplyDraft)
        model.onAction(FormDesignerAction.SelectTool(DesignTool.SELECT))
        model.onAction(FormDesignerAction.Tapped(15f, 15f))
        assertThat(model.state.value.draft!!.kind).isEqualTo(FormDesignKind.RADIO_GROUP)

        model.onAction(FormDesignerAction.DeleteSelected)
        assertThat(api.session.calls).containsExactly("group:0:radio_group:2", "delete:0:101", "delete:0:102").inOrder()
        assertThat(model.state.value.fields).isEmpty()
        assertThat(model.state.value.notice).isEqualTo(DesignNotice.Deleted)
    }

    @Test
    fun `a failure the form raises while a change is applied is said, and the screen is not left busy`() {
        api.session.put(widget(1, 0, "Name", FormFieldType.TEXT, PdfRect(10f, 10f, 110f, 30f)))
        val model = model()
        model.onAction(FormDesignerAction.SelectField(1))
        api.session.throwOnUpdate = true
        model.onAction(FormDesignerAction.EditDraft(model.state.value.draft!!.copy(name = "Other")))
        model.onAction(FormDesignerAction.ApplyDraft)
        val state = model.state.value
        assertThat(state.busy).isFalse()
        assertThat(state.notice).isInstanceOf(DesignNotice.Failed::class.java)
        assertThat(state.fields.map { it.name }).containsExactly("Name")
    }

    @Test
    fun `moving one box of a radio group and undoing it gives back that box, not the first box of the group`() {
        val model = model()
        model.onAction(FormDesignerAction.SelectTool(DesignTool.RADIO))
        model.onAction(FormDesignerAction.Dragged(10f, 10f, 30f, 30f))
        model.onAction(FormDesignerAction.Dragged(50f, 10f, 70f, 30f))
        model.onAction(FormDesignerAction.FinishRadioGroup)
        model.onAction(FormDesignerAction.ApplyDraft)
        model.onAction(FormDesignerAction.SelectTool(DesignTool.SELECT))
        val leftBox = model.state.value.fields.first { it.rect.left == 10f }
        val second = model.state.value.fields.first { it.rect.left == 50f }

        model.onAction(FormDesignerAction.NudgeField(second.id, 20f, 0f))
        assertThat(api.session.fieldsByPage.values.flatten().first { it.id == second.id }.rect.left).isEqualTo(70f)

        model.onAction(FormDesignerAction.Undo)
        val after = api.session.fieldsByPage.values.flatten()
        assertThat(after.first { it.id == second.id }.rect).isEqualTo(PdfRect(50f, 10f, 70f, 30f))
        assertThat(after.first { it.id == leftBox.id }.rect).isEqualTo(PdfRect(10f, 10f, 30f, 30f))
    }

    @Test
    fun `radio boxes drawn but not finished are asked about before the page changes, and dropped only when the person says so`() {
        val model = model()
        model.onAction(FormDesignerAction.SelectTool(DesignTool.RADIO))
        model.onAction(FormDesignerAction.Dragged(10f, 10f, 30f, 30f))
        model.onAction(FormDesignerAction.GoToPage(1))
        assertThat(model.state.value.page).isEqualTo(0)
        assertThat(model.state.value.leaving).isEqualTo(FormDesignerAction.GoToPage(1))
        assertThat(model.state.value.pendingOptions).hasSize(1)

        model.onAction(FormDesignerAction.LeaveAnyway)
        assertThat(model.state.value.page).isEqualTo(1)
        assertThat(model.state.value.pendingOptions).isEmpty()
    }

    @Test
    fun `an XFDF file saved with a byte-order mark is still read as XFDF`() {
        api.session.put(widget(1, 0, "Name", FormFieldType.TEXT, PdfRect(10f, 10f, 110f, 30f)))
        val xml = """<?xml version="1.0"?><xfdf><fields><field name="Name"><value>Grace</value></field></fields></xfdf>"""
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + xml.toByteArray(Charsets.UTF_8)
        val model = model()
        model.onAction(FormDesignerAction.Import(ByteArrayInputStream(bytes)))
        model.awaitIdle()
        assertThat(api.session.calls).containsExactly("text:1:Grace")
        assertThat(model.state.value.notice).isEqualTo(DesignNotice.Imported(applied = 1, unmatched = 0))
    }

    @Test
    fun `a value the form does not offer is counted as skipped, so the notice can say it was left out`() {
        api.session.put(
            widget(1, 0, "colour", FormFieldType.COMBO_BOX, PdfRect(10f, 10f, 110f, 30f))
                .copy(options = listOf(FormFieldOption("Red", "Red"))),
        )
        val bytes = FdfFormat.write(listOf(FormDataEntry("colour", listOf("Green"))))
        val model = model()
        model.onAction(FormDesignerAction.Import(ByteArrayInputStream(bytes)))
        model.awaitIdle()
        assertThat(api.session.calls).isEmpty()
        assertThat(model.state.value.notice).isEqualTo(DesignNotice.Imported(applied = 0, unmatched = 0, skipped = 1))
    }

    @Test
    fun `an import larger than any form's data is refused, and nothing is read from it`() {
        val model = model()
        model.onAction(FormDesignerAction.Import(ByteArrayInputStream(ByteArray(8 * 1024 * 1024 + 1))))
        model.awaitIdle()
        assertThat(model.state.value.notice).isEqualTo(DesignNotice.ImportInvalid)
        assertThat(api.session.calls).isEmpty()
    }

    @Test
    fun `a file the provider will not open is said so, for either direction, and nothing is written`() {
        val model = model()
        model.onAction(FormDesignerAction.ImportUnreadable)
        assertThat(model.state.value.notice).isEqualTo(DesignNotice.ImportInvalid)
        model.onAction(FormDesignerAction.ExportUnwritable)
        assertThat(model.state.value.notice).isEqualTo(DesignNotice.ExportFailed)
        assertThat(api.session.calls).isEmpty()
    }

    @Test
    fun `a stream handed over while no document is open is closed, not left open`() {
        api.answer = { FormDesignOpenResult.PasswordRequired }
        val model = model()
        val input = object : ByteArrayInputStream("x".toByteArray()) {
            var closed = false

            override fun close() {
                closed = true
                super.close()
            }
        }
        model.onAction(FormDesignerAction.Import(input))
        assertThat(input.closed).isTrue()

        val output = object : ByteArrayOutputStream() {
            var closed = false

            override fun close() {
                closed = true
                super.close()
            }
        }
        model.onAction(FormDesignerAction.Export(output, xfdf = false))
        assertThat(output.closed).isTrue()
    }

    @Test
    fun `a draft the session restored is said so, and the designer is dirty until it is saved`() {
        api.session.restoredDraft = true
        val model = model()

        assertThat(model.state.value.notice).isEqualTo(DesignNotice.DraftRestored)
        assertThat(model.state.value.dirty).isTrue()
        model.onAction(FormDesignerAction.Save)
        assertThat(model.state.value.dirty).isFalse()
    }

    @Test
    fun `a draft that was dropped because the file changed is said so, and the designer starts clean`() {
        api.session.droppedDraft = true
        val model = model()

        assertThat(model.state.value.notice).isEqualTo(DesignNotice.DraftDropped)
        assertThat(model.state.value.dirty).isFalse()
    }

    @Test
    fun `a file opened with no draft says nothing about one`() {
        val model = model()

        assertThat(model.state.value.notice).isNull()
        assertThat(model.state.value.dirty).isFalse()
    }

    @Test
    fun `the screen stopping keeps the unsaved changes in the working copy`() {
        val model = model()
        model.onAction(FormDesignerAction.KeepDraft)

        assertThat(api.session.keeps).isEqualTo(1)
        assertThat(api.session.calls).doesNotContain("save")
    }

    @Test
    fun `the sort by position reads a row left to right, though its fields' tops differ a little`() {
        api.session.put(
            widget(1, 0, "Right", FormFieldType.TEXT, PdfRect(200f, 100f, 300f, 120f)),
            widget(2, 0, "Left", FormFieldType.TEXT, PdfRect(10f, 101f, 110f, 121f)),
        )
        val model = model()
        model.onAction(FormDesignerAction.OpenSheet(DesignSheet.TAB_ORDER))
        model.onAction(FormDesignerAction.SortOrderByPosition)
        assertThat(model.state.value.orderRows.map { it.name }).containsExactly("Left", "Right").inOrder()
    }

    @Test
    fun `tapping another field while the panel holds an unapplied name asks first, and keeps the name until the person decides`() {
        api.session.put(
            widget(1, 0, "Name", FormFieldType.TEXT, PdfRect(10f, 10f, 110f, 30f)),
            widget(2, 0, "Email", FormFieldType.TEXT, PdfRect(10f, 50f, 110f, 70f)),
        )
        val model = model()
        model.onAction(FormDesignerAction.Tapped(50f, 20f))
        model.onAction(FormDesignerAction.EditDraft(model.state.value.draft!!.copy(name = "Renamed")))

        model.onAction(FormDesignerAction.Tapped(50f, 60f))
        assertThat(model.state.value.leaving).isEqualTo(FormDesignerAction.Tapped(50f, 60f))
        assertThat(model.state.value.selectedId).isEqualTo(1)
        assertThat(model.state.value.draft!!.name).isEqualTo("Renamed")

        model.onAction(FormDesignerAction.KeepEditing)
        assertThat(model.state.value.leaving).isNull()
        assertThat(model.state.value.draft!!.name).isEqualTo("Renamed")

        model.onAction(FormDesignerAction.Tapped(50f, 60f))
        model.onAction(FormDesignerAction.LeaveAnyway)
        assertThat(model.state.value.selectedId).isEqualTo(2)
        assertThat(model.state.value.draft!!.name).isEqualTo("Email")
    }

    @Test
    fun `placing a second radio box keeps the boxes being made, and does not ask`() {
        val model = model()
        model.onAction(FormDesignerAction.SelectTool(DesignTool.RADIO))
        model.onAction(FormDesignerAction.Dragged(10f, 10f, 30f, 30f))
        model.onAction(FormDesignerAction.Dragged(50f, 10f, 70f, 30f))
        assertThat(model.state.value.leaving).isNull()
        assertThat(model.state.value.pendingOptions).hasSize(2)
    }

    @Test
    fun `a new field typed but not applied counts as a change, and so do radio boxes not yet made`() {
        val typed = FormDesignerUiState(draft = FieldDraft.new(DesignTool.TEXT, 0, PdfRect(0f, 0f, 100f, 20f), "Name1"))
        assertThat(typed.hasUnappliedChange()).isTrue()
        assertThat(FormDesignerUiState().hasUnappliedChange()).isFalse()
        assertThat(FormDesignerUiState(pendingOptions = listOf(PdfRect(0f, 0f, 10f, 10f))).hasUnappliedChange()).isTrue()
    }

    private companion object {
        const val WAIT_STEPS: Int = 500
        const val WAIT_STEP_MS: Long = 10L
    }
}
