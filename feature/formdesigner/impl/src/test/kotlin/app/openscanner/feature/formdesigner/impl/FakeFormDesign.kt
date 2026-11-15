// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.formdesigner.impl

import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.domain.pdf.FormDesignApi
import app.openscanner.core.domain.pdf.FormDesignOpenResult
import app.openscanner.core.domain.pdf.FormDesignSession
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.form.FormDesignKind
import app.openscanner.engine.pdf.form.FormFieldSpec
import app.openscanner.engine.pdf.form.FormRadioOption
import app.openscanner.engine.pdf.form.PdfDrawnBox
import app.openscanner.engine.pdf.form.PdfFormField
import app.openscanner.engine.pdf.form.FormFieldType
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.RenderedTile

/** A widget as a test describes it: an id, the page it sits on, its name, its type and its box. */
internal fun widget(id: Int, page: Int, name: String, type: FormFieldType, rect: PdfRect, value: String = ""): PdfFormField =
    PdfFormField(id = id, page = page, name = name, type = type, rect = rect, value = value)

internal fun typeOf(kind: FormDesignKind): FormFieldType = when (kind) {
    FormDesignKind.TEXT -> FormFieldType.TEXT
    FormDesignKind.CHECKBOX -> FormFieldType.CHECKBOX
    FormDesignKind.RADIO_GROUP -> FormFieldType.RADIO
    FormDesignKind.COMBO_BOX -> FormFieldType.COMBO_BOX
    FormDesignKind.LIST_BOX -> FormFieldType.LIST_BOX
    FormDesignKind.PUSH_BUTTON -> FormFieldType.BUTTON
    FormDesignKind.SIGNATURE -> FormFieldType.SIGNATURE
}

/**
 * A form session in memory: its fields per page, the calls the screen made (in order), and the save and close it was asked for. Ids are
 * handed out from 100, and every change marks the session dirty until it is saved.
 */
internal class FakeFormDesignSession(
    override val title: String = "Application",
    override val pageCount: Int = 2,
) : FormDesignSession {
    val fieldsByPage = HashMap<Int, MutableList<PdfFormField>>()
    val calls = mutableListOf<String>()
    var calculation: List<String> = emptyList()
    var text: PdfPageText = PdfPageText.EMPTY
    var boxes: List<PdfDrawnBox> = emptyList()
    var saveResult: OsResult<Unit> = OsResult.success(Unit)
    var failCreates = false

    /** When set, a field update throws, as a form engine that trips over a file does. */
    var throwOnUpdate = false
    var closed = false
    override var restoredDraft: Boolean = false
    override var droppedDraft: Boolean = false

    /** How many times the screen asked for the unsaved changes to be kept in the working copy. */
    var keeps = 0
    private var dirty = false
    private var nextId = 100

    fun put(vararg fields: PdfFormField) {
        for (field in fields) fieldsByPage.getOrPut(field.page) { mutableListOf() }.add(field)
    }

    private fun pageFields(index: Int): MutableList<PdfFormField> = fieldsByPage.getOrPut(index) { mutableListOf() }

    override suspend fun pageSize(page: Int): PdfSize = PdfSize(612f, 792f)

    override suspend fun renderPage(page: Int, widthPx: Int): RenderedTile? = RenderedTile(2, 2, ByteArray(2 * 2 * 4) { 0x80.toByte() })

    override suspend fun pageText(page: Int): PdfPageText = text

    override suspend fun drawnBoxes(page: Int): List<PdfDrawnBox> = boxes

    override suspend fun fields(page: Int): List<PdfFormField> = pageFields(page).toList()

    override suspend fun allFields(): List<PdfFormField> = (0 until pageCount).flatMap { fields(it) }

    override suspend fun calculationOrder(): List<String> = calculation

    override suspend fun createField(page: Int, spec: FormFieldSpec): Int {
        if (failCreates) return 0
        val id = nextId++
        pageFields(page).add(widget(id, page, spec.name, typeOf(spec.kind), spec.rect, value = spec.defaultValue))
        dirty = true
        calls += "create:$page:${spec.name}"
        return id
    }

    override suspend fun createRadioGroup(page: Int, name: String, tooltip: String, flags: Int, options: List<FormRadioOption>): Int {
        val group = nextId++
        for (option in options) pageFields(page).add(widget(nextId++, page, name, FormFieldType.RADIO, option.rect))
        dirty = true
        calls += "group:$page:$name:${options.size}"
        return group
    }

    override suspend fun updateField(page: Int, id: Int, spec: FormFieldSpec): Boolean {
        if (throwOnUpdate) throw IllegalStateException("the form refused the change")
        val list = pageFields(page)
        val index = list.indexOfFirst { it.id == id }
        if (index < 0) return false
        list[index] = list[index].copy(name = spec.name, rect = spec.rect, tooltip = spec.tooltip, maxLength = spec.maxLength)
        dirty = true
        calls += "update:$page:$id:${spec.name}"
        return true
    }

    override suspend fun deleteField(page: Int, id: Int): Boolean {
        val removed = pageFields(page).removeAll { it.id == id }
        if (removed) {
            dirty = true
            calls += "delete:$page:$id"
        }
        return removed
    }

    override suspend fun setTabOrder(page: Int, ids: List<Int>): Boolean {
        val list = pageFields(page)
        val ordered = ids.mapNotNull { id -> list.firstOrNull { it.id == id } }
        val rest = list.filter { it.id !in ids }
        list.clear()
        list.addAll(ordered + rest)
        calls += "tab:$page:${ids.joinToString(",")}"
        return true
    }

    override suspend fun setCalculationOrder(ids: List<Int>): Boolean {
        calls += "co:${ids.joinToString(",")}"
        return true
    }

    override suspend fun setText(page: Int, id: Int, text: String): Boolean {
        dirty = true
        calls += "text:$id:$text"
        return true
    }

    override suspend fun setChoice(page: Int, id: Int, values: List<String>): Boolean {
        dirty = true
        calls += "choice:$id:${values.joinToString("|")}"
        return true
    }

    override suspend fun setChecked(page: Int, id: Int, checked: Boolean): Boolean {
        dirty = true
        calls += "checked:$id:$checked"
        return true
    }

    override suspend fun hasUnsavedChanges(): Boolean = dirty

    override suspend fun save(): OsResult<Unit> {
        if (saveResult.isSuccess) dirty = false
        calls += "save"
        return saveResult
    }

    override suspend fun keepDraft(): Boolean {
        keeps++
        return true
    }

    override suspend fun close() {
        closed = true
    }
}

/** The document opener a test controls: [answer] decides what each open gives, and every password it was asked with is kept. */
internal class FakeFormDesignApi(val session: FakeFormDesignSession = FakeFormDesignSession()) : FormDesignApi {
    val opened = mutableListOf<String?>()
    var answer: (String?) -> FormDesignOpenResult = { FormDesignOpenResult.Opened(session) }

    override suspend fun open(documentId: DocumentId, password: String?): FormDesignOpenResult {
        opened += password
        return answer(password)
    }
}

/** A failure the domain reports, for a save that the file did not take. */
internal fun failedSave(reasonKey: String): OsResult<Unit> = OsResult.failure(OsError.Failed(reasonKey))
