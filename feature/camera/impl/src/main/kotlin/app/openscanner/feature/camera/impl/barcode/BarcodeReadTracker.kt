// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.barcode

import app.openscanner.engine.barcode.BarcodeValue

/**
 * Decides when a barcode has been *read*, as opposed to glimpsed (M1 1.7-08).
 *
 * A live reader sees the same code in dozens of frames, and a decoder will now and then see a code that is not there (a
 * pattern on a shirt, a fence). Two rules turn that stream into one event per code:
 *
 * - **A code is reported only when it has been seen in [confirmReads] consecutive frames.** A one-frame glimpse is not a
 *   read; the sheet that opens is a promise that what it shows is what was in front of the camera.
 * - **A reported code is not reported again while it stays in view**, and for [forgetAfterMillis] after it leaves. The
 *   person who dismisses a sheet and is still pointing at the code does not want the sheet back; the person who moves
 *   away and returns a few seconds later does.
 *
 * It has no clock of its own: the camera passes its monotonic one in, so a test steps time by hand.
 */
internal class BarcodeReadTracker(
    private val nowMillis: () -> Long,
    private val confirmReads: Int = DEFAULT_CONFIRM_READS,
    private val forgetAfterMillis: Long = DEFAULT_FORGET_MILLIS,
) {
    private class Seen(var consecutive: Int, var lastSeen: Long, var reported: Boolean)

    private val seen = LinkedHashMap<String, Seen>()

    /**
     * Takes the codes found in one frame and returns the one to report now, or null. When two codes complete in the same
     * frame the first is reported and the other the next frame it is still seen, which is what a person aiming at two
     * codes at once would expect: one sheet at a time.
     */
    fun onFrame(codes: List<BarcodeValue>): BarcodeValue? {
        val now = nowMillis()
        seen.entries.removeAll { now - it.value.lastSeen > forgetAfterMillis }

        val keys = codes.map(::keyOf).toSet()
        // A code missing from this frame breaks its run, unless it was already reported (then it only waits to be forgotten).
        seen.forEach { (key, entry) -> if (key !in keys && !entry.reported) entry.consecutive = 0 }

        var report: BarcodeValue? = null
        // A code printed twice in one picture is one sighting: counting each copy made two in one frame a confirmed read.
        for (code in codes.distinctBy(::keyOf)) {
            val entry = seen.getOrPut(keyOf(code)) { Seen(0, now, false) }
            entry.lastSeen = now
            if (entry.reported) continue
            entry.consecutive++
            if (entry.consecutive >= confirmReads && report == null) {
                entry.reported = true
                report = code
            }
        }
        return report
    }

    /**
     * Forgets everything, as when the viewfinder restarts or another mode is chosen. The tracker is not thread-safe: the
     * camera calls this on the analysis lane, where [onFrame] runs, never from the UI thread.
     */
    fun reset() = seen.clear()

    private fun keyOf(code: BarcodeValue): String = "${code.symbology}:${code.text}"

    companion object {
        const val DEFAULT_CONFIRM_READS = 2
        const val DEFAULT_FORGET_MILLIS = 2_000L
    }
}
