// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.fields

import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.FakeSuggestStore
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** R08a-012: removing a field removes its values on every document, and leaves the other fields' values alone. */
class CustomFieldRemovalTest {
    @Test
    fun removing_a_field_removes_its_values_on_every_document() = runTest {
        val store = FakeSuggestStore()
        var next = 0
        val fields = CustomFieldRepository(store.customFields, TestDispatchers(eager = true), now = { 1L }, newId = { "f${next++}" })
        val policy = checkNotNull(fields.addDef("INSURANCE", "Policy no", FieldKind.TEXT))
        val insurer = checkNotNull(fields.addDef("INSURANCE", "Insurer", FieldKind.TEXT))
        val a = DocumentId("dA")
        val b = DocumentId("dB")
        assertThat(fields.setValue(a, policy.id, "P-1", ValueSource.PERSON)).isTrue()
        assertThat(fields.setValue(b, policy.id, "P-2", ValueSource.PERSON)).isTrue()
        assertThat(fields.setValue(a, insurer.id, "Acme", ValueSource.PERSON)).isTrue()

        fields.removeDef(policy.id)

        assertThat(fields.defById(policy.id)).isNull()
        assertThat(fields.valuesOf(a).keys).containsExactly(insurer.id)
        assertThat(fields.valuesOf(b)).isEmpty()
    }
}
