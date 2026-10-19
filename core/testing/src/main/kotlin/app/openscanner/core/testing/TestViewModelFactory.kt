// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.testing

import androidx.lifecycle.ViewModel
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.MetroViewModelFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import kotlin.reflect.KClass

/**
 * A [MetroViewModelFactory] over ViewModels a test supplies (M1 plan 1.1-19).
 *
 * ## Why a test needs this at all
 *
 * Since 1.1-19 step 5 a screen builds its ViewModel from the **graph** rather than from parameters, so a
 * screenshot test can no longer hand it a repository and an actions object. What a test *can* do is provide
 * a different factory through `LocalViewModelFactoryProvider` — the same seam the shell uses — and this is
 * that factory.
 *
 * It is not a mock and it stubs nothing out: the ViewModels it returns are the real ones, built by the test
 * over a `FakeDocumentStore`. What the test replaces is **where the dependencies come from**, which is
 * exactly the seam the migration introduced.
 *
 * ## Usage
 *
 * ```kotlin
 * val factory = TestViewModelFactory(
 *     LibraryViewModel::class to { LibraryViewModel(repository, actions, PageMoves(repository)) },
 * )
 * screenshot.setContent {
 *     LocalViewModelFactoryProvider(factory) { LibraryScreen(...) }
 * }
 * ```
 *
 * The `KClass` is stated rather than inferred from the lambda, and that is deliberate: the factory looks
 * ViewModels up by `KClass`, so inferring the key from a return type would turn a mismatch between the two
 * into a `ClassCastException` inside a screen rather than a missing-key error at the seam.
 *
 * ## It overrides properties rather than calling a constructor
 *
 * `MetroViewModelFactory` is an **abstract class with no constructor parameters**: it declares the three
 * maps as protected abstract properties, and Metro's generated subclass supplies them. The first version
 * here passed them as named constructor arguments, which fails with
 * `No parameter with name 'viewModelProviders' found` — a message that reads like a typo and is really a
 * wrong shape.
 */
class TestViewModelFactory(
    vararg entries: Pair<KClass<out ViewModel>, () -> ViewModel>,
    /**
     * The assisted factories a test supplies, by the ViewModel class they create (phase 3.5: the page tools take their document
     * id through the creation extras, so their screens need one). Empty when the test has no assisted ViewModel.
     */
    assisted: Map<KClass<out ViewModel>, () -> ViewModelAssistedFactory> = emptyMap(),
) : MetroViewModelFactory() {
    override val viewModelProviders: Map<KClass<out ViewModel>, () -> ViewModel> = entries.toMap()

    override val assistedFactoryProviders:
        Map<KClass<out ViewModel>, () -> ViewModelAssistedFactory> = assisted

    override val manualAssistedFactoryProviders:
        Map<KClass<out ManualViewModelAssistedFactory>, () -> ManualViewModelAssistedFactory> = emptyMap()
}
