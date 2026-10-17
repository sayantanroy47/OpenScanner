// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * The shelves milestone's models (M2 phase 6.6): notes and voice notes, linked documents, people and assets, the
 * IDs & Cards shelf, application kits, the storage manager's numbers and the pinnable Home (FR-LIB-013 to 017, FR-UX-013).
 *
 * Nothing here touches storage. The repositories in `core:data` turn these into rows and files.
 */

/** The source modes that make a document a card on the IDs & Cards shelf (FR-LIB-016). */
val CARD_SOURCE_MODES: Set<SourceMode> = setOf(
    SourceMode.ID_CARD,
    SourceMode.PASSPORT,
    SourceMode.BUSINESS_CARD,
    SourceMode.BARCODE,
)

// ---------------------------------------------------------------- notes (FR-LIB-014)

/** What a note holds: typed text, or a recording made with the microphone. */
@Serializable
enum class NoteKind {
    TEXT,
    VOICE,
}

/**
 * A note on one document (FR-LIB-014).
 *
 * A [NoteKind.TEXT] note has [body]. A [NoteKind.VOICE] note has [audioPath], the recording's file under the document's own
 * folder, and [durationMs], which the recorder measured. Both kinds keep [createdAt] so a list reads in the order the person
 * made them.
 */
@Serializable
data class DocumentNote(
    val id: NoteId,
    val documentId: DocumentId,
    val kind: NoteKind,
    val body: String? = null,
    val audioPath: String? = null,
    val durationMs: Long? = null,
    val createdAt: Instant,
    val updatedAt: Instant,
)

// ---------------------------------------------------------------- people and assets (FR-LIB-015)

/** What an entity a document can be assigned to is. Each kind gets its own icon and its own words. */
@Serializable
enum class PersonKind(val storedName: String) {
    PERSON("person"),
    PET("pet"),
    VEHICLE("vehicle"),
    HOME("home"),
    ;

    companion object {
        /** The kind for a stored name, or [PERSON] when the name is unknown, so a newer build's row still opens. */
        fun fromStored(name: String): PersonKind = entries.firstOrNull { it.storedName == name } ?: PERSON
    }
}

/**
 * A family member, pet, vehicle or home (FR-LIB-015).
 *
 * [documentCount] is the live documents assigned to it, for the tile. Reminders are not stored here: each assignment carries
 * its own expiry (see [PersonDocument]).
 */
@Serializable
data class Person(
    val id: PersonId,
    val kind: PersonKind,
    val name: String,
    val documentCount: Int = 0,
    val createdAt: Instant,
    val updatedAt: Instant,
)

/** One document assigned to a [Person], with the date it expires if the person gave one. */
@Serializable
data class PersonDocument(
    val document: Document,
    val expiresAt: Instant? = null,
)

/**
 * Where an assignment's expiry stands today (FR-LIB-015, "reminders").
 *
 * A reminder is shown on the entity's page when the person opens it. Nothing is scheduled and nothing notifies: the app
 * does not wake the phone for a passport (NFR-AI-003 in spirit: no side effect without a tap).
 */
enum class ExpiryState {
    NONE,
    OK,
    SOON,
    EXPIRED,
    ;

    companion object {
        /** The window before a date in which a reminder says "soon". */
        val SOON_WINDOW: Duration = 60.days

        /** Classifies [expiresAt] against [now]. No date is [NONE]; a date already passed is [EXPIRED] on the day itself. */
        fun of(expiresAt: Instant?, now: Instant): ExpiryState = when {
            expiresAt == null -> NONE
            expiresAt <= now -> EXPIRED
            expiresAt - now <= SOON_WINDOW -> SOON
            else -> OK
        }
    }
}

// ---------------------------------------------------------------- application kits (FR-LIB-017)

/**
 * A checklist a kit can start from (FR-LIB-017). Each template is a list of item keys; the screens turn a key into the words
 * the person reads, in the app's strings, so the labels can be translated.
 */
@Serializable
enum class KitTemplate(val itemKeys: List<String>) {
    PASSPORT(listOf("passport_photo", "passport_bio_page", "passport_old", "proof_of_address")),
    VISA(listOf("visa_form", "visa_photo", "passport_bio_page", "bank_statement", "travel_itinerary")),
    KYC(listOf("identity_document", "proof_of_address", "tax_id", "selfie_photo")),
    ADMISSION(listOf("transcript", "reference_letter", "identity_document", "statement_of_purpose")),
    LOAN(listOf("payslip", "bank_statement", "identity_document", "proof_of_address")),
    ;
}

/**
 * A named bundle of documents (FR-LIB-017). [sizeCapBytes] is the default cap each item is fitted under when the kit is
 * exported; an item may carry its own cap instead (see [KitItem.capBytes]).
 */
@Serializable
data class Kit(
    val id: KitId,
    val name: String,
    val template: KitTemplate? = null,
    val sizeCapBytes: Long? = null,
    val itemCount: Int = 0,
    val filledCount: Int = 0,
    val createdAt: Instant,
    val updatedAt: Instant,
)

/**
 * One checklist line of a kit: what is needed ([label] or a template key), the document that answers it, and the size its
 * export is fitted under ([capBytes], or the kit's own cap when null). [documentId] is null while the line is still empty.
 */
@Serializable
data class KitItem(
    val id: KitItemId,
    val kitId: KitId,
    val label: String,
    val templateKey: String? = null,
    val documentId: DocumentId? = null,
    val position: Int,
    val capBytes: Long? = null,
)

// ---------------------------------------------------------------- Home (FR-UX-013)

/** What a Home tile opens: the shelf, a kit, a folder, a person, or a smart folder (a saved search, M6 6.4). */
@Serializable
enum class HomeTileKind(val storedName: String) {
    SHELF("shelf"),
    KIT("kit"),
    FOLDER("folder"),
    PERSON("person"),
    SMART("smart"),
    ;

    companion object {
        fun fromStored(name: String): HomeTileKind? = entries.firstOrNull { it.storedName == name }
    }
}

/** One pinned tile on Home. [targetId] is the folder, kit or person id, or the shelf's key ([SHELF_TARGET]). */
@Serializable
data class HomeTile(
    val id: String,
    val kind: HomeTileKind,
    val targetId: String,
    val position: Int,
) {
    companion object {
        /** The one IDs & Cards shelf has a fixed target. */
        const val SHELF_TARGET: String = "cards"
    }
}

// ---------------------------------------------------------------- storage manager (FR-LIB-013)

/**
 * What the library takes on disk, by kind (FR-LIB-013). Every field is bytes. [cacheBytes] is what can be made again (renders
 * and thumbnails), so clearing it loses nothing; [originalBytes] and [textBytes] are what the person keeps.
 */
@Serializable
data class StorageBreakdown(
    val originalBytes: Long = 0,
    val cacheBytes: Long = 0,
    val textBytes: Long = 0,
    val versionBytes: Long = 0,
    val audioBytes: Long = 0,
    val exportBytes: Long = 0,
    val otherBytes: Long = 0,
) {
    /** Everything the library and the export cache take. */
    val totalBytes: Long
        get() = originalBytes + cacheBytes + textBytes + versionBytes + audioBytes + exportBytes + otherBytes

    operator fun plus(other: StorageBreakdown): StorageBreakdown = StorageBreakdown(
        originalBytes = originalBytes + other.originalBytes,
        cacheBytes = cacheBytes + other.cacheBytes,
        textBytes = textBytes + other.textBytes,
        versionBytes = versionBytes + other.versionBytes,
        audioBytes = audioBytes + other.audioBytes,
        exportBytes = exportBytes + other.exportBytes,
        otherBytes = otherBytes + other.otherBytes,
    )

    companion object {
        val Empty = StorageBreakdown()
    }
}
