// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.openscanner.core.datastore.SettingsStoreFactory
import app.openscanner.core.datastore.naming.NamingSettings
import app.openscanner.core.domain.naming.NamingTemplate
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The naming settings ViewModel (M1 2.3-01): what the person's actions save, and what the section shows after them.
 *
 * The store is the real one, in the temporary folder Robolectric makes for each test. The ViewModel's state is shared while
 * something collects it, so every read waits for the state it expects instead of reading the last value, and a save is awaited
 * on the store rather than slept for.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
class NamingSettingsViewModelTest {
    private val factory = SettingsStoreFactory(
        context = ApplicationProvider.getApplicationContext<Application>(),
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel() = NamingSettingsViewModel(factory)

    /** The section's state, once it satisfies [until]. */
    private fun NamingSettingsViewModel.stateWhere(until: (NamingSettingsState) -> Boolean): NamingSettingsState =
        runBlocking { withTimeout(WAIT_MILLIS) { state.first(until) } }

    /** The saved settings, once they satisfy [until]. */
    private fun savedWhere(until: (NamingSettings) -> Boolean): NamingSettings = runBlocking {
        val store = factory.create("naming", NamingSettings.serializer(), NamingSettings.Default)
        withTimeout(WAIT_MILLIS) { store.flow.first(until) }
    }

    @Test
    fun a_fresh_install_shows_the_default_template_and_its_preset() {
        val state = viewModel().stateWhere { true }
        assertThat(state.enabled).isTrue()
        assertThat(state.template).isEqualTo(NamingTemplate.DEFAULT)
        assertThat(state.preset).isEqualTo(NamingPreset.DATE_ISSUER)
        assertThat(state.problems).isEmpty()
    }

    @Test
    fun picking_a_preset_saves_it() {
        val model = viewModel()
        model.onAction(NamingSettingsAction.PickPreset(NamingPreset.ISSUER_DATE))
        assertThat(model.stateWhere { it.preset == NamingPreset.ISSUER_DATE }.template)
            .isEqualTo(NamingPreset.ISSUER_DATE.template)
        assertThat(savedWhere { it.template == NamingPreset.ISSUER_DATE.template }.template)
            .isEqualTo(NamingPreset.ISSUER_DATE.template)
    }

    @Test
    fun a_usable_template_is_saved_and_previewed_on_the_example_document() {
        val model = viewModel()
        model.onAction(NamingSettingsAction.EditTemplate("{issuer} {date:yyyy}"))
        val state = model.stateWhere { it.template == "{issuer} {date:yyyy}" }
        assertThat(state.problems).isEmpty()
        assertThat(state.preview).isEqualTo("Acme Ltd 2026")
        assertThat(savedWhere { it.template == "{issuer} {date:yyyy}" }.template).isEqualTo("{issuer} {date:yyyy}")
    }

    @Test
    fun a_template_with_a_problem_stays_in_the_field_and_is_not_saved() {
        val model = viewModel()
        model.onAction(NamingSettingsAction.EditTemplate("{date} {nonsense}"))
        val state = model.stateWhere { it.template == "{date} {nonsense}" }
        assertThat(state.problems).containsExactly(NamingTemplate.Problem.UnknownToken("nonsense"))
        assertThat(state.preview).isNull()
        // Nothing was written: the saved template is still the default, which is stored as no template at all.
        assertThat(savedWhere { true }.template).isNull()
    }

    @Test
    fun a_problem_is_cleared_when_the_template_is_fixed_and_then_saved() {
        val model = viewModel()
        model.onAction(NamingSettingsAction.EditTemplate("{date:HH:mm}"))
        assertThat(model.stateWhere { it.template == "{date:HH:mm}" }.problems).hasSize(1)
        model.onAction(NamingSettingsAction.EditTemplate("{date:yyyy}"))
        assertThat(model.stateWhere { it.template == "{date:yyyy}" }.problems).isEmpty()
        assertThat(savedWhere { it.template == "{date:yyyy}" }.template).isEqualTo("{date:yyyy}")
    }

    @Test
    fun the_default_is_stored_as_no_template_so_a_reset_matches_a_fresh_install() {
        val model = viewModel()
        model.onAction(NamingSettingsAction.EditTemplate("{issuer}"))
        savedWhere { it.template == "{issuer}" }
        model.onAction(NamingSettingsAction.EditTemplate(NamingTemplate.DEFAULT))
        assertThat(savedWhere { it.template == null }.template).isNull()
    }

    @Test
    fun use_the_default_clears_a_custom_template_and_any_draft() {
        val model = viewModel()
        model.onAction(NamingSettingsAction.EditTemplate("{issuer}"))
        savedWhere { it.template == "{issuer}" }
        model.onAction(NamingSettingsAction.EditTemplate("{nonsense}"))
        model.stateWhere { it.template == "{nonsense}" }
        model.onAction(NamingSettingsAction.UseDefault)
        val state = model.stateWhere { it.template == NamingTemplate.DEFAULT }
        assertThat(state.problems).isEmpty()
        assertThat(savedWhere { it.template == null }.template).isNull()
    }

    @Test
    fun the_switch_saves_whether_documents_are_named() {
        val model = viewModel()
        model.onAction(NamingSettingsAction.SetEnabled(false))
        assertThat(model.stateWhere { !it.enabled }.enabled).isFalse()
        assertThat(savedWhere { !it.enabled }.enabled).isFalse()
        model.onAction(NamingSettingsAction.SetEnabled(true))
        assertThat(savedWhere { it.enabled }.enabled).isTrue()
    }

    @Test
    fun a_new_viewmodel_starts_from_what_was_saved() {
        val first = viewModel()
        first.onAction(NamingSettingsAction.PickPreset(NamingPreset.DATE_TITLE))
        savedWhere { it.template == NamingPreset.DATE_TITLE.template }
        assertThat(viewModel().stateWhere { it.preset == NamingPreset.DATE_TITLE }.preset)
            .isEqualTo(NamingPreset.DATE_TITLE)
    }

    private companion object {
        const val WAIT_MILLIS = 5_000L
    }
}
