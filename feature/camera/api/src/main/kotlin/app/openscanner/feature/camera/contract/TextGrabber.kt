// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.contract

/**
 * Reads the text in one photograph without keeping anything (M1 1.15-01, FR-CAP-022).
 *
 * The Text grab mode takes a still, hands its JPEG here, shows the lines that come back, and lets the person copy or share
 * the ones they pick. Nothing is written to the library: no document, no page, no recognised-text record. The camera module
 * does not know which recogniser answers; the app supplies one.
 */
fun interface TextGrabber {
    suspend fun read(jpeg: ByteArray): TextGrabOutcome

    /**
     * The lines in one viewfinder frame, an upright grey picture of [width] x [height] (M1 1.15-01): the live text the camera
     * outlines on the preview. Empty when there is none, or when this reader cannot read frames.
     */
    suspend fun readFrame(luminance: ByteArray, width: Int, height: Int): List<LiveTextLine> = emptyList()
}

/** A line read from the viewfinder, with its box as fractions of the frame (left, top, right, bottom). */
data class LiveTextLine(val text: String, val left: Float, val top: Float, val right: Float, val bottom: Float)

/** What reading a photograph gave. */
sealed interface TextGrabOutcome {
    /** The lines of text, in reading order; empty when the picture had none. */
    data class Lines(val lines: List<String>) : TextGrabOutcome

    /** This build has no text recogniser, or the device could not start it. */
    data object Unavailable : TextGrabOutcome

    /** The picture could not be read; [reasonKey] is a stable key for the message. */
    data class Failed(val reasonKey: String) : TextGrabOutcome
}
