// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.api

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.openscanner.engine.signature.SignatureKind

/** How a new signature is made in the maker: drawn with a finger or a pen, or typed in one of the bundled faces. */
enum class SignatureMakerMode {
    DRAW,
    TYPE,
}

/**
 * A signature the maker has kept in the signature library (FR-SIG-001, FR-SIG-002): the library entry's [assetId] and its [kind].
 * It is ready to place; the caller places it on the page the way its own tool places a saved one.
 */
data class MadeSignature(val assetId: String, val kind: SignatureKind)

/**
 * The signature maker, for a feature that places signatures without the signature layer (R.6 gap, R.14d2): Fill and sign draws or types a
 * signature here, and places the one it gets back.
 *
 * The maker is drawn inside the caller's own panel, so it brings no sheet, glass or way out of its own: the caller keeps its header and
 * its back arrow. What is made is cleaned and kept in the encrypted library before [Maker]'s `onMade` is called, so a signature made in
 * one tool is a saved signature in every other.
 */
interface SignatureMaker {
    /**
     * The pad (for [SignatureMakerMode.DRAW]) or the typed name and its preview (for [SignatureMakerMode.TYPE]), with Save at its foot.
     * [onMade] is called once per saved signature, after it is in the library. A drawing with no ink is said so in place and kept open.
     */
    @Composable
    fun Maker(
        kind: SignatureKind,
        mode: SignatureMakerMode,
        onMade: (MadeSignature) -> Unit,
        modifier: Modifier,
    )
}
