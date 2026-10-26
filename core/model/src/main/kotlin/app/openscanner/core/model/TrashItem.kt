// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

import kotlin.jvm.JvmInline
import kotlin.time.Duration
import kotlin.time.Instant

/** One row of the generic Trash (Milestone R D3). */
@JvmInline
@kotlinx.serialization.Serializable
value class TrashItemId(val value: String) {
    override fun toString(): String = value
}

/**
 * Something that is not a document, waiting in Trash for 30 days (Milestone R D3, the redesign's Y2).
 *
 * Documents keep their own `trashedAt` column, which is already a 30-day Trash; every other removable kind (a page, a
 * rule, a recipe, the old automation key, a destination profile, a QR and barcode history entry, a Home pin, a person
 * or a kit) is written here when it is deleted, with what it takes to put it back. The thing itself is removed from
 * where it lived at once, so the screen it came from is honest; [payload] holds what Put back needs.
 *
 * Each [kind] has one handler, contributed by the feature that owns the kind (`TrashKindHandler` in `core:data`): it
 * knows how to put the thing back and how to delete it for good. A kind no handler claims any more stays listed and
 * cannot be put back, which keeps the data rather than losing it.
 *
 * @property ownerRef the owner's own reference for the thing (the page id, the rule id), so a handler can find it again.
 * @property title what the person calls it, in the words of the moment it was deleted ("Invoice March, page 3").
 * @property payload a small JSON object the kind's handler wrote and alone reads. The table never looks inside.
 * @property sizeBytes the space it holds on the phone while in Trash, for Storage and for "Empty Trash?". Zero for
 *   things that are only a row.
 * @property origin where it came from, when that is another thing: the document a page belongs to.
 */
data class TrashItem(
    val id: TrashItemId,
    val kind: String,
    val ownerRef: String,
    val title: String,
    val payload: String,
    val deletedAt: Instant,
    val sizeBytes: Long = 0,
    val origin: String? = null,
) {
    /** When the purge takes it for good. */
    fun purgeAt(retention: Duration = Document.TRASH_RETENTION): Instant = deletedAt + retention
}

/**
 * The kinds the generic Trash holds. Stable strings: they are persisted in `trash_item.kind`, so a value is never
 * renamed. A feature that adds a kind adds its constant here, so two features cannot pick the same word.
 */
object TrashKinds {
    /** A page taken out of a document: from the document's selection, or from the camera's tray. */
    const val PAGE: String = "page"

    /** An automation rule (FR-WFL-001). */
    const val RULE: String = "rule"

    /** A saved PDF recipe (FR-WFL-003). */
    const val RECIPE: String = "recipe"

    /** The automation key that "Make a new key" replaced. It does not work while it is in Trash. */
    const val AUTOMATION_KEY: String = "automation_key"

    /** A destination profile (FR-SND-008). */
    const val DESTINATION_PROFILE: String = "destination_profile"

    /** One entry of the QR and barcode history. */
    const val BARCODE_SCAN: String = "barcode_scan"

    /** A Home pin (a tile on the shelves' Home); the document it pointed at stays. */
    const val HOME_TILE: String = "home_tile"

    /** A person, pet, vehicle or home; the documents assigned to it stay. */
    const val PERSON: String = "person"

    /** An application kit; the documents it lists stay. */
    const val KIT: String = "kit"
}

/** The Trash screen's filters (Y2): one list, narrowed to documents, pages, or everything else. */
enum class TrashFilter { ALL, DOCUMENTS, PAGES, OTHER }
