// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.inbox.impl

import app.openscanner.core.domain.fields.FieldKind
import app.openscanner.core.domain.suggest.SuggestionKinds
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The inbox's rules: which suggestions a person can type a value into, and what a new custom field must satisfy. */
class InboxRulesTest {
    @Test
    fun `a name, a title, a date, a correspondent and a custom field can be edited`() {
        listOf(
            SuggestionKinds.NAME,
            SuggestionKinds.TITLE,
            SuggestionKinds.DATE,
            SuggestionKinds.CORRESPONDENT,
            SuggestionKinds.field("f-1"),
        ).forEach { assertThat(InboxRules.editable(it)).isTrue() }
    }

    @Test
    fun `a folder, a tag and a type are chosen from a list, so they are accepted or rejected but not typed`() {
        listOf(SuggestionKinds.FOLDER, SuggestionKinds.TAG, SuggestionKinds.TYPE).forEach {
            assertThat(InboxRules.editable(it)).isFalse()
        }
    }

    @Test
    fun `a suggestion kind this build does not know is not editable, and is still shown`() {
        assertThat(InboxRules.editable("SOMETHING_NEW")).isFalse()
    }

    @Test
    fun `a new field needs a name that is not blank and not already used on its type, ignoring case`() {
        assertThat(InboxRules.newFieldIsValid("Policy no", FieldKind.TEXT, emptyList(), emptyList())).isTrue()
        assertThat(InboxRules.newFieldIsValid("   ", FieldKind.TEXT, emptyList(), emptyList())).isFalse()
        assertThat(InboxRules.newFieldIsValid("policy NO", FieldKind.TEXT, emptyList(), listOf("Policy no"))).isFalse()
    }

    @Test
    fun `a field name longer than the repository allows is refused`() {
        assertThat(InboxRules.newFieldIsValid("x".repeat(61), FieldKind.TEXT, emptyList(), emptyList())).isFalse()
        assertThat(InboxRules.newFieldIsValid("x".repeat(60), FieldKind.TEXT, emptyList(), emptyList())).isTrue()
    }

    @Test
    fun `a choice field needs at least two different options`() {
        assertThat(InboxRules.newFieldIsValid("Paid", FieldKind.CHOICE, listOf("Yes"), emptyList())).isFalse()
        assertThat(InboxRules.newFieldIsValid("Paid", FieldKind.CHOICE, listOf("Yes", "Yes", " "), emptyList())).isFalse()
        assertThat(InboxRules.newFieldIsValid("Paid", FieldKind.CHOICE, listOf("Yes", "No"), emptyList())).isTrue()
    }

    @Test
    fun `options are not required for a kind that is not a choice`() {
        assertThat(InboxRules.newFieldIsValid("Amount", FieldKind.MONEY, emptyList(), emptyList())).isTrue()
    }
}
