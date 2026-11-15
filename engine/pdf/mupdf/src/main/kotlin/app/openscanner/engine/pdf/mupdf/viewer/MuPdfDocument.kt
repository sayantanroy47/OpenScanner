// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf.viewer

import app.openscanner.core.common.EngineMemory
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfAnnotationDocument
import app.openscanner.engine.pdf.annot.PdfAnnotationException
import app.openscanner.engine.pdf.annot.PdfTextQuads
import app.openscanner.engine.pdf.cache.BudgetCache
import app.openscanner.engine.pdf.viewer.PdfAdvancedDocument
import app.openscanner.engine.pdf.viewer.PdfAttachment
import app.openscanner.engine.pdf.form.FormDesignKind
import app.openscanner.engine.pdf.form.FormFieldOption
import app.openscanner.engine.pdf.form.FormFieldScripts
import app.openscanner.engine.pdf.form.FormFieldSpec
import app.openscanner.engine.pdf.form.FormRadioOption
import app.openscanner.engine.pdf.form.PdfDrawnBox
import app.openscanner.engine.pdf.form.PdfFormDesignDocument
import app.openscanner.engine.pdf.form.PdfFormDocument
import app.openscanner.engine.pdf.form.PdfFormField
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfInspection
import app.openscanner.engine.pdf.viewer.PdfLayer
import app.openscanner.engine.pdf.viewer.PdfLink
import app.openscanner.engine.pdf.viewer.PdfPageUsage
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.PdfSource
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One open PDF, owned by a single-threaded actor (M3 3.1, ARD §10 "document actor").
 *
 * MuPDF's context and document are not thread-safe, so every native call for this document runs on [actor], a dispatcher
 * with parallelism one: calls are serialised in the order they were made, and never overlap. The actor also owns the display
 * lists, which are recorded once per page and drawn from for every tile of that page.
 *
 * Cancellation is the part a single thread cannot give for free. A render is one long native call, so cancelling the caller
 * does not interrupt it on its own; the render's cookie is aborted instead, and MuPDF returns early. A render still queued
 * behind others is skipped before it starts. Either way the caller gets [CancellationException].
 */
internal class MuPdfDocument private constructor(
    private val native: PdfNative,
    private val handle: Long,
    private val actor: CoroutineDispatcher,
    override val pageCount: Int,
    private val tools: PdfNativeTools,
    private val annots: PdfAnnotNative,
    /** The file the document was opened from by path; an incremental save appends to it (M3 3.3, M4 4.4). Null for a descriptor. */
    private val path: String?,
    private val forms: PdfFormNative,
) : PdfDocument, PdfAdvancedDocument, PdfAnnotationDocument, PdfFormDocument, PdfFormDesignDocument, EngineMemory.Releasable {
    /** Runs memory-pressure releases on [actor], so they never overlap a native call. Cancelled when the document closes. */
    private val trimScope = CoroutineScope(SupervisorJob() + actor)

    /** Registered with the app's memory registry while the document is open, so a trim reaches it (ARD 9, 12.5). */
    private var registration: EngineMemory.Registration? = null

    /** Actor-confined: the size of each page once read. */
    private val sizes = arrayOfNulls<PdfSize>(pageCount)

    /**
     * Actor-confined: the display list of each recently drawn page, least recently used dropped first. The budget is in bytes, as the
     * native side measures each list, so sixteen map or CAD pages of tens of megabytes each are not all kept (R06b-012). Each list
     * weighs at least a sixteenth of the budget, so small lists are still kept sixteen at most, and at most the whole budget, so the
     * list a tile is being drawn from is always kept.
     */
    private val lists = BudgetCache<Int, RecordedList>(
        budget = DISPLAY_LIST_BUDGET_BYTES,
        sizeOf = { it.bytes.coerceIn(DISPLAY_LIST_BUDGET_BYTES / DISPLAY_LIST_MAX_COUNT, DISPLAY_LIST_BUDGET_BYTES) },
        onEvict = { _, list -> native.dropDisplayList(handle, list.pointer) },
    )

    /** The cookies of renders in flight, so [close] can stop them rather than wait for them. */
    private val renders: MutableSet<RenderCookie> = ConcurrentHashMap.newKeySet()

    @Volatile
    private var closed = false

    /** Set by the first [close] only, so two closers on different threads cannot both reach the native close. */
    private val closing = AtomicBoolean(false)

    /**
     * Actor-confined: true once [flattenInto] has baked the widgets into this open document. The baked state must never be
     * written back into the original (a failed flatten would otherwise strip its fields on the next save), so saves refuse.
     */
    private var baked = false

    /**
     * True on a thread while it runs a block of this document's actor, so a deferred attachment read there reads directly instead of
     * queuing behind itself (which would never return).
     */
    private val onActorThread = ThreadLocal<Boolean?>()

    /** Actor-confined: the annotations whose attachment bytes were left out of a listing, which a removal must read first. */
    private val handedOut = HashSet<AnnotationKey>()

    /** The bytes of attachments removed from the document, kept for the annotations callers still hold (undo of a removal). */
    private val removedAttachments = ConcurrentHashMap<AnnotationKey, ByteArray>()

    /** Actor-confined: true once an attachment was deleted in memory and not yet written in full. */
    private var removedBytes = false

    /** Actor-confined: true once the file was written again in full; the open document is then behind the file and must be reopened. */
    private var replaced = false

    override suspend fun pageSize(index: Int): PdfSize {
        checkPage(index)
        return onActor { sizes[index] ?: readSize(index).also { sizes[index] = it } }
    }

    override suspend fun pageLabel(index: Int): String {
        checkPage(index)
        return onActor { native.pageLabel(handle, index).ifBlank { (index + 1).toString() } }
    }

    override suspend fun outline(): List<PdfOutlineItem> = onActor {
        PdfNativeMapping.outline(native.outline(handle))
    }

    override suspend fun links(index: Int): List<PdfLink> {
        checkPage(index)
        return onActor { PdfNativeMapping.links(native.links(handle, index)) }
    }

    override suspend fun pageText(index: Int): PdfPageText {
        checkPage(index)
        return onActor { PdfNativeMapping.pageText(native.pageText(handle, index)) }
    }

    override suspend fun inspection(): PdfInspection = onActor {
        val attachments = PdfToolsMapping.attachments(tools.attachments(handle))
        val fonts = PdfToolsMapping.fonts(tools.fonts(handle))
        PdfToolsMapping.inspection(tools.inspection(handle), fonts, attachments)
    }

    override suspend fun layers(): List<PdfLayer> = onActor { PdfToolsMapping.layers(tools.layers(handle)) }

    override suspend fun setLayerVisible(index: Int, visible: Boolean) {
        onActor {
            tools.setLayerEnabled(handle, index, visible)
            // Display lists record the visible layers when they are made, so the ones kept are stale now.
            lists.clear()
        }
    }

    override suspend fun attachments(): List<PdfAttachment> = onActor {
        PdfToolsMapping.attachments(tools.attachments(handle))
    }

    override suspend fun attachmentBytes(index: Int): ByteArray? = onActor { tools.attachmentBytes(handle, index) }

    override suspend fun addAttachment(name: String, mimeType: String, bytes: ByteArray): Boolean =
        onActor { tools.addAttachment(handle, name, mimeType, bytes) }

    override suspend fun deleteAttachment(index: Int): Boolean = onActor {
        val deleted = tools.deleteAttachment(handle, index)
        if (deleted) removedBytes = true
        deleted
    }

    /**
     * Saves the edits into the file. A deleted attachment's bytes would stay in the file's earlier revision after an incremental save, so
     * after a deletion the saved file is then written again in full, with the unused objects collected (R05-011). After that rewrite the
     * open document no longer matches the file on disk, so it refuses further saves until it is reopened.
     */
    override suspend fun saveEditsInPlace(): Boolean = onActor {
        val file = path ?: return@onActor false
        if (baked || replaced) return@onActor false
        if (!tools.saveIncremental(handle, file)) return@onActor false
        if (!removedBytes) return@onActor true
        val rewritten = tools.rewriteInFull(file)
        if (rewritten) {
            replaced = true
            removedBytes = false
        }
        rewritten
    }

    override suspend fun pageUsage(index: Int): PdfPageUsage {
        checkPage(index)
        return onActor { PdfToolsMapping.pageUsage(index, tools.pageUsage(handle, index)) }
    }

    override suspend fun annotations(page: Int): List<PdfAnnotation> {
        checkPage(page)
        // The listing leaves out the bytes of attachments; each one is read when it is first asked for (R05-017).
        return onActor {
            PdfAnnotationCodec.decode(annots.annotationsWithoutAttachments(handle, page), page) { id ->
                handedOut += AnnotationKey(page, id)
                val load: () -> ByteArray? = { attachmentBytesOf(page, id) }
                load
            }
        }
    }

    override suspend fun attachmentBytes(annotation: PdfAnnotation): ByteArray? {
        val attachment = annotation.attachment ?: return null
        if (attachment.isLoaded || annotation.id == 0) return attachment.bytes.takeIf { it.isNotEmpty() }
        checkPage(annotation.page)
        val read = onActor { readAttachment(annotation.page, annotation.id) }
        return read?.takeIf { it.isNotEmpty() } ?: attachment.bytes.takeIf { it.isNotEmpty() }
    }

    /**
     * The bytes of attachment [id] on [page], for a [app.openscanner.engine.pdf.annot.PdfAttachment.deferred] read from this document.
     * On the actor they are read straight away; from any other thread the read is queued on the actor and waited for, so no native
     * call for the document ever runs off it. Null when they cannot be read, or the document is closed.
     */
    private fun attachmentBytesOf(page: Int, id: Int): ByteArray? {
        if (onActorThread.get() == true) return readAttachment(page, id)
        if (closed) return removedAttachments[AnnotationKey(page, id)]
        return try {
            runBlocking { onActor { readAttachment(page, id) } }
        } catch (_: CancellationException) {
            null
        }
    }

    /** Actor-confined: the attachment's bytes, from the copy kept when it was removed or from the document. */
    private fun readAttachment(page: Int, id: Int): ByteArray? =
        removedAttachments[AnnotationKey(page, id)] ?: annots.attachmentOf(handle, page, id)?.takeIf { it.isNotEmpty() }

    override suspend fun add(annotation: PdfAnnotation): PdfAnnotation {
        checkPage(annotation.page)
        return onActor {
            val id = annots.create(handle, annotation.page, annotation.kind.pdfType)
            if (id == 0) throw PdfAnnotationException(native.lastError(handle))
            val written = annotation.withId(id)
            val applied = annots.apply(handle, annotation.page, PdfAnnotationCodec.encode(written))
            if (!applied) {
                // A new annotation that was not stated is taken away again, so the page is as it was.
                annots.remove(handle, annotation.page, id)
                changed(annotation.page)
                throw PdfAnnotationException(native.lastError(handle))
            }
            changed(annotation.page)
            written
        }
    }

    override suspend fun update(annotation: PdfAnnotation): Boolean {
        checkPage(annotation.page)
        return onActor {
            val applied = annots.apply(handle, annotation.page, PdfAnnotationCodec.encode(annotation))
            // A refused write can still have changed the page: the geometry is stated before the review part is refused (A7b-X02).
            // The page's display list is dropped either way, so no tile is drawn from a state the document no longer has.
            changed(annotation.page)
            applied
        }
    }

    override suspend fun remove(page: Int, id: Int): Boolean {
        checkPage(page)
        return onActor {
            // An attachment whose bytes were left out of the listing is read before it goes, so the annotation the caller holds (to
            // undo the removal) still has its audio once the document no longer does.
            val key = AnnotationKey(page, id)
            if (key in handedOut && !removedAttachments.containsKey(key)) {
                annots.attachmentOf(handle, page, id)?.takeIf { it.isNotEmpty() }?.let { removedAttachments[key] = it }
            }
            val removed = annots.remove(handle, page, id)
            if (removed) changed(page) else removedAttachments.remove(key)
            removed
        }
    }

    /**
     * Flattens every annotation into its page (FR-ANN-012). Every page's content may change, so every recorded display list is
     * dropped, whether the native side flattened all of the annotations, some of them, or refused: the next tile of each page is
     * recorded from what the document now holds.
     */
    override suspend fun flatten(): Boolean = onActor {
        val flattened = annots.flatten(handle)
        lists.clear()
        if (flattened < 0) throw PdfAnnotationException(native.lastError(handle))
        flattened > 0
    }

    override suspend fun textQuads(page: Int): PdfTextQuads {
        checkPage(page)
        return onActor { PdfAnnotationCodec.decodeQuads(annots.textQuads(handle, page)) }
    }

    override suspend fun fields(page: Int): List<PdfFormField> {
        checkPage(page)
        return onActor { PdfFormCodec.decode(forms.widgets(handle, page), page) }
    }

    override suspend fun setText(page: Int, id: Int, text: String): Boolean {
        checkPage(page)
        return onActor {
            val written = forms.setText(handle, page, id, text.toByteArray(Charsets.UTF_8))
            if (written) changed(page)
            written
        }
    }

    override suspend fun setChoice(page: Int, id: Int, values: List<String>): Boolean {
        checkPage(page)
        return onActor {
            val written = forms.setChoice(handle, page, id, Array(values.size) { values[it].toByteArray(Charsets.UTF_8) })
            if (written) changed(page)
            written
        }
    }

    override suspend fun setChecked(page: Int, id: Int, checked: Boolean): Boolean {
        checkPage(page)
        return onActor {
            val written = forms.setChecked(handle, page, id, checked)
            if (written) changed(page)
            written
        }
    }

    override suspend fun calculationOrder(): List<String> = onActor { PdfFormCodec.calculationOrder(forms.calculationOrder(handle)) }

    override suspend fun dynamicXfa(): Boolean = onActor { forms.dynamicXfa(handle) }

    override suspend fun reset(): Boolean = onActor {
        val cleared = forms.reset(handle)
        if (cleared) lists.clear()
        cleared
    }

    override suspend fun flattenInto(destination: File): Boolean = onActor {
        // Baking changes the open document whether or not the write succeeds, so from here it is only fit to be reopened.
        baked = true
        val written = forms.flattenTo(handle, destination.absolutePath)
        // The page content changed under the open document: its display lists are stale, and the document is to be reopened.
        lists.clear()
        written
    }

    override suspend fun createField(page: Int, spec: FormFieldSpec): Int {
        checkPage(page)
        require(spec.kind != FormDesignKind.RADIO_GROUP) { "A radio group is made with createRadioGroup" }
        return onActor {
            // The widget is made with its kind and its shown value, then given the rest of its properties; a widget the properties
            // cannot be given to is removed again, so a refusal leaves the page as it was.
            val value = if (spec.kind == FormDesignKind.TEXT || spec.kind == FormDesignKind.COMBO_BOX) spec.defaultValue else ""
            val id = forms.createWidget(
                handle,
                page,
                spec.nativeKind,
                bytes(spec.name),
                rectOf(spec.rect),
                spec.flags(),
                optionBytes(spec.options),
                bytes(value),
                spec.maxLength,
                bytes(spec.tooltip),
                scriptBytes(spec.scripts),
                bytes(spec.onState),
            )
            if (id == 0) return@onActor 0
            val configured = forms.updateField(
                handle,
                page,
                id,
                bytes(spec.name),
                rectOf(spec.rect),
                spec.flags(),
                bytes(spec.tooltip),
                bytes(spec.defaultValue),
                spec.maxLength,
                optionBytes(spec.options),
                scriptBytes(spec.scripts),
            )
            if (configured) {
                changed(page)
                id
            } else {
                forms.deleteField(handle, page, id)
                0
            }
        }
    }

    override suspend fun createRadioGroup(
        page: Int,
        name: String,
        tooltip: String,
        flags: Int,
        options: List<FormRadioOption>,
    ): Int {
        checkPage(page)
        require(options.isNotEmpty()) { "A radio group has at least one option" }
        return onActor {
            val boxes = FloatArray(4 * options.size)
            options.forEachIndexed { index, option ->
                rectOf(option.rect).copyInto(boxes, destinationOffset = 4 * index)
            }
            val id = forms.createRadioGroup(
                handle,
                page,
                bytes(name),
                flags,
                bytes(tooltip),
                boxes,
                Array(options.size) { bytes(options[it].onState) },
            )
            if (id != 0) changed(page)
            id
        }
    }

    override suspend fun updateField(page: Int, id: Int, spec: FormFieldSpec): Boolean {
        checkPage(page)
        return onActor {
            val written = forms.updateField(
                handle,
                page,
                id,
                bytes(spec.name),
                rectOf(spec.rect),
                spec.flags(),
                bytes(spec.tooltip),
                bytes(spec.defaultValue),
                spec.maxLength,
                optionBytes(spec.options),
                scriptBytes(spec.scripts),
            )
            if (written) changed(page)
            written
        }
    }

    override suspend fun deleteField(page: Int, id: Int): Boolean {
        checkPage(page)
        return onActor {
            val deleted = forms.deleteField(handle, page, id)
            if (deleted) changed(page)
            deleted
        }
    }

    override suspend fun setTabOrder(page: Int, ids: List<Int>): Boolean {
        checkPage(page)
        return onActor {
            val ordered = forms.setTabOrder(handle, page, ids.toIntArray())
            if (ordered) changed(page)
            ordered
        }
    }

    override suspend fun setCalculationOrder(ids: List<Int>): Boolean = onActor {
        forms.setCalculationOrder(handle, ids.toIntArray())
    }

    override suspend fun drawnBoxes(page: Int): List<PdfDrawnBox> {
        checkPage(page)
        return onActor { PdfFormCodec.drawnBoxes(forms.drawnBoxes(handle, page)) }
    }

    override suspend fun hasUnsavedChanges(): Boolean = onActor { annots.hasUnsavedChanges(handle) }

    override suspend fun save(): Boolean = onActor {
        if (!annots.hasUnsavedChanges(handle)) return@onActor false
        // A document opened from a descriptor (from another app) has no path to write back to: the changes stay unsaved.
        val target = path ?: throw PdfAnnotationException("This PDF was opened from another app and cannot be saved in place")
        if (baked) throw PdfAnnotationException("This PDF was flattened in memory; reopen it before saving")
        if (replaced) throw PdfAnnotationException("This PDF was written again after a deletion; reopen it before saving")
        if (!annots.saveIncremental(handle, target)) throw PdfAnnotationException(native.lastError(handle))
        true
    }

    // `invokeOnCompletion(onCancelling = true)` is the only way to hear a cancellation while the caller is still suspended in the
    // render; the public overload fires only once the job has completed, which is after the render returns.
    @OptIn(InternalCoroutinesApi::class)
    override suspend fun renderTile(request: TileRequest): RenderedTile? {
        checkPage(request.page)
        require(request.scale > 0f && request.width > 0 && request.height > 0) { "A tile has a scale and a size" }
        val cookie = RenderCookie(native)
        renders += cookie
        val started = AtomicBoolean(false)
        // Cancelling the caller aborts the render in progress; it is removed again when the render returns either way.
        val watcher = currentCoroutineContext()[Job]?.invokeOnCompletion(onCancelling = true) { cookie.abort() }
        try {
            val tile = withContext(actor) {
                started.set(true)
                try {
                    val cookieHandle = cookie.allocate()
                    ensureOpen()
                    val list = displayList(request.page, cookieHandle) ?: return@withContext null
                    val bytes = native.renderTile(
                        handle,
                        list,
                        cookieHandle,
                        request.scale,
                        request.left,
                        request.top,
                        request.width,
                        request.height,
                    ) ?: return@withContext null
                    RenderedTile(request.width, request.height, bytes)
                } finally {
                    renders -= cookie
                    cookie.free()
                }
            }
            currentCoroutineContext().ensureActive()
            return tile
        } finally {
            watcher?.dispose()
            // A render that never reached the actor frees its own cookie here; one that did has freed it already.
            if (!started.get()) {
                renders -= cookie
                cookie.free()
            }
        }
    }

    /**
     * On memory pressure, drops the display lists (they are rebuilt from the page when a tile needs them). A mild trim keeps
     * them: the viewer is still drawing. Queued on the actor, so the drop never overlaps a render.
     */
    override fun release(level: Int) {
        if (level < EngineMemory.TRIM_MODERATE || closed) return
        trimScope.launch { if (!closed) lists.clear() }
    }

    override suspend fun close() {
        if (!closing.compareAndSet(false, true)) return
        closed = true
        registration?.unregister()
        trimScope.cancel()
        renders.toList().forEach { it.abort() }
        // Closing must reach the native side even when the caller has been cancelled: the caller that cancelled is often the one
        // closing, and a document never closed here leaks its native context and document for the life of the process.
        withContext(actor + NonCancellable) {
            lists.clear()
            native.close(handle)
        }
    }

    /** Runs [block] on the actor, refusing when the document has been closed. The thread is marked as the actor's while it runs. */
    private suspend fun <T> onActor(block: () -> T): T = withContext(actor) {
        ensureOpen()
        val outer = onActorThread.get()
        onActorThread.set(true)
        try {
            block()
        } finally {
            onActorThread.set(outer)
        }
    }

    /** The UTF-8 bytes of [text], as the native calls take text. */
    private fun bytes(text: String): ByteArray = text.toByteArray(Charsets.UTF_8)

    /** A box as the native calls take it: left, top, right, bottom in points. */
    private fun rectOf(rect: PdfRect): FloatArray = floatArrayOf(rect.left, rect.top, rect.right, rect.bottom)

    private fun optionBytes(options: List<FormFieldOption>): Array<ByteArray> = Array(options.size) { bytes(options[it].label) }

    /** The four scripts K, F, V and C in that order, or an empty array when the spec has none (the native side then removes them). */
    private fun scriptBytes(scripts: FormFieldScripts): Array<ByteArray> {
        if (scripts.isEmpty) return emptyArray()
        return arrayOf(
            bytes(scripts.keystroke.orEmpty()),
            bytes(scripts.format.orEmpty()),
            bytes(scripts.validate.orEmpty()),
            bytes(scripts.calculate.orEmpty()),
        )
    }

    /** Actor-confined: refuses work once [close] has been asked for. */
    private fun ensureOpen() {
        if (closed) throw CancellationException("The PDF was closed")
    }

    /**
     * Actor-confined: the display list of [page], recorded on first use under [cookie], so an abort (the render was cancelled) stops the
     * recording. Null when the page cannot be drawn or the recording was stopped; a stopped list is never kept (R05-013).
     */
    private fun displayList(page: Int, cookie: Long): Long? {
        lists[page]?.let { return it.pointer }
        val list = native.displayListCancellable(handle, page, cookie)
        if (list == 0L) return null
        lists.put(page, RecordedList(list, native.displayListBytes(handle, list)))
        return list
    }

    /**
     * Actor-confined: a page's annotations changed, so the display list recorded before the change is stale. It is dropped
     * here (the cache does not drop on removal by itself), and the next tile of the page is recorded from the new state.
     */
    private fun changed(page: Int) {
        lists.remove(page)?.let { native.dropDisplayList(handle, it.pointer) }
    }

    private fun readSize(index: Int): PdfSize {
        val size = native.pageSize(handle, index)
        return PdfSize(width = size.getOrElse(0) { 0f }, height = size.getOrElse(1) { 0f })
    }

    private fun checkPage(index: Int) {
        require(index in 0 until pageCount) { "Page $index is not in a document of $pageCount pages" }
    }

    companion object {
        /** How many bytes of display lists a document keeps. A list is a few kilobytes to tens of megabytes; a tile is drawn from one. */
        const val DISPLAY_LIST_BUDGET_BYTES: Long = 64L * 1024 * 1024

        /** How many display lists a document keeps at most, however small they are. */
        const val DISPLAY_LIST_MAX_COUNT: Long = 16

        /**
         * Opens [source] on [actor], which must be a dispatcher of parallelism one owned by this document. Throws
         * [PdfOpenException] when the source cannot be read, needs a password that was not given (or was refused), or has no pages.
         */
        suspend fun open(
            native: PdfNative,
            source: PdfSource,
            password: String?,
            actor: CoroutineDispatcher,
            tools: PdfNativeTools = JniPdfNativeTools,
            annots: PdfAnnotNative = JniPdfAnnotNative,
            forms: PdfFormNative = JniPdfFormNative,
        ): MuPdfDocument {
            // The open runs to the end even when the caller is cancelled meanwhile: a cancelled withContext would drop the
            // document it made, and nothing would ever close its native context. The outer NonCancellable matters too: a
            // withContext resumed after its job was cancelled throws instead of returning, which would lose the document. A
            // document nobody is waiting for is closed below.
            val document = withContext(NonCancellable) { openOnActor(native, source, password, actor, tools, annots, forms) }
            try {
                currentCoroutineContext().ensureActive()
            } catch (cancelled: CancellationException) {
                document.close()
                throw cancelled
            }
            return document
        }

        private suspend fun openOnActor(
            native: PdfNative,
            source: PdfSource,
            password: String?,
            actor: CoroutineDispatcher,
            tools: PdfNativeTools,
            annots: PdfAnnotNative,
            forms: PdfFormNative,
        ): MuPdfDocument = withContext(actor) {
                val handle = when (source) {
                    is PdfSource.FilePath -> native.open(source.path.absolutePath)
                    is PdfSource.Descriptor -> native.openDescriptor(source.fd)
                }
                if (handle == 0L) throw PdfOpenException(PdfOpenFailure.UNREADABLE, "MuPDF could not start")
                if (!native.isOpen(handle)) {
                    val message = native.lastError(handle)
                    native.close(handle)
                    throw PdfOpenException(PdfOpenFailure.UNREADABLE, message)
                }
                if (native.needsPassword(handle)) {
                    val given = password.orEmpty()
                    if (given.isEmpty()) {
                        native.close(handle)
                        throw PdfOpenException(PdfOpenFailure.PASSWORD_REQUIRED)
                    }
                    if (!native.authenticate(handle, given)) {
                        native.close(handle)
                        throw PdfOpenException(PdfOpenFailure.WRONG_PASSWORD)
                    }
                }
                val count = native.pageCount(handle)
                if (count < 0) {
                    val message = native.lastError(handle)
                    native.close(handle)
                    throw PdfOpenException(PdfOpenFailure.UNREADABLE, message)
                }
                if (count == 0) {
                    native.close(handle)
                    throw PdfOpenException(PdfOpenFailure.NO_PAGES)
                }
                // Only a file the app can name can be written back in place; a descriptor opened from another app cannot.
                val path = (source as? PdfSource.FilePath)?.path?.absolutePath
                MuPdfDocument(native, handle, actor, count, tools, annots, path, forms)
                    .also { it.registration = EngineMemory.register(it) }
        }
    }
}

/**
 * The cancellation cookie of one render. It is made and freed on the actor, but it is aborted from the caller's thread when the caller is
 * cancelled, so the native cookie and its abort are guarded by one lock. The cookie is made on the actor, not in the constructor, so no
 * native call for the document runs off the actor. An abort that arrives before the cookie is made is applied as soon as it is made, and
 * an abort that arrives after it was freed does nothing, rather than touching memory MuPDF has released.
 */
internal class RenderCookie(private val native: PdfNative) {
    private val lock = Any()
    private var handle = 0L
    private var made = false
    private var aborted = false
    private var freed = false

    /** Actor-confined: makes the native cookie, and aborts it straight away if the caller was cancelled before this. */
    fun allocate(): Long {
        synchronized(lock) {
            check(!made && !freed) { "A render's cookie is made once" }
            made = true
            handle = native.newCookie()
            if (aborted) native.abortCookie(handle)
            return handle
        }
    }

    fun abort() {
        synchronized(lock) {
            aborted = true
            if (made && !freed) native.abortCookie(handle)
        }
    }

    fun free() {
        synchronized(lock) {
            if (freed) return
            freed = true
            if (made) native.freeCookie(handle)
        }
    }
}

/** A recorded display list: its native pointer, and about how many bytes it holds (0 when unknown). */
internal class RecordedList(val pointer: Long, val bytes: Long)

/** An annotation of a document by its page and object number. */
internal data class AnnotationKey(val page: Int, val id: Int)
