// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Adjustments
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.FilterRef

/**
 * One step of a page's look (M1 plan 1.6-01).
 *
 * A filter is not a shader and not a black box: it is a **list of these**, in an order that matters. The list is data,
 * so what "Whiteboard" does can be read, tested without a bitmap, and kept identical between the preview and the export
 * (both execute the same plan with the same native code).
 */
sealed interface FilterOp {
    data object Gray : FilterOp
    data class WhiteBalance(val strength: Float) : FilterOp
    /**
     * Divides out uneven lighting. When [learned], the shadow model ([PageLighting], SH1) first lifts out the lighting it
     * sees, hand, phone and book-gutter shadows included, and the classic pass then evens out what is left; without the model,
     * or on a page it finds no shadow on, the classic pass works alone.
     */
    data class Shadows(val strength: Float, val learned: Boolean = false) : FilterOp
    data class Whiten(val strength: Float) : FilterOp
    data class Saturate(val factor: Float) : FilterOp
    data class Unsharp(val amount: Float, val radius: Int) : FilterOp

    /** True black and white. Nothing runs after this: a threshold's output has no tones left to adjust. */
    data object Binarize : FilterOp
}

/**
 * Turns a filter and the sliders into the ordered operations that produce them.
 *
 * The order is the physics of a photographed page, not a taste: remove the colour cast first (a tinted page would
 * otherwise tint the shadow estimate), then the lighting (so the whitening stretches a flat page, not a gradient),
 * then the levels, then colour intensity, then sharpening (which would amplify every earlier mistake if it ran
 * first), and only then the threshold, which discards everything the earlier steps were for.
 */
object FilterPlan {
    /** The operations for [filter] and [adjust]; empty means the picture goes through untouched. */
    fun of(filter: FilterRef, adjust: Adjustments): List<FilterOp> {
        val base = base(filter.id)
        var whiteBalance = base.filterIsInstance<FilterOp.WhiteBalance>().firstOrNull()
        var shadows = base.filterIsInstance<FilterOp.Shadows>().firstOrNull()
        var whiten = base.filterIsInstance<FilterOp.Whiten>().firstOrNull()
        val gray = base.any { it is FilterOp.Gray }
        var saturate = base.filterIsInstance<FilterOp.Saturate>().firstOrNull()
        var unsharp = base.filterIsInstance<FilterOp.Unsharp>().firstOrNull()
        val binarize = base.any { it is FilterOp.Binarize } || filter.oneBit

        // The sliders are checkboxes and an amount: each can switch a step on that the filter did not include.
        if (adjust.whiteBalance && whiteBalance == null) whiteBalance = FilterOp.WhiteBalance(1f)
        if (adjust.shadowRemoval && shadows == null) shadows = FilterOp.Shadows(1f)
        if (adjust.paperWhitening && whiten == null) whiten = FilterOp.Whiten(1f)
        if (adjust.detail > 0f) {
            val amount = adjust.detail * DETAIL_AMOUNT
            unsharp = FilterOp.Unsharp(maxOf(amount, unsharp?.amount ?: 0f), unsharp?.radius ?: DEFAULT_RADIUS)
        }

        return buildList {
            whiteBalance?.let(::add)
            shadows?.let(::add)
            whiten?.let(::add)
            if (gray) add(FilterOp.Gray)
            saturate?.let(::add)
            unsharp?.let(::add)
            if (binarize) {
                if (!gray) add(FilterOp.Gray)
                add(FilterOp.Binarize)
            }
        }
    }

    /** True when [adjust]'s brightness and contrast still need the linear pass after the plan has run. */
    fun needsLinear(adjust: Adjustments, plan: List<FilterOp>): Boolean =
        (adjust.brightness != 0f || adjust.contrast != 0f) && FilterOp.Binarize !in plan

    private fun base(id: String): List<FilterOp> = when (id) {
        // The colour and paper looks take the shadow model first (S6-D01, SH1, R4 F1-D01); B&W keeps the classic pass.
        FilterIds.MAGIC_COLOR -> listOf(
            FilterOp.WhiteBalance(1f), FilterOp.Shadows(1f, learned = true), FilterOp.Whiten(1f),
            FilterOp.Saturate(1.15f), FilterOp.Unsharp(0.35f, 1),
        )

        FilterIds.GRAYSCALE -> listOf(FilterOp.Gray)

        FilterIds.BLACK_AND_WHITE -> listOf(FilterOp.WhiteBalance(1f), FilterOp.Shadows(1f), FilterOp.Gray, FilterOp.Binarize)

        FilterIds.LIGHTEN -> listOf(FilterOp.Shadows(0.7f, learned = true), FilterOp.Whiten(0.7f))

        FilterIds.ECO -> listOf(FilterOp.Whiten(0.5f), FilterOp.Saturate(0.6f))

        // Whiteboard and Receipt take the shadow model too (R4 F1-D01, Jung real shadows, delta-E inside the shadow: 7.72 -> 6.62
        // and 5.72 -> 5.41); on a page where it finds no shadow the look is byte for byte what the classic pass makes.
        FilterIds.WHITEBOARD -> listOf(
            FilterOp.WhiteBalance(1f), FilterOp.Shadows(1f, learned = true), FilterOp.Whiten(1f),
            FilterOp.Saturate(1.3f), FilterOp.Unsharp(0.4f, 1),
        )

        FilterIds.RECEIPT -> listOf(
            FilterOp.Shadows(1f, learned = true), FilterOp.Whiten(1f), FilterOp.Gray, FilterOp.Unsharp(0.4f, 1),
        )

        FilterIds.ID_CARD -> listOf(FilterOp.WhiteBalance(0.7f), FilterOp.Unsharp(0.4f, 1))

        // Original, and Auto before it has been resolved to a concrete filter: the pixels are left alone.
        else -> emptyList()
    }

    private const val DETAIL_AMOUNT = 1.2f
    private const val DEFAULT_RADIUS = 2
}
