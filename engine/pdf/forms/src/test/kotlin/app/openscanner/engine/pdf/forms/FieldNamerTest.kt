// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import app.openscanner.engine.pdf.form.FormDesignKind
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FieldNamerTest {
    @Test
    fun `a label becomes lower-case words joined by underscores`() {
        assertThat(FieldNamer.clean("Date of Birth")).isEqualTo("date_of_birth")
    }

    @Test
    fun `punctuation and runs of spaces collapse to one underscore`() {
        assertThat(FieldNamer.clean("  Name:  (first)  ")).isEqualTo("name_first")
    }

    @Test
    fun `a dot never survives into a name, because a dot makes a hierarchy`() {
        assertThat(FieldNamer.clean("Mr. J.Smith")).doesNotContain(".")
        assertThat(FieldNamer.clean("Mr. J.Smith")).isEqualTo("mr_j_smith")
    }

    @Test
    fun `letters from other scripts are kept`() {
        assertThat(FieldNamer.clean("Adresse de l'élève")).isEqualTo("adresse_de_l_élève")
    }

    @Test
    fun `a name is cut to the maximum length without a trailing underscore`() {
        val long = "word ".repeat(40)
        val cleaned = FieldNamer.clean(long)
        assertThat(cleaned.length).isAtMost(FieldNamer.MAX_LENGTH)
        assertThat(cleaned.endsWith("_")).isFalse()
    }

    @Test
    fun `text with nothing to keep cleans to empty`() {
        assertThat(FieldNamer.clean("  ::: ")).isEmpty()
    }

    @Test
    fun `a missing or empty label gets the default name of the kind`() {
        assertThat(FieldNamer.suggest(null, FormDesignKind.CHECKBOX, emptySet())).isEqualTo("checkbox")
        assertThat(FieldNamer.suggest("  ", FormDesignKind.SIGNATURE, emptySet())).isEqualTo("signature")
        assertThat(FieldNamer.suggest(null, FormDesignKind.TEXT, emptySet())).isEqualTo("text_field")
    }

    @Test
    fun `every kind has a default name`() {
        FormDesignKind.entries.forEach { kind ->
            assertThat(FieldNamer.defaultFor(kind)).isNotEmpty()
        }
    }

    @Test
    fun `a name already taken gets the smallest free number`() {
        assertThat(FieldNamer.unique("name", setOf("name"))).isEqualTo("name_2")
        assertThat(FieldNamer.unique("name", setOf("name", "name_2"))).isEqualTo("name_3")
        assertThat(FieldNamer.unique("name", setOf("name_2"))).isEqualTo("name")
    }

    @Test
    fun `suggest keeps the label's name when it is free`() {
        assertThat(FieldNamer.suggest("Email", FormDesignKind.TEXT, setOf("phone"))).isEqualTo("email")
    }
}
