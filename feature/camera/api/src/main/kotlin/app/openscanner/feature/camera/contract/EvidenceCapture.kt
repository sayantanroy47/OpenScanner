// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.contract

import app.openscanner.core.model.DocumentId

/**
 * What Evidence mode needs from the app while a scan is being taken (M1 1.23-02, FR-SEC-005).
 *
 * It is an interface because the camera module must not know how the phone is located or where the record is kept: the app
 * answers, the mode asks. **Location is read only here, and only while Evidence mode is on the screen** - never in the
 * background and never in any other mode - and only when the person has allowed it, with the explanation the camera shows
 * first. A phone that cannot say where it is (no permission, no fix) signs a record that says so.
 */
interface EvidenceCapture {
    /** True when the app may read the phone's location right now. */
    fun canLocate(): Boolean

    /**
     * Notes for the evidence record of [documentId] where the phone is (the first fix of the session is kept) and whether the
     * pages carry a visible stamp ([stamp], from Settings), and returns the stamp's text - the time, and the place when it is
     * known - or null when no stamp was asked for.
     */
    suspend fun begin(documentId: DocumentId, stamp: Boolean): String?

    /**
     * Lets go of what [begin] kept for [documentId] once its scan is finished or discarded, so the app does not hold a
     * note for every evidence document for as long as the process lives. An implementation that keeps nothing need not
     * override it.
     */
    fun end(documentId: DocumentId) {}
}
