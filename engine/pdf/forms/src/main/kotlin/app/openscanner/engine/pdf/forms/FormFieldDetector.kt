// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import app.openscanner.engine.pdf.form.FormDesignKind
import app.openscanner.engine.pdf.form.PdfDrawnBox
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize

/**
 * What a detector reads from one page (M4 4.2, FR-FRM-007): the page's size, its characters with their boxes, the rectangles and lines
 * it draws, the boxes of the fields that already exist (a proposal over one of them is dropped), and the names those fields use.
 */
class DetectionPage(
    val page: Int,
    val size: PdfSize,
    val text: PdfPageText,
    val drawn: List<PdfDrawnBox>,
    val existingBoxes: List<PdfRect> = emptyList(),
    val takenNames: Set<String> = emptySet(),
)

/** How a proposal was found: the underscores that mark a blank, a drawn box, or a drawn line. */
enum class ProposalSource { UNDERSCORES, BOX, LINE }

/**
 * A field the detector proposes for the person to accept or reject. [confidence] is in 0..1; it is the detector's own estimate and is
 * shown to the person as a plain word, never as a number. [label] is the printed text the field was named after, or empty.
 */
data class FieldProposal(
    val page: Int,
    val rect: PdfRect,
    val kind: FormDesignKind,
    val name: String,
    val label: String,
    val source: ProposalSource,
    val confidence: Float,
)

/**
 * Proposes fields on one page of a digital or scanned form (FR-FRM-007). The app uses the interface, so a second detector can stand
 * beside the rule-based one; the model-based detector for scanned forms is not in this build (see the phase notes).
 */
interface FormFieldDetector {
    fun detect(page: DetectionPage): List<FieldProposal>
}
