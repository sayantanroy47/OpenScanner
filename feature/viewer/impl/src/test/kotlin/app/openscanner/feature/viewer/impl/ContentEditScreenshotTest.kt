// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.CreationExtras
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.TestViewModelFactory
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.core.ui.LocalViewModelFactoryProvider
import app.openscanner.engine.pdf.PdfReadResult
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
import java.io.File

/**
 * The content editor with a line selected in edit-text mode and a change queued (phase 5.5, screenshot tests, every theme variant).
 * Written, not run: the baselines are not recorded here, the orchestrator's pass records them.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ContentEditScreenshotTest(
    private val variant: ThemeVariant,
) {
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

    @Test
    fun editTextWithAChangeQueued() {
        val id = DocumentId("doc")
        val library = FakeViewerLibrary(file = File("doc.pdf"), titles = mapOf(id to "Contract"))
        val tools = FakeContentTools().apply {
            linesByPage[0] = listOf(
                line("Hello, the contract starts today", top = 60f, right = 180f),
                line("The second line of the page", top = 90f, right = 170f),
            )
            imagesAnswer = PdfReadResult.Read(listOf(picture(0, "Im1", left = 40f, top = 150f, width = 120f, height = 160f)))
        }
        val recovery = FileAnnotationRecovery(kotlin.io.path.createTempDirectory("recovery").toFile())
        val viewModel = ContentEditViewModel(id, library, tools, FakeContentEngine(pageCount = 3), recovery)
        viewModel.onAction(ContentEditAction.SetMode(ContentEditMode.EDIT_TEXT))
        viewModel.onAction(ContentEditAction.Tap(40f, 66f))
        viewModel.onAction(ContentEditAction.SetDraftText("Hello, the contract starts on Monday"))
        viewModel.onAction(ContentEditAction.QueueText)
        screenshot.setContent {
            LocalViewModelFactoryProvider(
                TestViewModelFactory(assisted = mapOf(ContentEditViewModel::class to { assistedFactoryOf(viewModel) })),
            ) {
                ContentEditScreen(documentId = id, onBack = {})
            }
        }
        // The screen reads its font off the main thread, and Save is offered only once it has. Taken before that, the baseline showed
        // Save switched off in some runs and on in others, and the check failed by chance.
        screenshot.compose.waitUntil(timeoutMillis = 10_000) {
            screenshot.compose.onAllNodes(hasText("Save changes") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        screenshot.capture("pdf_content_edit_queued")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}

/** Hands an already-arranged ViewModel to the screen, which builds its ViewModel from its creation extras. */
private fun assistedFactoryOf(viewModel: ViewModel): ViewModelAssistedFactory = object : ViewModelAssistedFactory {
    override fun create(extras: CreationExtras): ViewModel = viewModel
}
