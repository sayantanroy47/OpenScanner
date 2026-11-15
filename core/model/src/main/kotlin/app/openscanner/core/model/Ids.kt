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
 * Crockford base32: 10 characters of time, then 6 random characters (30 bits). Within one process, ids made in the same millisecond count
 * up rather than being drawn again, so a tight loop cannot repeat one (see [Ids.next]).
 */
object Ids {
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

    /** Six characters of five bits each: the 30 random bits of an id. */
    private const val RANDOM_MASK = 0x3FFFFFFF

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

    /** The last millisecond an id was made in, and the random part of the id made in it (see [next]). */
    private var lastMillis: Long = -1L
    private var lastRandom: Int = 0

    /**
     * The id for [prefix]. Within one process the random part only ever goes up while the millisecond stays the same, so two ids made in
     * the same millisecond (a backup import, a 500-page split: a tight loop) can never be equal, and they still sort in the order they were
     * made. Across devices the random part is independent, and collides with another device's id only when both are made in the same
     * millisecond with the same 30 bits (R14c-016). The length is unchanged, because the document folder pattern (FileStore) depends on it.
     */
    @Synchronized
    private fun next(prefix: String): String {
        val millis = Clock.System.now().toEpochMilliseconds()
        val random = if (millis == lastMillis) (lastRandom + 1) and RANDOM_MASK else Random.Default.nextInt(RANDOM_MASK + 1)
        lastMillis = millis
        lastRandom = random
        val sb = StringBuilder(prefix)
        for (shift in 45 downTo 0 step 5) {
            sb.append(ALPHABET[((millis shr shift) and 0x1F).toInt()])
        }
        for (shift in 25 downTo 0 step 5) {
            sb.append(ALPHABET[(random shr shift) and 0x1F])
        }
        return sb.toString()
    }
}
