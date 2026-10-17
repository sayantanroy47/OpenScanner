// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.impl

/**
 * The typefaces a typed signature can be set in (M3 3.4, FR-SIG-001).
 *
 * Mona Sans is the app's own face, slanted to read as a quick hand. Caveat and Dancing Script are handwriting faces under the SIL Open
 * Font License 1.1, bundled in `core:designsystem` (their licences are recorded in `tools/licenses/vendored.json`). The handwriting
 * faces are already cursive, so they are not slanted again. The font resource for each face is looked up by the screen, which has
 * the designsystem's resources.
 */
enum class TypedFace(val skew: Float) {
    MONA_SANS(SignatureImaging.TYPED_SKEW),
    CAVEAT(0f),
    DANCING_SCRIPT(0f),
    ;

    companion object {
        val DEFAULT: TypedFace = MONA_SANS
    }
}
