// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The form designer's working copy (R11b-012): kept across a process death, dropped when the file changed, put over it on save. */
class FormDesignDraftTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun a_first_open_makes_a_fresh_copy_of_the_file() {
        val file = folder.newFile("form.pdf").apply { writeText("original") }
        val draft = FormDesignDraft(file)

        assertThat(draft.prepare()).isEqualTo(FormDesignDraft.Start.FRESH)
        assertThat(draft.copy.readText()).isEqualTo("original")
    }

    @Test
    fun a_copy_left_by_a_killed_session_is_restored_with_its_changes() {
        val file = folder.newFile("form.pdf").apply { writeText("original") }
        FormDesignDraft(file).prepare()
        // The session kept its fields into the copy, then the process died.
        FormDesignDraft(file).copy.appendText(" + fields")

        val again = FormDesignDraft(file)
        assertThat(again.prepare()).isEqualTo(FormDesignDraft.Start.RESTORED)
        assertThat(again.copy.readText()).isEqualTo("original + fields")
    }

    @Test
    fun a_copy_of_a_file_that_changed_since_is_dropped() {
        val file = folder.newFile("form.pdf").apply { writeText("original") }
        FormDesignDraft(file).prepare()
        FormDesignDraft(file).copy.appendText(" + fields")
        // Another tool wrote the file after the copy was made.
        file.writeText("edited elsewhere, longer")

        val again = FormDesignDraft(file)
        assertThat(again.prepare()).isEqualTo(FormDesignDraft.Start.DROPPED)
        assertThat(again.copy.readText()).isEqualTo("edited elsewhere, longer")
    }

    @Test
    fun a_copy_survives_a_time_stamp_change_to_the_file_whose_bytes_are_the_same() {
        val file = folder.newFile("form.pdf").apply { writeText("original") }
        FormDesignDraft(file).prepare()
        FormDesignDraft(file).copy.appendText(" + fields")
        // The file's time stamp moved (a copy or a restore), but its bytes did not: the placed fields are not thrown away (DT2-028).
        assertThat(file.setLastModified(file.lastModified() - 60_000L)).isTrue()

        val again = FormDesignDraft(file)
        assertThat(again.prepare()).isEqualTo(FormDesignDraft.Start.RESTORED)
        assertThat(again.copy.readText()).isEqualTo("original + fields")
    }

    @Test
    fun a_file_with_the_same_length_but_other_bytes_still_drops_the_copy() {
        val file = folder.newFile("form.pdf").apply { writeText("original") }
        FormDesignDraft(file).prepare()
        FormDesignDraft(file).copy.appendText(" + fields")
        // Another tool wrote different bytes of the same length.
        file.writeText("ORIGINAL")

        assertThat(FormDesignDraft(file).prepare()).isEqualTo(FormDesignDraft.Start.DROPPED)
    }

    @Test
    fun saving_puts_the_copy_over_the_file_and_leaving_removes_it() {
        val file = folder.newFile("form.pdf").apply { writeText("original") }
        val draft = FormDesignDraft(file)
        draft.prepare()
        draft.copy.appendText(" + fields")

        draft.publish()
        assertThat(file.readText()).isEqualTo("original + fields")
        // The copy is the file's own version again, so a reopen restores it as it is.
        assertThat(FormDesignDraft(file).prepare()).isEqualTo(FormDesignDraft.Start.RESTORED)

        draft.discard()
        assertThat(draft.copy.exists()).isFalse()
        assertThat(FormDesignDraft(file).prepare()).isEqualTo(FormDesignDraft.Start.FRESH)
    }
}
