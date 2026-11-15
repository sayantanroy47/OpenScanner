// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Quad

/**
 * Follows a page between two detections (M1 1.3-09).
 *
 * A detector is the expensive part of live capture, and the page does not move far in 70 ms. A tracker takes the
 * last quad and the next frame and says where the quad went, at a fraction of the cost, so detection can run at
 * 10 Hz while the outline updates at the camera's frame rate.
 *
 * It returns null whenever it is not sure. That is the contract that matters: a tracker that always answers
 * will happily drag an outline off a page that left the frame, so "lost" is a first-class result and the caller
 * answers it by detecting again.
 */
interface FrameTracker {
    /** Starts following [quad], which was found in [frame]. */
    fun reset(frame: LumaImage, quad: Quad)

    /** Where the quad is in [frame], or null when it can no longer be followed. */
    fun track(frame: LumaImage): Quad?

    /** Forgets the page; the next answer is null until [reset] is called again. */
    fun clear()
}

/**
 * Runs a detector every few frames and a tracker in between (M1 1.3-09).
 *
 * The camera delivers 30 frames a second and a learned detector costs tens of milliseconds, so detecting every
 * frame would spend the whole frame budget. This wrapper detects on every [detectEvery]-th frame, and on the
 * frames between it moves the last quad with the tracker. When the tracker loses the page, or the last detection
 * found nothing, the very next frame detects, so a lost page costs one frame and not a whole interval.
 */
class TrackedDetector(
    private val inner: DocumentDetector,
    private val tracker: FrameTracker,
    private val detectEvery: Int = DEFAULT_DETECT_EVERY,
) : DocumentDetector {
    init {
        require(detectEvery >= 1) { "detectEvery must be at least 1, got $detectEvery" }
    }

    override val source: DetectionSource get() = inner.source

    override val isAvailable: Boolean get() = inner.isAvailable

    private var sinceDetection = 0
    private var last: Detection? = null

    override suspend fun detect(frame: LumaImage): Detection {
        val previous = last
        if (previous != null && previous.isUsable && sinceDetection < detectEvery - 1) {
            val moved = tracker.track(frame)
            if (moved != null) {
                sinceDetection++
                return previous.copy(quad = moved).also { last = it }
            }
        }
        val fresh = inner.detect(frame)
        sinceDetection = 0
        if (fresh.isUsable) tracker.reset(frame, fresh.quad) else tracker.clear()
        last = fresh
        return fresh
    }

    override fun refineCorners(still: LumaImage, quad: Quad): Quad? = inner.refineCorners(still, quad)

    override suspend fun detectUntracked(frame: LumaImage): Detection = inner.detectUntracked(frame)

    override suspend fun detectStill(frame: LumaImage): Detection = inner.detectStill(frame)

    override fun stillSpread(quad: Quad): Float? = inner.stillSpread(quad)

    override fun reset() {
        tracker.clear()
        last = null
        sinceDetection = 0
        inner.reset()
    }

    companion object {
        /** Detect on every third frame: 10 Hz from a 30 fps stream. */
        const val DEFAULT_DETECT_EVERY = 3
    }
}
