// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.datastore.recognition

import app.openscanner.core.datastore.ValidatedSettings
import kotlinx.serialization.Serializable

/**
 * Text-recognition settings (M1 task 1.2-07, FR-OCR-001).
 *
 * The `Text recognition` section on the Settings board: whether OCR runs, and which languages it can read. It
 * lives in `core:datastore` for the same reason [app.openscanner.core.datastore.scanning.ScanningSettings] does —
 * the section is rendered by `feature:document:impl` and the values are read by the OCR pipeline, so neither
 * should have to depend on the other to see them.
 */
@Serializable
data class RecognitionSettings(
    /**
     * Whether text recognition runs at all.
     *
     * On by default: it is the feature that makes a scan searchable, and a user who has not opened Settings has
     * not asked for a scanner that cannot read. Turning it off is for someone who wants speed or battery and
     * knows what they are giving up.
     */
    val enabled: Boolean = true,
    /**
     * The language tags OCR may use, in priority order.
     *
     * **Empty means "whatever the device is set to"**, which is not the same as "no languages": the board's row
     * reads "From your phone: English", so the absence of a choice is a *choice to follow the phone*. Storing it
     * as an empty list rather than pre-filling the device's locale is what keeps that distinction — a
     * pre-filled list would freeze the phone's language at the moment the section was first opened.
     */
    val languageTags: List<String> = emptyList(),
    /**
     * Whether a recogniser downloaded for one language may be reused for a close one.
     *
     * True, because the Paddle models in `engine:ocr:paddle` cover script families rather than single
     * languages — a Cyrillic model reads Russian and Ukrainian — so refusing to reuse one would download a
     * second copy of the same weights.
     */
    val reuseRelatedScripts: Boolean = true,
    /**
     * Whether pages whose text is missing, from an older engine, or in a language that is no longer wanted are read in the
     * background (M1 1.21-03). On by default: it is what makes an old scan searchable after an update or a new language pack,
     * and it only runs when the battery is not low. Turning it off stops the work at once; nothing is lost.
     */
    val backfill: Boolean = true,
    /**
     * The background reading waits for the phone to be charging (M1 1.21-03): a large library is hundreds of pages of
     * recognition, which is the phone's battery and warmth while the person uses it. On by default; off, it runs whenever the
     * battery is not low. New scans are read at once either way: this is only the catching up.
     */
    val backfillWhileCharging: Boolean = true,
) : ValidatedSettings<RecognitionSettings> {
    /**
     * The language list with no repeat or blank tag, and no more than [MAX_LANGUAGES] (R12a-010). The board enforces the bound when
     * the person chooses, but a restored or edited file can hold more, which would download more recognisers than the bound allows.
     */
    override fun validated(): RecognitionSettings = copy(
        languageTags = languageTags.filter { it.isNotBlank() }.distinct().take(MAX_LANGUAGES),
    )

    companion object {
        val Default = RecognitionSettings()

        /**
         * The most languages that can be active at once.
         *
         * Three, because the recognisers are the largest thing this app can download (11 MB for Devanagari
         * alone) and because a page written in four scripts at once is a page nobody is scanning. A bound
         * rather than free choice: without it the section is a way to fill the user's storage by accident.
         */
        const val MAX_LANGUAGES: Int = 3
    }
}
