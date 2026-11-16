// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import app.openscanner.core.data.note.LinkedDocument
import app.openscanner.core.domain.extract.ExpirySuggester
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentNote
import app.openscanner.core.model.Kit
import app.openscanner.core.model.KitId
import app.openscanner.core.model.KitItem
import app.openscanner.core.model.KitItemId
import app.openscanner.core.model.KitTemplate
import app.openscanner.core.model.NoteId
import app.openscanner.core.model.NoteKind
import app.openscanner.core.model.Person
import app.openscanner.core.model.PersonDocument
import app.openscanner.core.model.PersonId
import app.openscanner.core.model.PersonKind
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * The notes, people, entity page and kit screens drawn from their state in every variant of the matrix (M1 plan 1.1-11): both themes, the
 * glass tiers, right-to-left and 200 % text. Baselines are not recorded in this pass; the orchestrator records them on the merged branch.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShelvesMoreScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `LockScreenScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private val stamp = Instant.fromEpochMilliseconds(1_700_000_000_000L)

    private fun document(id: String, title: String) = Document(
        id = DocumentId(id),
        title = title,
        createdAt = stamp,
        updatedAt = stamp,
        pageCount = 2,
    )

    @Test
    fun notesWithATypedNoteAVoiceNoteAndALink() {
        val doc = document("d1", "Lease agreement")
        screenshot.setContent {
            NotesContent(
                state = NotesUiState(
                    loaded = true,
                    document = doc,
                    notes = listOf(
                        DocumentNote(
                            NoteId("n1"),
                            doc.id,
                            NoteKind.TEXT,
                            body = "Call the landlord about the deposit",
                            createdAt = stamp,
                            updatedAt = stamp,
                        ),
                        DocumentNote(
                            NoteId("n2"),
                            doc.id,
                            NoteKind.VOICE,
                            audioPath = "/x/n2.m4a",
                            durationMs = 65_000L,
                            createdAt = stamp,
                            updatedAt = stamp,
                        ),
                    ),
                    linked = listOf(LinkedDocument(DocumentId("d2"), "Deposit receipt", 1, stamp)),
                    linkable = listOf(document("d3", "Inspection report")),
                ),
                recording = false,
                micDenied = false,
                playingId = null,
                onAddText = {},
                onEditText = { _, _ -> },
                onDeleteNote = {},
                onToggleRecording = {},
                onPlay = {},
                onUnlink = {},
                onLink = {},
                onOpenDocument = {},
            )
        }
        screenshot.capture("notes_with_text_voice_and_link")
    }

    @Test
    fun peopleWhenEmptyAndWithEntities() {
        screenshot.setContent {
            PeopleContent(
                state = PeopleUiState(
                    people = listOf(
                        Person(PersonId("p1"), PersonKind.PERSON, "Ana", documentCount = 3, createdAt = stamp, updatedAt = stamp),
                        Person(PersonId("p2"), PersonKind.PET, "Biscuit", documentCount = 1, createdAt = stamp, updatedAt = stamp),
                        Person(PersonId("p3"), PersonKind.VEHICLE, "Civic", documentCount = 0, createdAt = stamp, updatedAt = stamp),
                    ),
                    loaded = true,
                ),
                onAdd = { _, _ -> },
                onBack = {},
                onOpenPerson = {},
            )
        }
        screenshot.capture("people_with_entities")
    }

    @Test
    fun personPageWithAnExpiryReminderAndASuggestion() {
        val person = Person(PersonId("p1"), PersonKind.PERSON, "Ana", documentCount = 2, createdAt = stamp, updatedAt = stamp)
        val soon = PersonDocument(document("d1", "Passport"), expiresAt = stamp + 20.days)
        val unset = PersonDocument(document("d2", "Driving licence"), expiresAt = null)
        screenshot.setContent {
            PersonContent(
                state = PersonUiState(
                    loaded = true,
                    person = person,
                    documents = listOf(soon, unset),
                    assignable = listOf(document("d3", "Visa")),
                    now = stamp,
                    suggestions = mapOf(
                        DocumentId("d2") to
                            ExpirySuggester.Suggestion(LocalDate.of(2031, 4, 2), "Valid until 2031-04-02", fromKeyword = true),
                    ),
                ),
                onAction = {},
                onBack = {},
                onOpenDocument = {},
            )
        }
        screenshot.capture("person_page_reminder_and_suggestion")
    }

    @Test
    fun kitsWhenEmptyAndWithAKit() {
        screenshot.setContent {
            KitsContent(
                state = KitsUiState(
                    kits = listOf(
                        Kit(
                            KitId("k1"),
                            "Visa for Japan",
                            KitTemplate.VISA,
                            sizeCapBytes = 2_097_152L,
                            itemCount = 5,
                            filledCount = 2,
                            createdAt = stamp,
                            updatedAt = stamp,
                        ),
                    ),
                    loaded = true,
                ),
                onCreate = { _, _, _ -> },
                onBack = {},
                onOpenKit = {},
            )
        }
        screenshot.capture("kits_with_a_visa_kit")
    }

    @Test
    fun aKitsChecklistWithFilledAndEmptyLines() {
        val kit =
            Kit(
                KitId("k1"),
                "Visa for Japan",
                KitTemplate.VISA,
                sizeCapBytes = 1_048_576L,
                itemCount = 3,
                filledCount = 1,
                createdAt = stamp,
                updatedAt = stamp,
            )
        val photo = document("d1", "Passport photo")
        screenshot.setContent {
            KitContent(
                state = KitUiState(
                    loaded = true,
                    kit = kit,
                    items = listOf(
                        KitItem(
                            KitItemId("i1"),
                            kit.id,
                            "Passport photo",
                            templateKey = "visa_photo",
                            documentId = photo.id,
                            position = 0,
                            capBytes = null,
                        ),
                        KitItem(
                            KitItemId("i2"),
                            kit.id,
                            "Bank statement",
                            templateKey = "bank_statement",
                            documentId = null,
                            position = 1,
                            capBytes = 204_800L,
                        ),
                        KitItem(KitItemId("i3"), kit.id, "Itinerary", templateKey = null, documentId = null, position = 2, capBytes = null),
                    ),
                    documents = listOf(photo),
                ),
                onAction = {},
                onBack = {},
                onOpenDocument = {},
            )
        }
        screenshot.capture("kit_checklist")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
