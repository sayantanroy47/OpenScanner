// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.proactive

import app.openscanner.core.domain.extract.DateParser
import app.openscanner.core.domain.proactive.ChainStep
import app.openscanner.core.domain.proactive.DueKind
import app.openscanner.core.domain.proactive.DueRecord
import app.openscanner.core.domain.proactive.DueState
import app.openscanner.core.domain.proactive.EntityFinder
import app.openscanner.core.domain.proactive.LinkKind
import app.openscanner.core.domain.proactive.PageSetReport
import app.openscanner.core.domain.proactive.RelatedMatch
import app.openscanner.core.domain.proactive.RelatedReason
import app.openscanner.core.model.DocumentId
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
import java.util.Locale

/**
 * The proactive section of the details sheet, in every variant of the matrix (M6 6.3): the dates to remind, the things in the text,
 * the page warnings, the see-also and linked documents, and the reminder question.
 *
 * Baselines are not recorded here: the build pass records them (no Gradle in the implementation phase).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProactiveSectionScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `DesignGalleryScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private val documentId = DocumentId("doc-section")
    private val other = DocumentId("doc-other")
    private val today = LocalDate.of(2026, 10, 17)

    private fun dueRow(id: Long, state: DueState = DueState.SUGGESTED, reminderAt: Long? = null) = DueRecord(
        id = id,
        documentId = documentId,
        kind = DueKind.DUE,
        date = LocalDate.of(2026, 11, 1),
        literal = "1 Nov 2026",
        pageIndex = 0,
        confidence = 0.8f,
        state = state,
        reminderAt = reminderAt,
    )

    private fun entities() = EntityFinder.find(
        text = "Call +44 20 7946 0958 or write to ops@acme.com. Total €1.250,00 due 17.10.2026.",
        pageIndex = 0,
        locale = Locale.forLanguageTag("en-GB"),
        today = today,
    )

    private fun draw(state: ProactiveUiState) {
        screenshot.setContent {
            ProactiveSection(
                state = state,
                onAction = {},
                onOpenDocument = {},
                onMessage = {},
            )
        }
    }

    @Test
    fun a_suggested_date_with_its_reminder_calendar_task_and_dismiss_chips() {
        draw(ProactiveUiState(dueDates = listOf(dueRow(1L))))
        screenshot.capture("proactive_due_suggested")
    }

    @Test
    fun a_reminder_asks_for_its_confirmation_before_anything_is_set() {
        draw(
            ProactiveUiState(
                dueDates = listOf(dueRow(1L)),
                pendingReminder = dueRow(1L),
            ),
        )
        screenshot.capture("proactive_due_confirm")
    }

    @Test
    fun a_set_reminder_shows_when_it_fires_and_can_be_taken_back() {
        draw(
            ProactiveUiState(
                dueDates = listOf(dueRow(1L, DueState.REMINDER_SET, reminderAt = 1_761_000_000_000L)),
            ),
        )
        screenshot.capture("proactive_due_reminder_set")
    }

    @Test
    fun the_text_offers_its_actions_for_each_thing_found() {
        draw(ProactiveUiState(entities = entities()))
        screenshot.capture("proactive_text_actions")
    }

    @Test
    fun page_warnings_name_the_missing_repeated_and_blank_pages() {
        draw(
            ProactiveUiState(
                pageSet = PageSetReport(
                    numbered = 3,
                    expectedTotal = 4,
                    missing = listOf(3),
                    duplicated = listOf(2),
                    blankPages = listOf(4),
                ),
            ),
        )
        screenshot.capture("proactive_page_warnings")
    }

    @Test
    fun see_also_and_the_link_chain_show_the_reasons_and_the_linked_documents() {
        draw(
            ProactiveUiState(
                related = listOf(RelatedMatch(other, setOf(RelatedReason.SHARED_REFERENCE, RelatedReason.SAME_ISSUER), 5)),
                titles = mapOf(other to "Acme invoice 1042"),
                chain = listOf(
                    ChainStep(documentId = documentId, depth = 0, kind = null, forward = true),
                    ChainStep(documentId = other, depth = 1, kind = LinkKind.PAYMENT_FOR, forward = true),
                ),
            ),
        )
        screenshot.capture("proactive_related_links")
    }

    @Test
    fun the_link_picker_offers_the_kinds_and_the_documents() {
        draw(ProactiveUiState(linking = true, linkChoices = emptyList()))
        screenshot.capture("proactive_link_picker")
    }

    @Test
    fun a_date_read_by_the_reader_is_the_one_the_section_shows() {
        val read = DateParser.find("Due 17.10.2026", Locale.forLanguageTag("en-GB"), today).single()
        draw(ProactiveUiState(dueDates = listOf(dueRow(1L).copy(date = read.date, literal = read.literal))))
        screenshot.capture("proactive_due_read_by_reader")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
