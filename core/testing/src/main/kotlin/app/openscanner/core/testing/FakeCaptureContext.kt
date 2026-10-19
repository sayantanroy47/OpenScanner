// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.testing

import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.Ids
import app.openscanner.core.model.PageId
import app.openscanner.core.model.PageSize
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.model.Quad
import app.openscanner.core.model.SheetPlacement
import app.openscanner.core.model.SourceMode
import app.openscanner.engine.imaging.LumaImage
import app.openscanner.feature.camera.contract.CaptureContext

/**
 * A capture session without a camera, so a mode's behaviour can be asserted from what it asked the session to do
 * (M1 1.7-02).
 *
 * The real context writes to a database and the file store; this one keeps the same facts in memory - the order of
 * the pages, each page's crop and filter, the document's title and type - and exposes them for a test to read. A mode
 * that duplicates a page gets a new id, and the copy's original is a fixed path that the test can ask about.
 */
class FakeCaptureContext(
    override val mode: SourceMode = SourceMode.DOCUMENT,
    initialPages: Int = 1,
    override val documentId: DocumentId = Ids.document(),
) : CaptureContext {
    private val order = MutableList(initialPages) { Ids.page() }

    override var docType: DocumentType = DocumentType.UNKNOWN
        private set

    /** The type confidence the mode recorded last. */
    var typeConfidence: Float? = null
        private set

    var title: String? = null
        private set

    var pageSize: PageSize? = null
        private set

    /** How many times the mode asked for the evidence note, and the stamp text the "host" answers with. */
    var evidenceNotes: Int = 0
        private set

    var evidenceStamp: String? = null

    override suspend fun noteEvidence(): String? {
        evidenceNotes++
        return evidenceStamp
    }

    val crops = mutableMapOf<PageId, Quad>()
    val filters = mutableMapOf<PageId, String>()

    /** Every page the mode removed, in order. */
    val removed = mutableListOf<PageId>()

    /** The originals' paths by page, for a mode that reads what it just captured; defaults to a made-up path. */
    val originals = mutableMapOf<PageId, String>()

    override val pageCount: Int get() = order.size

    override fun pageIds(): List<PageId> = order.toList()

    /** Pages that were in the document before this session; they are not this session's to compose. */
    val baseline = mutableSetOf<PageId>()

    override fun capturedThisSession(): List<PageId> = order.filterNot { it in baseline }

    override fun lastPageId(): PageId =
        order.lastOrNull() ?: error("A mode asked for the last page of an empty session")

    override fun originalPathOf(pageId: PageId): String = originals[pageId] ?: "original-${pageId.value}.jpg"

    override suspend fun duplicatePage(pageId: PageId): PageId? {
        if (pageId !in order) return null
        val copy = Ids.page()
        order.add(order.indexOf(pageId) + 1, copy)
        originals[copy] = originalPathOf(pageId)
        return copy
    }

    /** The picture [lumaOf] hands back, or null for "unreadable". A test sets it to the spread it wants searched. */
    var luma: LumaImage? = null

    /** Every sheet the mode asked for, as `(paper, placements)`. */
    val sheets = mutableListOf<Pair<PaperPreset, List<SheetPlacement>>>()

    /** Set false to make the host fail to compose, which a mode must survive. */
    var canCompose: Boolean = true

    override suspend fun lumaOf(pageId: PageId, maxEdgePx: Int): LumaImage? = luma

    override suspend fun composeSheet(paper: PaperPreset, placements: List<SheetPlacement>): PageId? {
        sheets += paper to placements
        if (!canCompose) return null
        return Ids.page().also { order += it }
    }

    /** Every combination the mode asked for, as the shots it named. */
    val fusions = mutableListOf<List<PageId>>()

    /** Set false to make the host fail to combine the shots, which a mode must survive. */
    var canFuse: Boolean = true

    override suspend fun fuseGlare(pageIds: List<PageId>): PageId? {
        fusions += pageIds
        if (!canFuse) return null
        val made = Ids.page()
        val at = order.indexOf(pageIds.first()).coerceAtLeast(0)
        order.removeAll(pageIds.toSet())
        order.add(at.coerceAtMost(order.size), made)
        return made
    }

    /** Every join the mode asked for, as the pieces it named; [canStitch] false makes the host fail to join them. */
    val stitches = mutableListOf<List<PageId>>()
    var canStitch: Boolean = true

    override suspend fun stitch(pageIds: List<PageId>): PageId? {
        stitches += pageIds
        if (!canStitch) return null
        val made = Ids.page()
        val at = order.indexOf(pageIds.first()).coerceAtLeast(0)
        order.removeAll(pageIds.toSet())
        order.add(at.coerceAtMost(order.size), made)
        return made
    }

    override suspend fun setPageSize(pageSize: PageSize) {
        this.pageSize = pageSize
    }

    override suspend fun setTitle(title: String) {
        this.title = title
    }

    override suspend fun removePage(pageId: PageId) {
        if (order.remove(pageId)) removed += pageId
    }

    override suspend fun reorderPages(orderedIds: List<PageId>) {
        require(orderedIds.toSet() == order.toSet()) { "A reorder must name exactly the pages there are" }
        order.clear()
        order.addAll(orderedIds)
    }

    /** The recipe operations a mode gave each page, in order. */
    val ops = mutableMapOf<PageId, List<app.openscanner.core.model.RecipeOp>>()

    override suspend fun setRecipeOps(pageId: PageId, ops: List<app.openscanner.core.model.RecipeOp>) {
        this.ops[pageId] = ops
    }

    override suspend fun setFilter(pageId: PageId, filterId: String) {
        filters[pageId] = filterId
    }

    override suspend fun setDocumentType(docType: DocumentType, confidence: Float?) {
        this.docType = docType
        typeConfidence = confidence
    }

    /** What the mode told the person, in order. */
    val notes = mutableListOf<String>()

    override fun note(key: String) {
        notes += key
    }

    override suspend fun setCrop(pageId: PageId, quad: Quad) {
        crops[pageId] = quad
    }
}
