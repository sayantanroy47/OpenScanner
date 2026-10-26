// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.signature.impl

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.data.signature.SignatureAssetRecord
import app.openscanner.core.data.signature.SignatureRepository
import app.openscanner.engine.signature.InkStroke
import app.openscanner.engine.signature.SignatureBitmap
import app.openscanner.engine.signature.SignatureKind
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.withContext
import java.io.File

/** What the maker's tabs hand over, before it is cleaned and kept (FR-SIG-001). */
sealed interface MakerInput {
    /** Strokes drawn on the pad, in dp. */
    data class Drawn(val strokes: List<InkStroke>) : MakerInput

    /** A typed name, already rendered on the screen (it has the typeface). */
    data class Typed(val signature: SignatureBitmap) : MakerInput

    /** A photo taken with the system camera or a picture chosen in the system picker. */
    data class Picture(val file: File) : MakerInput
}

/** What came of keeping one signature. */
sealed interface MakeOutcome {
    /** The signature is in the library as [record]; [signature] is its cleaned picture, for a screen that shows it at once. */
    data class Kept(val record: SignatureAssetRecord, val signature: SignatureBitmap) : MakeOutcome

    /** Nothing was drawn, or the picture held no ink. Nothing was kept. */
    data object NoInk : MakeOutcome

    /** The picture could not be read. Nothing was kept. */
    data object Unreadable : MakeOutcome
}

/**
 * Turns what the maker made into a library entry (M3 3.4, FR-SIG-001 and FR-SIG-002): the strokes or the picture are cleaned by
 * [SignatureCapture], the result is encoded as PNG off the main thread, and [SignatureRepository.addAsset] seals it in the secret store.
 *
 * The signature layer and the stand-alone maker ([LibrarySignatureMaker]) both keep signatures through this, so a signature made in
 * Fill and sign and one made over the viewer are the same kind of entry.
 */
@Inject
class SignatureSaver(
    private val signatures: SignatureRepository,
    private val capture: SignatureCapture,
    private val dispatchers: AppDispatchers,
) {
    suspend fun make(kind: SignatureKind, input: MakerInput): MakeOutcome {
        val signature = when (input) {
            is MakerInput.Drawn -> capture.fromStrokes(input.strokes) ?: return MakeOutcome.NoInk
            is MakerInput.Typed -> input.signature
            is MakerInput.Picture -> when (val picture = capture.fromPicture(input.file)) {
                is PictureSignature.Cleaned -> picture.signature
                PictureSignature.NoInk -> return MakeOutcome.NoInk
                PictureSignature.Unreadable -> return MakeOutcome.Unreadable
            }
        }
        val png = withContext(dispatchers.default) { SignatureImaging.encodePng(signature) }
        val record = signatures.addAsset(
            kind = kind.name,
            label = "",
            png = png,
            widthPx = signature.width,
            heightPx = signature.height,
        )
        return MakeOutcome.Kept(record, signature)
    }
}
