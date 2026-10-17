// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.inbox.impl

import androidx.compose.ui.Modifier
import app.openscanner.core.domain.correspondent.Correspondent
import app.openscanner.core.domain.extract.PageBox
import app.openscanner.core.domain.fields.CustomFieldDef
import app.openscanner.core.domain.fields.FieldKind
import app.openscanner.core.domain.suggest.AiChange
import app.openscanner.core.domain.suggest.ChangeSource
import app.openscanner.core.domain.suggest.Evidence
import app.openscanner.core.domain.suggest.Reason
import app.openscanner.core.domain.suggest.Suggestion
import app.openscanner.core.domain.suggest.SuggestionKinds
import app.openscanner.core.domain.suggest.SuggestionStatus
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The review inbox in the matrix (M6 6.1): each of its four tabs with data, and the empty review. The screen is drawn from
 * [InboxContent] over a state, so no repository is needed. Baselines are recorded by the build pass, not in this phase.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InboxScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `SettingsScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private val document = DocumentId("doc-1")

    private val pending = listOf(
        Suggestion(
            id = "s-1",
            documentId = document,
            kind = SuggestionKinds.DATE,
            value = "2026-03-14",
            targetId = null,
            confidence = 0.6f,
            reason = Reason(Reason.DATE_UNLABELLED, "14/03/2026"),
            evidence = Evidence("page-1", 0, PageBox(0.1f, 0.45f, 0.5f, 0.5f)),
            status = SuggestionStatus.PENDING,
            createdAt = 1L,
            resolvedAt = null,
        ),
        Suggestion(
            id = "s-2",
            documentId = document,
            kind = SuggestionKinds.CORRESPONDENT,
            value = "Acme Ltd",
            targetId = null,
            confidence = 0.8f,
            reason = Reason(Reason.LETTERHEAD_CORRESPONDENT, "Acme Ltd"),
            evidence = null,
            status = SuggestionStatus.PENDING,
            createdAt = 2L,
            resolvedAt = null,
        ),
    )

    private val history = listOf(
        AiChange(
            id = "c-1",
            documentId = document,
            kind = SuggestionKinds.NAME,
            source = ChangeSource.AUTO,
            oldValue = "Scan 14:03",
            newValue = "2026-03-14 Acme Ltd",
            suggestionId = null,
            createdAt = 3L,
            undoneAt = null,
        ),
    )

    private val people = listOf(Correspondent(id = "k-1", name = "Acme Ltd", taxId = null, iban = null, documentCount = 2))

    private val fieldDefs = listOf(
        CustomFieldDef(id = "f-1", docType = "receipt", name = "Policy no", kind = FieldKind.TEXT, choices = emptyList(), sortOrder = 0),
    )

    private fun show(state: InboxState) {
        screenshot.setContent {
            InboxContent(
                state = state,
                onAction = {},
                pageImage = { null },
                modifier = Modifier,
            )
        }
    }

    @Test
    fun reviewWithSuggestions() {
        show(InboxState(tab = InboxTab.REVIEW, pending = pending, editing = null))
        screenshot.capture("inbox_review")
    }

    @Test
    fun reviewEmpty() {
        show(InboxState(tab = InboxTab.REVIEW))
        screenshot.capture("inbox_review_empty")
    }

    @Test
    fun historyWithAnAutomaticRename() {
        show(InboxState(tab = InboxTab.HISTORY, history = history))
        screenshot.capture("inbox_history")
    }

    @Test
    fun peopleWithAnOpenCorrespondent() {
        show(InboxState(tab = InboxTab.PEOPLE, correspondents = people, openCorrespondent = "k-1"))
        screenshot.capture("inbox_people")
    }

    @Test
    fun fieldsForAReceipt() {
        show(InboxState(tab = InboxTab.FIELDS, docType = DocumentType.RECEIPT, fieldDefs = fieldDefs))
        screenshot.capture("inbox_fields")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
