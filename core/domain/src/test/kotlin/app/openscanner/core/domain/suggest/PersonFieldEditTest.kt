// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.suggest

import app.openscanner.core.domain.fields.FieldKind
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.TemporaryFileStoreRule
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** A value the person types into a custom field on the document screen: canonical, refused when it does not parse, and undoable. */
class PersonFieldEditTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val world by lazy { SuggestionFixture(temp) }
    private val doc = DocumentId("doc-1")

    @Test
    fun `a typed value is stored in its canonical form, recorded as the person's edit, and undone by one undo`() = runTest {
        val date = world.fields.addDef("receipt", "Expiry date", FieldKind.DATE)!!
        val changeId = world.actions.setFieldByPerson(doc, date.id, "14.03.2026").getOrNull()!!
        assertThat(world.fields.valuesOf(doc)[date.id]?.value).isEqualTo("2026-03-14")

        val change = world.suggestions.change(changeId)!!
        assertThat(change.source).isEqualTo(ChangeSource.PERSON)
        assertThat(change.kind).isEqualTo(SuggestionKinds.field(date.id))
        assertThat(change.oldValue).isEmpty()
        assertThat(change.newValue).isEqualTo("2026-03-14")

        assertThat(world.actions.undo(changeId).isSuccess).isTrue()
        assertThat(world.fields.valuesOf(doc)).doesNotContainKey(date.id)
        assertThat(world.suggestions.change(changeId)?.isUndone).isTrue()
    }

    @Test
    fun `a value that does not parse as the field's kind is refused and nothing is recorded`() = runTest {
        val quantity = world.fields.addDef("receipt", "Quantity", FieldKind.NUMBER)!!
        val result = world.actions.setFieldByPerson(doc, quantity.id, "about twelve")
        assertThat(result.isSuccess).isFalse()
        assertThat(world.fields.valuesOf(doc)).isEmpty()
        assertThat(world.suggestions.observeHistory().first()).isEmpty()
    }

    @Test
    fun `saving the value the field already has records nothing`() = runTest {
        val quantity = world.fields.addDef("receipt", "Quantity", FieldKind.NUMBER)!!
        world.actions.setFieldByPerson(doc, quantity.id, "12")
        val again = world.actions.setFieldByPerson(doc, quantity.id, "12")
        assertThat(again.isSuccess).isTrue()
        assertThat(again.getOrNull()).isNull()
        assertThat(world.suggestions.observeHistory().first()).hasSize(1)
    }

    @Test
    fun `replacing a value records the old and the new, and undo puts the old one back`() = runTest {
        val policy = world.fields.addDef("receipt", "Policy no", FieldKind.TEXT)!!
        world.actions.setFieldByPerson(doc, policy.id, "4411-22")
        val changeId = world.actions.setFieldByPerson(doc, policy.id, "4411-23").getOrNull()!!
        val change = world.suggestions.change(changeId)!!
        assertThat(change.oldValue).isEqualTo("4411-22")
        assertThat(change.newValue).isEqualTo("4411-23")

        world.actions.undo(changeId)
        assertThat(world.fields.valuesOf(doc)[policy.id]?.value).isEqualTo("4411-22")
    }

    @Test
    fun `clearing a value records what it was, and undo restores it`() = runTest {
        val policy = world.fields.addDef("receipt", "Policy no", FieldKind.TEXT)!!
        world.actions.setFieldByPerson(doc, policy.id, "4411-22")
        val changeId = world.actions.clearFieldByPerson(doc, policy.id).getOrNull()!!
        assertThat(world.fields.valuesOf(doc)).doesNotContainKey(policy.id)
        assertThat(world.suggestions.change(changeId)?.oldValue).isEqualTo("4411-22")

        world.actions.undo(changeId)
        assertThat(world.fields.valuesOf(doc)[policy.id]?.value).isEqualTo("4411-22")
    }

    @Test
    fun `clearing an empty field records nothing`() = runTest {
        val policy = world.fields.addDef("receipt", "Policy no", FieldKind.TEXT)!!
        val result = world.actions.clearFieldByPerson(doc, policy.id)
        assertThat(result.isSuccess).isTrue()
        assertThat(result.getOrNull()).isNull()
        assertThat(world.suggestions.observeHistory().first()).isEmpty()
    }

    @Test
    fun `a choice is saved as the option as it is written, and an option that is not on the list is refused`() = runTest {
        val paid = world.fields.addDef("invoice", "Paid", FieldKind.CHOICE, listOf("Yes", "No"))!!
        world.actions.setFieldByPerson(doc, paid.id, "no")
        assertThat(world.fields.valuesOf(doc)[paid.id]?.value).isEqualTo("No")
        assertThat(world.actions.setFieldByPerson(doc, paid.id, "maybe").isSuccess).isFalse()
    }

    @Test
    fun `a field that does not exist is refused`() = runTest {
        assertThat(world.actions.setFieldByPerson(doc, "no-such-field", "x").isSuccess).isFalse()
    }
}
