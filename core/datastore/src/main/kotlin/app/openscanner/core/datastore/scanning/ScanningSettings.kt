// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.datastore.scanning

import kotlinx.serialization.Serializable

/**
 * Scanning settings (M1 task 1.2-07, FR-CAP-003, FR-CAP-011).
 *
 * The `Scanning` section on the Settings board: how the camera behaves, which is a different question from how
 * the app looks. It lives in `core:datastore` rather than beside the camera because a settings *schema* is not
 * a feature's business — `feature:camera:impl` owns the section that renders it, and the two other places that
 * read these values (capture and the review screen's default filter) must not have to depend on a camera
 * module to see them.
 *
 * ## Every value has a default that matches today's behaviour
 *
 * That is not tidiness, it is what makes the section safe to add: a user who never opens Settings gets exactly
 * the app they had before, and a stored file written by an older build deserialises into these defaults rather
 * than failing. `kotlinx.serialization` fills a missing field from its default, which is why every field here
 * has one.
 */
@Serializable
data class ScanningSettings(
    /**
     * Fire the shutter once the page is steady and sharp (FR-CAP-003).
     *
     * On by default because it is the app's headline capture behaviour and it is always *reversible* — the user
     * can delete a page. A setting that defaulted off would make the feature invisible to everyone who never
     * opens Settings, which is most people.
     */
    val autoCapture: Boolean = true,
    /**
     * The auto-capture window, in milliseconds.
     *
     * 3.2 s, matching `DEFAULT_AUTO_CAPTURE_MILLIS` in the design system: long enough to steady a phone and
     * short enough not to feel like a wait. Stored rather than constant because the board's row is a setting,
     * and a *range* rather than free text because the ring's meaning depends on it being a plausible duration.
     */
    val autoCaptureMillis: Int = DEFAULT_AUTO_CAPTURE_MILLIS,
    /**
     * The shutter sound.
     *
     * Defaults on, and **some regions legally require a shutter sound** — which is why the board's subtitle
     * reads "Always on where the law requires it" rather than offering a plain toggle. The row is still
     * switchable here because the app cannot know the region; 1.4-12 is where the legal floor is enforced, and
     * it is enforced *over* this value rather than instead of it.
     */
    val shutterSound: Boolean = true,
    /**
     * Remember the torch state between captures.
     *
     * Off by default: a torch that stays on because it was on last time is a battery drain the user did not ask
     * for, and the camera is the one screen where they cannot see the settings.
     */
    val rememberTorch: Boolean = false,
    /** Whether the torch was on when the camera last closed; only read when [rememberTorch] is on. */
    val lastTorchOn: Boolean = false,
    /**
     * How long a finished session waits for another page before it ends.
     *
     * The board's "continuation window": the gap after a capture in which a second page joins the same document
     * rather than starting a new one. 4 s is long enough to turn a page and short enough that two unrelated
     * documents do not merge.
     */
    val continuationMillis: Int = DEFAULT_CONTINUATION_MILLIS,
    /**
     * The capture mode the camera opens in.
     *
     * Empty means "the registry's first mode", which is what the app did before this setting existed. Storing
     * the *id* rather than an enum keeps this schema free of the camera contract, and means a mode contributed
     * by a module the store has never heard of round-trips through it unchanged.
     */
    val defaultModeId: String = "",
    /**
     * The filter a freshly captured page starts on.
     *
     * `auto`, matching `DocumentCaptureMode`'s own default. A filter id rather than a value, for the same
     * reason as [defaultModeId].
     */
    val defaultFilterId: String = "auto",
    /** Continuous mode (M1 1.16-01): the next page is taken at its sharpest, with no dwell, and repeats are skipped. */
    val continuousMode: Boolean = false,
    /** Finishing a session cuts it into documents at separator sheets (M1 1.16-04). */
    val splitAtSeparators: Boolean = true,
    /** Finishing a two-sided stack takes out the backs with nothing on them (M1 1.16-02). */
    val dropBlankBacks: Boolean = true,
    /** Evidence mode writes the time and place on the pages it shares; the originals stay as taken (M1 1.23-02). */
    val evidenceStamp: Boolean = false,
    /**
     * Hands-free book scanning: the longest wait for a page turn before a steady page is taken anyway (M1 1.17-02). The
     * duplicate guard catches a page that did not change, so a short interval cannot fill a document with copies.
     */
    val handsFreeIntervalMillis: Int = DEFAULT_HANDS_FREE_MILLIS,
    /** The barcode mode keeps a list of the codes it read (M1 1.7-09); off, nothing is written to it. */
    val barcodeHistory: Boolean = true,
    /** The first number on the next sheet of ASN labels printed (M1 1.16-03), so no two labels share a number. */
    val nextAsnLabel: Long = 1,
    /**
     * Each shot opens on its crop, to be kept, adjusted or taken again, before the camera takes the next one. A page the
     * camera outlined wrongly was otherwise found only in the review, after the whole stack was taken.
     */
    val checkCropAfterShot: Boolean = true,
) {
    companion object {
        val Default = ScanningSettings()

        /**
         * The auto-capture window's default, in milliseconds.
         *
         * **The same 3.2 s as `DEFAULT_AUTO_CAPTURE_MILLIS` in the design system, and deliberately a separate
         * constant.** The design system cannot depend on `core:datastore` (it is the wrong direction), and this
         * module cannot depend on the design system (a settings schema does not need a theme). A test asserts
         * the two agree, so the duplication cannot drift silently — which is the only reason a duplication this
         * small is acceptable at all.
         */
        const val DEFAULT_AUTO_CAPTURE_MILLIS: Int = 3200

        /** Long enough to turn a page, short enough that two documents do not merge. */
        const val DEFAULT_CONTINUATION_MILLIS: Int = 4000

        /** The window's bounds, so a stored value cannot make the ring meaningless. */
        val AUTO_CAPTURE_RANGE: IntRange = 1_000..10_000

        /** The continuation window's bounds. */
        val CONTINUATION_RANGE: IntRange = 1_000..15_000

        /** The same 7 s as `PageTurnPolicy.DEFAULT_INTERVAL_MILLIS`, which this module cannot see. */
        const val DEFAULT_HANDS_FREE_MILLIS: Int = 7000

        /** Shorter than 3 s is a page taken mid-turn; longer than 20 s is not hands-free. */
        val HANDS_FREE_RANGE: IntRange = 3_000..20_000
    }
}
