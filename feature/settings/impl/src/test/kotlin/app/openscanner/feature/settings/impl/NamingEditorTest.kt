// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import app.openscanner.core.datastore.naming.NamingSettings
import app.openscanner.core.domain.naming.NamingTemplate
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Locale

/** The naming editor's rules: what is saved, what is kept as a draft, what the preview says. */
class NamingEditorTest {
    private val english = Locale.forLanguageTag("en-GB")

    private fun state(saved: NamingSettings = NamingSettings.Default, draft: String? = null) =
        NamingEditor.state(saved, draft, english)

    @Test
    fun `a fresh install shows the default template, its preset and a preview of the example`() {
        val state = state()
        assertThat(state.enabled).isTrue()
        assertThat(state.template).isEqualTo(NamingTemplate.DEFAULT)
        assertThat(state.preset).isEqualTo(NamingPreset.DATE_ISSUER)
        assertThat(state.problems).isEmpty()
        assertThat(state.preview).isEqualTo("2026-10-17 Acme Ltd")
    }

    @Test
    fun `the saved template is shown when there is no draft`() {
        val state = state(saved = NamingSettings(template = "{issuer} {date:yyyy}"))
        assertThat(state.template).isEqualTo("{issuer} {date:yyyy}")
        assertThat(state.preset).isNull()
        assertThat(state.preview).isEqualTo("Acme Ltd 2026")
    }

    @Test
    fun `a draft with a problem is shown with that problem, and has no preview`() {
        val state = state(draft = "{date} {nonsense}")
        assertThat(state.template).isEqualTo("{date} {nonsense}")
        assertThat(state.problems).containsExactly(NamingTemplate.Problem.UnknownToken("nonsense"))
        assertThat(state.preview).isNull()
    }

    @Test
    fun `a draft overrides the saved template while it is being typed`() {
        val state = state(saved = NamingSettings(template = "{title}"), draft = "{issuer}")
        assertThat(state.template).isEqualTo("{issuer}")
        assertThat(state.preview).isEqualTo("Acme Ltd")
    }

    @Test
    fun `a preset is recognised by its text`() {
        NamingPreset.entries.forEach { preset ->
            assertThat(state(draft = preset.template).preset).isEqualTo(preset)
        }
    }

    @Test
    fun `a template that names nothing for the example has no preview and no problem`() {
        val state = state(draft = "{type}")
        assertThat(state.problems).isEmpty()
        assertThat(state.preview).isNull()
    }

    @Test
    fun `the enabled switch is the saved one`() {
        assertThat(state(saved = NamingSettings(enabled = false)).enabled).isFalse()
    }

    @Test
    fun `the default is stored as no template, so a reset and a fresh install are the same`() {
        assertThat(NamingEditor.stored(NamingTemplate.DEFAULT)).isNull()
        assertThat(NamingEditor.stored("{issuer}")).isEqualTo("{issuer}")
    }

    @Test
    fun `every preset is a template the engine accepts`() {
        NamingPreset.entries.forEach { preset ->
            assertThat(NamingTemplate.problems(preset.template)).isEmpty()
        }
    }

    @Test
    fun `the example document has the facts a real one carries`() {
        assertThat(NamingEditor.EXAMPLE.date).isNotNull()
        assertThat(NamingEditor.EXAMPLE.issuer).isNotNull()
        assertThat(NamingEditor.EXAMPLE.title).isNotNull()
    }
}
