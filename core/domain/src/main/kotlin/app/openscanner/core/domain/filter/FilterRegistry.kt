// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.filter

import app.openscanner.core.model.Adjustments
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.FilterRef

/**
 * What a filter is, beyond its id (FR-EDT-004).
 *
 * A filter is not a shader: it is a named combination of the operations the pipeline already has -
 * a colour transform, a threshold, a shadow pass - plus the defaults that suit it. Describing it as
 * data is what lets the filter strip render itself, lets a mode pick one, and lets a test assert on
 * what a filter does without decoding an image.
 */
data class FilterSpec(
    val id: String,
    /** The string resource the strip shows. */
    val titleKey: String,
    /** The transform to apply, or null for a filter that only adjusts sliders. */
    val tone: Tone = Tone.IDENTITY,
    /** How much of the filter's strength to apply by default, in `[0, 1]`. */
    val defaultStrength: Float = 1f,
    /** True when this filter is the one the mode picks when the user has not chosen (FR-CAP-014). */
    val isAutoDefault: Boolean = false,
    /** The adjustments this filter implies, so picking it sets the sliders the user expects. */
    val impliedAdjustments: Adjustments = Adjustments(),
    /**
     * True when the filter is meant for documents rather than photographs.
     *
     * The distinction the gallery's ordering uses, and the one the library's type filter reads.
     */
    val documentOriented: Boolean = true,
)

/**
 * The colour operations a filter can name.
 *
 * An enum rather than a lambda: a recipe stores the filter's *id*, not its code, so two builds have to
 * agree on what an id means. An enum makes that agreement explicit and makes an unknown id decidable -
 * which matters because a recipe written by a newer version must still open (ARD 7.3).
 */
enum class Tone {
    /** No colour change. */
    IDENTITY,

    /** Saturation up, the "make a photo look like a scan" pass. */
    MAGIC_COLOR,

    /** Luminance only. */
    GRAYSCALE,

    /** Adaptive threshold to pure black and white; the smallest PDFs and the sharpest text. */
    BLACK_AND_WHITE,

    /** Gamma up and a slight desaturation: lifts a grey scan without blowing the highlights. */
    LIGHTEN,

    /** A mild contrast S-curve, for a page that is legible but flat. */
    ECO,

    /** Aggressive shadow removal and near-white paper; whiteboards and glossy pages. */
    WHITEBOARD,

    /** High contrast, low saturation, shadow removal: thermal receipts and faded print. */
    RECEIPT,

    /** The gentlest tone: an identity card's photograph and holograms must survive it. */
    ID_CARD,
}

/**
 * The filters this build has, keyed by id (ADR-0014 `FilterSpec`).
 *
 * A registry rather than a list at each call site, for the same reason as the capture modes and the
 * exporters: the app has no annotation processor, so a registry plus one app-side entry is what makes
 * adding a filter a one-line change.
 */
class FilterRegistry(private val specs: List<FilterSpec>) {
    private val byId = specs.associateBy { it.id }

    init {
        require(byId.size == specs.size) {
            "Two filters claim the same id: ${specs.map { it.id }}"
        }
        require(byId.containsKey(FilterIds.ORIGINAL)) {
            "The registry must contain ${FilterIds.ORIGINAL}: it is what a pristine recipe means"
        }
    }

    /** Every filter, in the order the strip shows them: original first, then the document filters. */
    val all: List<FilterSpec> get() = specs

    /**
     * The spec for an id.
     *
     * An unknown id resolves to [FilterIds.ORIGINAL] rather than failing. A recipe written by a newer
     * build names a filter this one has never heard of, and the honest response is to show the page
     * unmodified - which ARD 7.3 requires - rather than to refuse to open the document.
     */
    fun byId(id: String?): FilterSpec = byId[id] ?: byId.getValue(FilterIds.ORIGINAL)

    /** True when this build knows the id, which is what the "edited by a newer version" badge reads. */
    fun knows(id: String): Boolean = byId.containsKey(id)

    /** The filter a mode should pick when the user has not chosen one. */
    fun autoDefault(): FilterSpec =
        specs.firstOrNull { it.isAutoDefault } ?: byId.getValue(FilterIds.ORIGINAL)

    /**
     * The recipe's filter resolved against this registry, with an unknown id replaced.
     *
     * The caller uses this rather than the raw reference so that everything downstream - the pipeline,
     * the strip's selection, the diagnostics screen - agrees on what is being applied.
     */
    fun resolve(filter: FilterRef): FilterRef =
        if (knows(filter.id)) filter else filter.copy(id = FilterIds.ORIGINAL)

    companion object {
        /**
         * The nine filters of FR-EDT-004, in the order the strip shows them.
         *
         * `AUTO` is deliberately absent: "auto" is a *decision* made per page from its histogram
         * (Phase 7's `AutoEnhance`), not a colour operation, and listing it here would put a filter in
         * the strip that does the same thing to every page.
         */
        fun defaults(): FilterRegistry = FilterRegistry(
            listOf(
                FilterSpec(
                    id = FilterIds.ORIGINAL,
                    titleKey = "os_filter_original",
                    tone = Tone.IDENTITY,
                ),
                FilterSpec(
                    id = FilterIds.MAGIC_COLOR,
                    titleKey = "os_filter_magic_color",
                    tone = Tone.MAGIC_COLOR,
                    isAutoDefault = true,
                ),
                FilterSpec(
                    id = FilterIds.GRAYSCALE,
                    titleKey = "os_filter_grayscale",
                    tone = Tone.GRAYSCALE,
                ),
                FilterSpec(
                    id = FilterIds.BLACK_AND_WHITE,
                    titleKey = "os_filter_black_and_white",
                    tone = Tone.BLACK_AND_WHITE,
                ),
                FilterSpec(
                    id = FilterIds.LIGHTEN,
                    titleKey = "os_filter_lighten",
                    tone = Tone.LIGHTEN,
                    impliedAdjustments = Adjustments(brightness = 0.15f),
                ),
                FilterSpec(
                    id = FilterIds.ECO,
                    titleKey = "os_filter_eco",
                    tone = Tone.ECO,
                    documentOriented = false,
                ),
                FilterSpec(
                    id = FilterIds.WHITEBOARD,
                    titleKey = "os_filter_whiteboard",
                    tone = Tone.WHITEBOARD,
                    impliedAdjustments = Adjustments(shadowRemoval = true, paperWhitening = true),
                ),
                FilterSpec(
                    id = FilterIds.RECEIPT,
                    titleKey = "os_filter_receipt",
                    tone = Tone.RECEIPT,
                    impliedAdjustments = Adjustments(contrast = 0.25f, shadowRemoval = true),
                ),
                FilterSpec(
                    id = FilterIds.ID_CARD,
                    titleKey = "os_filter_id_card",
                    tone = Tone.ID_CARD,
                    // Colour is the point of a card: a passport's guilloche and a hologram both carry
                    // meaning in their colour, so this filter must not desaturate.
                    impliedAdjustments = Adjustments(whiteBalance = true),
                ),
            ),
        )
    }
}
