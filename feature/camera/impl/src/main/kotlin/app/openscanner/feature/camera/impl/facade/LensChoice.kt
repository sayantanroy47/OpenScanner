// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.facade

/**
 * One back camera, described by the three numbers the choice needs (FR-CAP-006, M1 1.4-09).
 *
 * @param minFocusDiopters `LENS_INFO_MINIMUM_FOCUS_DISTANCE`: the reciprocal of the nearest distance the lens
 *   can focus at, in metres. A larger number focuses closer; 0 means the lens is fixed-focus.
 * @param equivalentMm the focal length as a 35 mm camera would state it, which is how "ultra-wide" and "main"
 *   are told apart without a model number.
 */
data class LensCandidate(
    val id: String,
    val minFocusDiopters: Float,
    val equivalentMm: Float?,
)

/** A lens the user can switch to; what the viewfinder's lens control lists. */
data class LensOption(val id: String, val equivalentMm: Float?, val closeFocus: Boolean) {
    /** What kind of lens this is, for the words the lens row says it with (A1b-015). */
    val kind: LensKind
        get() = when {
            equivalentMm == null -> LensKind.UNKNOWN
            equivalentMm < LensChoice.ULTRA_WIDE_MM -> LensKind.ULTRA_WIDE
            equivalentMm >= LensChoice.TELEPHOTO_MM -> LensKind.TELEPHOTO
            else -> LensKind.MAIN
        }
}

/** The kinds of back lens a person tells apart: the wide one, the everyday one and the zoomed one. */
enum class LensKind {
    ULTRA_WIDE,
    MAIN,
    TELEPHOTO,

    /** The camera did not say its focal length. */
    UNKNOWN,
}

/**
 * Chooses the back camera to scan with.
 *
 * A phone's default back camera is the one that is best for photographs of the world, which is not the one that
 * is best for a page held 15 cm from the glass: a main sensor that cannot focus closer than 10 cm is a fine
 * portrait lens and a poor document scanner. So the choice is by close focus, with two guard rails:
 *
 * - **Ultra-wide lenses are not chosen on their own.** They focus very close, but at a cost in edge distortion
 *   that bends the straight edges the page detector depends on. They remain selectable by the user.
 * - **Fixed-focus lenses are never chosen over one that can focus.** A lens that cannot focus cannot be refocused
 *   by a tap, and a scan of a page 15 cm away is soft.
 */
object LensChoice {
    /** Below this equivalent focal length a lens counts as ultra-wide. */
    const val ULTRA_WIDE_MM = 20f

    /** From this equivalent focal length a lens counts as a telephoto: twice the main lens or more. */
    const val TELEPHOTO_MM = 50f

    /** The id to bind, or null when the platform's default is as good as any (no usable information). */
    fun pick(candidates: List<LensCandidate>): String? {
        val focusing = candidates.filter { it.minFocusDiopters > 0f }
        if (focusing.isEmpty()) return null
        val notUltraWide = focusing.filter { (it.equivalentMm ?: MAIN_MM) >= ULTRA_WIDE_MM }.ifEmpty { focusing }
        return notUltraWide
            .sortedWith(
                compareByDescending<LensCandidate> { it.minFocusDiopters }
                    .thenBy { kotlin.math.abs((it.equivalentMm ?: MAIN_MM) - MAIN_MM) },
            )
            .first()
            .id
    }

    /** The lenses to offer in the switcher: everything that can focus, closest first. */
    fun options(candidates: List<LensCandidate>): List<LensOption> = candidates
        .filter { it.minFocusDiopters > 0f }
        .sortedByDescending { it.minFocusDiopters }
        .map { LensOption(it.id, it.equivalentMm, closeFocus = it.minFocusDiopters >= CLOSE_FOCUS_DIOPTERS) }

    /** A lens that focuses at 12 cm or closer counts as close-focus. */
    private const val CLOSE_FOCUS_DIOPTERS = 8f
    private const val MAIN_MM = 26f
}
