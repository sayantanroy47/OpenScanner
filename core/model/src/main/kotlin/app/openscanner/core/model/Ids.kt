// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

import kotlin.jvm.JvmInline
import kotlin.random.Random
import kotlin.time.Clock

/**
 * Stable string identifiers.
 *
 * They are value classes so a [DocumentId] can never be passed where a [PageId] is expected, while
 * still costing nothing at runtime and serialising as a plain string.
 */
@JvmInline
@kotlinx.serialization.Serializable
value class DocumentId(val value: String) {
    override fun toString(): String = value
}

@JvmInline
@kotlinx.serialization.Serializable
value class PageId(val value: String) {
    override fun toString(): String = value
}

@JvmInline
@kotlinx.serialization.Serializable
value class StepId(val value: String) {
    override fun toString(): String = value
}

@JvmInline
@kotlinx.serialization.Serializable
value class VersionId(val value: String) {
    override fun toString(): String = value
}

/** A folder in the library's tree (FR-LIB-002). */
@JvmInline
@kotlinx.serialization.Serializable
value class FolderId(val value: String) {
    override fun toString(): String = value
}

/** A tag a document can carry (FR-LIB-002). */
@JvmInline
@kotlinx.serialization.Serializable
value class TagId(val value: String) {
    override fun toString(): String = value
}

/** A note or voice note on a document (FR-LIB-014). */
@JvmInline
@kotlinx.serialization.Serializable
value class NoteId(val value: String) {
    override fun toString(): String = value
}

/** A person, pet, vehicle or home a document can be assigned to (FR-LIB-015). */
@JvmInline
@kotlinx.serialization.Serializable
value class PersonId(val value: String) {
    override fun toString(): String = value
}

/** An application kit: a named bundle of documents (FR-LIB-017). */
@JvmInline
@kotlinx.serialization.Serializable
value class KitId(val value: String) {
    override fun toString(): String = value
}

/** One checklist line of a kit (FR-LIB-017). */
@JvmInline
@kotlinx.serialization.Serializable
value class KitItemId(val value: String) {
    override fun toString(): String = value
}

/** A rule that files, tags or sends documents by what they contain (FR-WFL-001). */
@JvmInline
@kotlinx.serialization.Serializable
value class RuleId(val value: String) {
    override fun toString(): String = value
}

/**
 * Identifier generation. Ids are time-ordered so a lexicographic sort is a creation sort, which
 * keeps the library query simple and index-friendly.
 *
 * Crockford base32, 16 characters: 80 bits, collision-safe for a local library.
 */
object Ids {
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

    fun document(): DocumentId = DocumentId(next("d"))
    fun page(): PageId = PageId(next("p"))
    fun folder(): FolderId = FolderId(next("f"))
    fun tag(): TagId = TagId(next("t"))
    fun note(): NoteId = NoteId(next("n"))
    fun person(): PersonId = PersonId(next("e"))
    fun kit(): KitId = KitId(next("k"))
    fun kitItem(): KitItemId = KitItemId(next("i"))

    /** A home-screen tile's row id (FR-UX-013). */
    fun homeTile(): String = next("h")
    fun rule(): RuleId = RuleId(next("r"))

    /** The id of a history entry for something the barcode mode read. */
    fun barcodeScan(): String = next("b")

    /** An expense category, an expense entry and a warranty (M2 6.2): the ledger's and the tracker's own ids. */
    fun expenseCategory(): ExpenseCategoryId = ExpenseCategoryId(next("c"))
    fun expense(): ExpenseId = ExpenseId(next("e"))
    fun warranty(): WarrantyId = WarrantyId(next("w"))
    fun version(): VersionId = VersionId(next("v"))
    fun step(): StepId = StepId(next("s"))

    /** A row of the generic Trash (Milestone R D3). */
    fun trashItem(): TrashItemId = TrashItemId(next("x"))

    private fun next(prefix: String): String {
        val millis = Clock.System.now().toEpochMilliseconds()
        val random = Random.Default
        val sb = StringBuilder(prefix)
        for (shift in 45 downTo 0 step 5) {
            sb.append(ALPHABET[((millis shr shift) and 0x1F).toInt()])
        }
        repeat(6) { sb.append(ALPHABET[random.nextInt(32)]) }
        return sb.toString()
    }
}
