// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.idcard

import app.openscanner.core.model.CaptureModeInfo
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.PageId
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.model.SheetPlacement
import app.openscanner.core.model.SourceMode
import app.openscanner.feature.camera.contract.CaptureContext
import app.openscanner.feature.camera.contract.ConfigOnlyCaptureMode
import java.util.concurrent.ConcurrentHashMap

/**
 * The ID Card mode (FR-CAP-017).
 *
 * A card is the one subject where the obvious filter is the wrong one. Every other mode can desaturate,
 * threshold or whitening its way to a cleaner page; a card carries meaning in its colour - a passport's
 * guilloche, a hologram, a national flag - and a black-and-white card is a worse record than a slightly
 * grey one.
 *
 * So this mode picks the gentlest filter in the set and turns white balance on, which corrects the
 * colour cast of whatever light the card was photographed under without touching saturation. It also
 * turns auto-capture off: a card is held, not laid down, and a hand holding a card is never still for
 * the four consecutive frames the guidance engine wants, so arming it would mean the shutter never
 * fires on its own and the user would think the mode was broken.
 *
 * ## Two sides, one item, one sheet (M1 1.7-03)
 *
 * A card has a front and a back, so the mode asks for two pages per item ([pagesPerItem]): the camera says "front", then
 * "flip the card", and when the session ends each front and back pair is composed onto one sheet of [paper] with the
 * front above the back, each **at the card's true size** - ISO/IEC 7810 ID-1, 85.60 x 53.98 mm - centred on the sheet. A
 * photocopy of an ID is the thing people actually need, and a copy that is the wrong size is not accepted by a bank.
 * The two pages stay in the document beside the sheet, so nothing about the capture is lost.
 *
 * The detector is told what shape to look for: a card is 1.585 times wider than tall, and a quad of any other shape is
 * believed less ([preferredAspectRatio]).
 */
class IdCardCaptureMode(
    /** The paper the sides are composed onto: A4 almost everywhere, Letter in North America (FR-EDT-006). */
    private val paper: PaperPreset = PaperPreset.A4,
) : ConfigOnlyCaptureMode(
        info = CaptureModeInfo(
            id = MODE_ID,
            titleKey = "os_capture_idcard_capture_mode_id_card",
            defaultFilterId = FilterIds.ID_CARD,
            defaultDocType = DocumentType.ID_CARD,
            sourceMode = SourceMode.ID_CARD,
            // Held, not laid down: see the class comment.
            supportsAutoCapture = false,
        ),
        preferredAspectRatio = ID1_ASPECT,
        // A card is one shape; a page twice as long is not a card, but a tilted one measures a little off.
        aspectSpread = 1.12f,
        compositionPaper = paper,
        pagesPerItem = 2,
    ) {
    override fun promptKey(pagesCaptured: Int): String? = when (pagesCaptured % 2) {
        0 -> PROMPT_FRONT
        else -> PROMPT_FLIP
    }

    /**
     * Which side each page of an unfinished session is, by document and page (A1-012). The mode is one object for every
     * session, so the sides are kept per document and let go when the session finishes.
     */
    private val sides = ConcurrentHashMap<DocumentId, ConcurrentHashMap<PageId, Side>>()

    override suspend fun onCaptured(context: CaptureContext, pageIndex: Int): Boolean {
        val page = context.lastPageId()
        // The side is the one the camera asked for when the shot was taken: the prompt counts this session's pages before it.
        recordSide(context.documentId, page, context.capturedThisSession().indexOf(page))
        // The card's colour is the record, so the mode applies its filter itself rather than relying on
        // the filter strip's auto choice (FR-CAP-014), which would pick black-and-white for a card that
        // happens to have a lot of white space.
        context.setFilter(page, FilterIds.ID_CARD)
        context.setDocumentType(DocumentType.ID_CARD, confidence = null)
        return true
    }

    override suspend fun onReplaced(context: CaptureContext, replaced: PageId, by: PageId) {
        val known = sides[context.documentId] ?: return
        known.remove(replaced)?.let { known[by] = it }
    }

    /** Remembers [pageId] as the side the prompt asked for at [indexInSession] of this session's pages. */
    internal fun recordSide(documentId: DocumentId, pageId: PageId, indexInSession: Int) {
        if (indexInSession < 0) return
        val side = if (indexInSession % 2 == 0) Side.FRONT else Side.BACK
        sides.getOrPut(documentId) { ConcurrentHashMap() }[pageId] = side
    }

    /**
     * Puts every front-and-back pair on a sheet, paired by the side each page was taken as (A1-012): paired by position, a
     * side deleted from the tray put the front of one card beside the front of the next. A lone front, from a session that
     * ended before the card was turned over or whose back was deleted, gets a sheet of its own: a half-finished item is still
     * a record. A page whose side is not known (a session reopened after the app was closed) is paired by position.
     */
    override suspend fun onSessionFinished(context: CaptureContext) {
        val known: Map<PageId, Side> = sides.remove(context.documentId).orEmpty()
        pairBySide(context.capturedThisSession()) { known[it] }.forEach { item ->
            context.composeSheet(paper, placementsFor(item, paper))
        }
    }

    /** A side of a card. */
    internal enum class Side {
        FRONT,
        BACK,
    }

    companion object {
        /** The same id [SourceMode.ID_CARD] carries, so a route, a stored session and the registry agree on one spelling. */
        val MODE_ID: String = SourceMode.ID_CARD.id

        /** ISO/IEC 7810 ID-1: 85.60 x 53.98 mm, the size of a bank card and of almost every national ID. */
        const val CARD_WIDTH_MM = 85.6f
        const val CARD_HEIGHT_MM = 53.98f

        /** The long side over the short side of an ID-1 card. */
        const val ID1_ASPECT = CARD_WIDTH_MM / CARD_HEIGHT_MM

        /** The space between the front and the back on the sheet. */
        const val GAP_MM = 20f

        /** The camera's prompt keys. */
        const val PROMPT_FRONT = "idcard_front"
        const val PROMPT_FLIP = "idcard_flip"

        /**
         * The cards in [pages], in order: a front opens a card, and a back joins the card before it when that card has only
         * its front; a back with no front before it is a card of its own. A page of unknown side ([sideOf] null) is the back
         * of an open card and otherwise a front, which is pairing by position.
         */
        internal fun pairBySide(pages: List<PageId>, sideOf: (PageId) -> Side?): List<List<PageId>> {
            val cards = mutableListOf<MutableList<PageId>>()
            for (page in pages) {
                val open = cards.lastOrNull()?.takeIf { it.size == 1 && sideOf(it.first()) != Side.BACK }
                val side = sideOf(page) ?: if (open != null) Side.BACK else Side.FRONT
                if (side == Side.BACK && open != null) open.add(page) else cards.add(mutableListOf(page))
            }
            return cards
        }

        /**
         * Where each side of one card goes on a sheet of [paper]: horizontally centred, the front first, the pair
         * centred in the upper two thirds of the sheet where a photocopy is expected to be.
         */
        fun placementsFor(item: List<PageId>, paper: PaperPreset): List<SheetPlacement> {
            val left = (paper.widthMm - CARD_WIDTH_MM) / 2f
            val blockHeight = item.size * CARD_HEIGHT_MM + (item.size - 1).coerceAtLeast(0) * GAP_MM
            val top = ((paper.heightMm * 2f / 3f) - blockHeight) / 2f
            return item.mapIndexed { index, pageId ->
                SheetPlacement(
                    pageId = pageId,
                    leftMm = left,
                    topMm = top + index * (CARD_HEIGHT_MM + GAP_MM),
                    widthMm = CARD_WIDTH_MM,
                    heightMm = CARD_HEIGHT_MM,
                )
            }
        }
    }
}

/** The mode as a value, for the registry the app builds. */
val idCardCaptureMode: app.openscanner.feature.camera.contract.CaptureMode = IdCardCaptureMode()
