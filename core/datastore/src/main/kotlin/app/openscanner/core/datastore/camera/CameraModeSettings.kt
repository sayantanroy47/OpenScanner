// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.datastore.camera

import app.openscanner.core.datastore.ValidatedSettings
import kotlinx.serialization.Serializable

/**
 * Which capture modes sit on the camera's carousel, and how often each is used (Milestone R, R.10, the C1 call).
 *
 * The carousel starts with the five everyday modes. Holding a mode in More modes puts it on the carousel in place of the
 * least used of the others; the centred Document mode is the one that never leaves. The use counts only rank the carousel,
 * and nothing shows them.
 *
 * Every field has a default that is the first-run carousel, so a store written by an older build reads as the five modes
 * and the modes beyond them stay one tap into More modes.
 */
@Serializable
data class CameraModeSettings(
    /** The carousel's modes in order, by mode id. */
    val pinnedModes: List<String> = DEFAULT_PINNED,
    /** How many times each mode was chosen from the camera, by mode id. */
    val modeUses: Map<String, Int> = emptyMap(),
    /** True once the person has held a mode to pin it, which is when the one-time "hold a mode" hint stops. */
    val pinHintSeen: Boolean = false,
) : ValidatedSettings<CameraModeSettings> {
    /**
     * The carousel with no repeated mode, no blank id, and [DEFAULT_MODE] on it, at most as many modes as the first-run carousel
     * (R12a-004). A restored file can hold a repeat or drop Document, which the carousel must never do; use counts below zero are
     * read as zero.
     */
    override fun validated(): CameraModeSettings {
        val distinct = pinnedModes.filter { it.isNotBlank() }.distinct()
        val size = DEFAULT_PINNED.size
        val carousel = when {
            distinct.isEmpty() -> DEFAULT_PINNED

            DEFAULT_MODE in distinct -> distinct.take(size).let { kept ->
                if (DEFAULT_MODE in kept) kept else kept.dropLast(1) + DEFAULT_MODE
            }

            else -> distinct.take(size - 1) + DEFAULT_MODE
        }
        return copy(pinnedModes = carousel, modeUses = modeUses.mapValues { it.value.coerceAtLeast(0) })
    }

    /** The same settings with [modeId] counted as chosen once more. */
    fun usedMode(modeId: String): CameraModeSettings =
        copy(modeUses = modeUses + (modeId to (modeUses[modeId] ?: 0) + 1))

    /**
     * The same settings with [modeId] on the carousel.
     *
     * A mode already on it changes nothing else. Otherwise it takes the place of the least used mode on the carousel, except
     * [DEFAULT_MODE], which never leaves. Between modes used equally often, the one further along the carousel is replaced,
     * so the order the person sees changes as little as possible.
     */
    fun pinned(modeId: String): CameraModeSettings {
        if (modeId in pinnedModes) return copy(pinHintSeen = true)
        val replaceable = pinnedModes.withIndex().filter { it.value != DEFAULT_MODE }
        val victim = replaceable.minWithOrNull(
            compareBy<IndexedValue<String>> { modeUses[it.value] ?: 0 }.thenByDescending { it.index },
        ) ?: return copy(pinHintSeen = true)
        val next = pinnedModes.toMutableList().apply { set(victim.index, modeId) }
        return copy(pinnedModes = next, pinHintSeen = true)
    }

    companion object {
        /** The settings store the carousel is kept in. */
        const val STORE = "camera_modes"

        /** The mode a camera session opens in when nothing asks for another, and the one that never leaves the carousel. */
        const val DEFAULT_MODE = "document"

        /** The carousel a person starts with: Receipt, ID card, Document, Book, QR and barcode. */
        val DEFAULT_PINNED: List<String> = listOf("receipt", "idcard", "document", "book", "barcode")

        val Default = CameraModeSettings()
    }
}
