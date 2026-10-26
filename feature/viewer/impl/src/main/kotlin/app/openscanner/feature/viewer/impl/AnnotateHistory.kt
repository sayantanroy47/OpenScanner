// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.annot.PdfAnnotation

/** The most steps undo and redo remember (FR-ANN-005: at least 50). */
const val ANNOTATE_UNDO_STEPS: Int = 50

/**
 * The steps of annotate mode, most recent last, bounded to [limit] (M3 3.3, FR-ANN-005).
 *
 * The history does not perform the steps. The caller asks for the step to undo or redo, performs it, and then tells the history
 * it was done. A step that could not be performed stays where it was, so a refused write never leaves the history and the
 * document disagreeing about what happened.
 */
internal class UndoHistory<T : Any>(private val limit: Int = ANNOTATE_UNDO_STEPS) {
    init {
        require(limit > 0) { "The history keeps at least one step" }
    }

    private val undos = ArrayList<T>()
    private val redos = ArrayList<T>()

    val canUndo: Boolean get() = undos.isNotEmpty()
    val canRedo: Boolean get() = redos.isNotEmpty()

    /** The number of steps that can be undone. */
    val undoCount: Int get() = undos.size

    /** Records a step just performed. A new step drops whatever could have been redone. */
    fun record(step: T) {
        undos += step
        if (undos.size > limit) undos.removeAt(0)
        redos.clear()
    }

    /** The step an undo would perform, without taking it off the history. */
    fun peekUndo(): T? = undos.lastOrNull()

    /** The step a redo would perform, without taking it off the history. */
    fun peekRedo(): T? = redos.lastOrNull()

    /** Moves the step that was undone onto the redo side. Call it after the undo succeeded. */
    fun undone() {
        if (undos.isEmpty()) return
        redos += undos.removeAt(undos.lastIndex)
    }

    /** Moves the step that was redone back onto the undo side. Call it after the redo succeeded. */
    fun redone() {
        if (redos.isEmpty()) return
        undos += redos.removeAt(redos.lastIndex)
    }

    fun clear() {
        undos.clear()
        redos.clear()
    }
}

/**
 * The object number of one annotation in the document, shared by every step that changed that annotation (M3 3.3). A write that
 * creates the annotation again gives it a new number, and that number is set here, so every earlier or later step that refers to
 * the annotation finds it: an undo of a delete followed by an undo of the stroke that made the annotation removes the stroke's
 * new number, not the number it had before the delete. 0 when the annotation is not in the document.
 */
internal class LiveNumber(var number: Int)

/**
 * One change to a page's annotations, as the states on either side of it (M3 3.3).
 *
 * [before] is what the annotation was: null when the change created it. [after] is what it became: null when the change removed it.
 * [live] is the object number the annotation has in the document right now, shared with the other steps that changed it, so an
 * undo or a redo writes one side back and finds the annotation whatever number a re-creation gave it.
 */
internal class AnnotateEdit(
    val page: Int,
    val before: PdfAnnotation?,
    val after: PdfAnnotation?,
    val live: LiveNumber,
    /**
     * Set for a smart-pen conversion (FR-ANN-008): the step in which the rough ink [rawEdit] recorded was replaced by the clean shape
     * [after]. Undoing it removes the shape and writes the raw ink back, so the rough stroke is what an undo returns; the raw
     * ink's own step is then the one that removes it. Null for every other change.
     */
    val rawEdit: AnnotateEdit? = null,
    /**
     * Set for a step that changed many annotations at once (FR-ANN-012 remove all, FR-ANN-013 auto-link, the import of an exchange
     * file): the changes it made, in the order they were made. One undo or redo performs all of them, so a batch is one step however
     * many annotations it holds. Empty for every other step, and then [page], [before], [after] and [liveId] describe only this step.
     */
    val members: List<AnnotateEdit> = emptyList(),
) {
    /** The object number the annotation has in the document right now, 0 when it is not there. */
    val liveId: Int get() = live.number
}
