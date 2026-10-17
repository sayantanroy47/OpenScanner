// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.formdesigner.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.domain.pdf.FormDesignOpenResult
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.core.testing.TestViewModelFactory
import app.openscanner.core.ui.LocalViewModelFactoryProvider
import app.openscanner.engine.pdf.form.FormFieldType
import app.openscanner.engine.pdf.viewer.PdfRect
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The form designer in its three states: a page with its fields, the password gate, and the tab order sheet (M4 4.2). The baselines are
 * recorded by the orchestrator's build pass; these tests only take the pictures.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FormDesignerScreenshotTest(private val variant: ThemeVariant) {
    private val screenshot = OsScreenshotRule(variant)

    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @Before
    fun setMainDispatcher() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun resetMainDispatcher() {
        Dispatchers.resetMain()
    }

    private val id = DocumentId("doc")

    private fun fieldsOnPage(api: FakeFormDesignApi) {
        api.session.put(
            widget(1, 0, "name", FormFieldType.TEXT, PdfRect(72f, 120f, 360f, 140f)),
            widget(2, 0, "agree", FormFieldType.CHECKBOX, PdfRect(72f, 170f, 86f, 184f)),
            widget(3, 0, "signature", FormFieldType.SIGNATURE, PdfRect(72f, 640f, 300f, 700f)),
        )
    }

    @Test
    fun pageWithFields() {
        val api = FakeFormDesignApi()
        fieldsOnPage(api)
        val viewModel = FormDesignerViewModel(id, api)
        render(viewModel, "pdf_form_designer_page")
    }

    @Test
    fun passwordGate() {
        val api = FakeFormDesignApi()
        api.answer = { FormDesignOpenResult.PasswordRequired }
        val viewModel = FormDesignerViewModel(id, api)
        render(viewModel, "pdf_form_designer_password")
    }

    @Test
    fun tabOrderSheet() {
        val api = FakeFormDesignApi()
        fieldsOnPage(api)
        val viewModel = FormDesignerViewModel(id, api)
        viewModel.onAction(FormDesignerAction.OpenSheet(DesignSheet.TAB_ORDER))
        render(viewModel, "pdf_form_designer_tab_order")
    }

    private fun render(viewModel: FormDesignerViewModel, name: String) {
        screenshot.setContent {
            LocalViewModelFactoryProvider(
                TestViewModelFactory(assisted = mapOf(FormDesignerViewModel::class to { assistedFactoryOf(viewModel) })),
            ) {
                FormDesignerScreen(documentId = id, onBack = {})
            }
        }
        screenshot.capture(name)
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}

/** Hands an arranged ViewModel to the screen, which otherwise builds its own from the creation extras. */
private fun assistedFactoryOf(viewModel: ViewModel): ViewModelAssistedFactory = object : ViewModelAssistedFactory {
    override fun create(extras: CreationExtras): ViewModel = viewModel
}
