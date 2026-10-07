// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

import kotlin.time.Instant

/**
 * A capture session (FR-CAP-009, FR-CAP-011).
 *
 * The session exists from the first frame, and it *is* a draft document: pages are written to the
 * document's own folder as they are captured, so killing the process loses at most the frame in
 * flight. That is why this model carries a [DocumentId] rather than holding pages in memory.
 *
 * @param pages in capture order. Reordering in the tray rewrites this list and the page rows.
 * @param modeId which [app.openscanner.core.model.SourceMode] the session is capturing.
 * @param torchOn the torch state, which the user can ask to keep between scans (FR-CAP-007).
 */
data class CaptureSession(
    val documentId: DocumentId,
    val modeId: SourceMode,
    val startedAt: Instant,
    val pages: List<CapturedPage> = emptyList(),
    val torchOn: Boolean = false,
    val gridVisible: Boolean = false,
    val levelVisible: Boolean = true,
    val shutterSoundEnabled: Boolean = true,
) {
    val isEmpty: Boolean get() = pages.isEmpty()

    /** How many pages the session holds; the counter in the viewfinder (FR-CAP-009). */
    val pageCounter: Int get() = pages.size

    /** Appends a page; the tray calls this after the original is on disk. */
    fun withPage(page: CapturedPage): CaptureSession = copy(pages = pages + page)

    fun withoutPage(pageId: PageId): CaptureSession =
        copy(pages = pages.filterNot { it.id == pageId })

    /** Moves the page at [from] to [to], which is what the tray's drag handles do. */
    fun moved(from: Int, to: Int): CaptureSession {
        if (from !in pages.indices) return this
        val target = to.coerceIn(0, pages.lastIndex)
        if (target == from) return this
        val reordered = pages.toMutableList().apply { add(target, removeAt(from)) }
        return copy(pages = reordered)
    }
}

/**
 * One captured page inside a session.
 *
 * @param originalPath where the immutable JPEG was written. The row and the file are created
 *   together, original first, so a crash can never leave a row pointing at a missing file.
 * @param originalHash its SHA-256, which is part of the render cache key.
 */
data class CapturedPage(
    val id: PageId,
    val originalPath: String,
    val originalHash: String,
    val width: Int,
    val height: Int,
    val capturedAt: Instant,
    /** True while the full-resolution still is still being decoded and re-fitted (ARD 8). */
    val pendingFullResolution: Boolean = false,
)

/**
 * The camera's readiness, which the UI renders as the viewfinder state (FR-CAP-002, S12).
 *
 * The provider is warmed off the main thread at app start, so a warm start goes straight to
 * [Previewing]; a cold start passes through [Starting].
 */
sealed interface CameraState {
    data object Idle : CameraState
    data object Starting : CameraState
    data class Previewing(
        val sensorOrientationDegrees: Int,
        val zoomRatio: Float,
        val maxZoomRatio: Float,
        val torchAvailable: Boolean,
    ) : CameraState

    data class Failed(val reasonKey: String) : CameraState
}

/** The capture mode a session runs in (ADR-0014 `CaptureMode`). */
data class CaptureModeInfo(
    val id: String,
    val titleKey: String,
    val defaultFilterId: String,
    val defaultDocType: DocumentType,
    val sourceMode: SourceMode,
    /**
     * Whether automatic capture suits this mode (FR-CAP-003).
     *
     * True for the modes that photograph a document: a steady, sharp, well-lit page is exactly what
     * they want. False for a mode whose subject moves or whose trigger is something other than
     * stillness - a barcode is read the instant it is complete, and waiting for a steady second after
     * that is a second the user spends holding a phone at a shelf.
     */
    val supportsAutoCapture: Boolean = true,
)
