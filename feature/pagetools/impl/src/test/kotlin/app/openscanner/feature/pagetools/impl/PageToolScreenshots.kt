// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.CreationExtras
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import org.junit.After
import org.junit.Before
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain

/**
 * Hands an already-arranged ViewModel to a screen that builds its ViewModel from its creation extras. The screenshot tests use it so
 * the photographed state is the one the test set up, and the document id in the extras is not checked (the test knows it).
 */
internal fun assistedFactoryOf(viewModel: ViewModel): ViewModelAssistedFactory = object : ViewModelAssistedFactory {
    override fun create(extras: CreationExtras): ViewModel = viewModel
}

/** The main dispatcher the ViewModels' scopes run on, unconfined so an arranged state is ready before the first capture. */
internal abstract class PageToolScreenshotSetup {
    @Before
    fun setMainDispatcher() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun resetMainDispatcher() {
        Dispatchers.resetMain()
    }
}
