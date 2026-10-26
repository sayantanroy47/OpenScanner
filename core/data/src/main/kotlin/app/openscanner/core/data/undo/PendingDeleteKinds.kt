// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.undo

/**
 * The kinds of held delete (Milestone R D4): the undoable actions with no Trash home. Stable strings, persisted in the
 * pending-delete file, so a value is never renamed. Kept here so two features that offer the same kind name it the same way.
 */
object PendingDeleteKinds {
    /**
     * A language pack removed from Settings: it goes when the undo window closes. It has no Trash home because putting it back
     * would be downloading it again, which a person can do at any time from the same list.
     */
    const val LANGUAGE_PACK: String = "language_pack"
}
