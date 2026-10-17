// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.suggest

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SuggestionModelTest {
    private fun proposal(
        confidence: Float = 0.9f,
        validated: Boolean = false,
        learned: Boolean = false,
    ) = Proposal(
        kind = SuggestionKinds.CORRESPONDENT,
        value = "Acme",
        confidence = confidence,
        reason = Reason(Reason.LETTERHEAD_CORRESPONDENT, "Acme Ltd"),
        validated = validated,
        learned = learned,
    )

    @Test
    fun `a validated proposal at the threshold applies on its own`() {
        assertThat(SuggestionPolicy.route(proposal(confidence = SuggestionPolicy.AUTO_APPLY, validated = true))).isEqualTo(Route.APPLY)
    }

    @Test
    fun `a validated proposal just below the threshold waits in the inbox`() {
        val below = SuggestionPolicy.AUTO_APPLY - 0.01f
        assertThat(SuggestionPolicy.route(proposal(confidence = below, validated = true))).isEqualTo(Route.SUGGEST)
    }

    @Test
    fun `an unvalidated proposal waits however confident it is`() {
        assertThat(SuggestionPolicy.route(proposal(confidence = 1f, validated = false))).isEqualTo(Route.SUGGEST)
    }

    @Test
    fun `a learned guess waits however confident and validated it is, because it was a guess`() {
        assertThat(SuggestionPolicy.route(proposal(confidence = 1f, validated = true, learned = true))).isEqualTo(Route.SUGGEST)
    }

    @Test
    fun `the learner offers a guess only above its own floor, which is below the auto-apply threshold`() {
        assertThat(SuggestionPolicy.LEARN_OFFER).isLessThan(SuggestionPolicy.AUTO_APPLY)
    }

    @Test
    fun `a reason and its quoted text survive the round trip through storage`() {
        val reason = Reason(Reason.DATE_UNLABELLED, "14/03/2026")
        assertThat(Reason.decode(reason.encode())).isEqualTo(reason)
    }

    @Test
    fun `a reason with no quoted text is stored as its code alone`() {
        val reason = Reason(Reason.LEARNED_LABEL)
        assertThat(reason.encode()).isEqualTo(Reason.LEARNED_LABEL)
        assertThat(Reason.decode(reason.encode())).isEqualTo(reason)
    }

    @Test
    fun `a stored reason whose text contains the separator is read back in full`() {
        val reason = Reason(Reason.TITLE_LINE, "Subject: a\u001Fb")
        assertThat(Reason.decode(reason.encode())).isEqualTo(reason)
    }

    @Test
    fun `the id of a suggestion is the same every time for the same document, kind and value`() {
        val first = suggestionId("doc-1", SuggestionKinds.DATE, "2026-03-14")
        assertThat(suggestionId("doc-1", SuggestionKinds.DATE, "2026-03-14")).isEqualTo(first)
        assertThat(first).hasLength(40)
    }

    @Test
    fun `a different document, kind or value gives a different id`() {
        val base = suggestionId("doc-1", SuggestionKinds.DATE, "2026-03-14")
        assertThat(suggestionId("doc-2", SuggestionKinds.DATE, "2026-03-14")).isNotEqualTo(base)
        assertThat(suggestionId("doc-1", SuggestionKinds.TITLE, "2026-03-14")).isNotEqualTo(base)
        assertThat(suggestionId("doc-1", SuggestionKinds.DATE, "2026-03-15")).isNotEqualTo(base)
    }

    @Test
    fun `a custom field kind is the field's id after its prefix, and only then`() {
        val kind = SuggestionKinds.field("f-1")
        assertThat(kind).isEqualTo("FIELD:f-1")
        assertThat(SuggestionKinds.fieldIdOf(kind)).isEqualTo("f-1")
        assertThat(SuggestionKinds.fieldIdOf(SuggestionKinds.DATE)).isNull()
    }

    @Test
    fun `only the classifier's kinds are learned, and they are the ones that never apply on their own`() {
        assertThat(SuggestionKinds.LEARNED).containsExactly(
            SuggestionKinds.FOLDER,
            SuggestionKinds.TAG,
            SuggestionKinds.TYPE,
            SuggestionKinds.CORRESPONDENT,
        )
    }
}
