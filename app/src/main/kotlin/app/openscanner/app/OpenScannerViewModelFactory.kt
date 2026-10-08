// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import androidx.lifecycle.ViewModel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.MetroViewModelFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import kotlin.reflect.KClass

/**
 * The app's ViewModel factory (M1 plan 1.1-19, ADR-0008).
 *
 * **This class exists because `ViewModelGraph` does not supply one.** The interface in
 * `metrox-viewmodel` declares *multibindings* — `viewModelProviders`, `assistedFactoryProviders`,
 * `manualAssistedFactoryProviders` — and a `metroViewModelFactory` accessor for them, so a graph that
 * implements it and stops there fails to compile with:
 *
 * ```
 * [Metro/MissingBinding] No binding found for MetroViewModelFactory
 *     MetroViewModelFactory is requested at app.openscanner.app.AppGraph.metroViewModelFactory
 * ```
 *
 * The three maps are bound by the interface; **the factory that reads them is the application's to
 * write.** That is worth stating because the error names the type and not the omission, and the
 * `metrox-viewmodel` README is where the requirement is actually written down.
 *
 * ## Why the constructor takes the maps rather than the graph
 *
 * These are Metro *multibindings*, so every `@ViewModelKey`-annotated ViewModel in the build — including
 * ones in feature modules this module has never heard of — arrives in them without anything being listed
 * here. That is the whole point of the migration: adding a screen means annotating its ViewModel, and
 * nothing in `app` changes.
 *
 * `@SingleIn(AppScope::class)` because a factory is stateless and the maps are already scoped: a fresh
 * instance per injection would rebuild three maps for nothing, and the ViewModel store is what actually
 * caches ViewModels.
 *
 * ## What the lazy function wrappers mean
 *
 * `() -> ViewModel` rather than `ViewModel` is what keeps a screen's ViewModel unconstructed until it is
 * asked for. The alternative — injecting `Map<KClass<out ViewModel>, ViewModel>` — would build every
 * ViewModel in the app on the first screen's creation, which is the opposite of the lazy graph ADR-0008
 * asks for.
 */
@Inject
@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
class OpenScannerViewModelFactory(
    override val viewModelProviders: Map<KClass<out ViewModel>, () -> ViewModel>,
    override val assistedFactoryProviders: Map<KClass<out ViewModel>, () -> ViewModelAssistedFactory>,
    override val manualAssistedFactoryProviders:
        Map<KClass<out ManualViewModelAssistedFactory>, () -> ManualViewModelAssistedFactory>,
) : MetroViewModelFactory() {
    /**
     * The ViewModel classes this build can create, by simple name.
     *
     * **A narrow accessor rather than a public map**, and the reason is that the map's value type —
     * `() -> ViewModel` — is exactly what the lazy wrappers exist to keep out of reach: anything holding
     * it can construct any screen's ViewModel at any time, which is the opposite of the lazy graph
     * ADR-0008 asks for. Kotlin's `override` also inherits `protected` from the base, so the map is not
     * visible from outside this class anyway.
     *
     * It exists because "which ViewModels did the compiler actually aggregate across module boundaries"
     * is otherwise unanswerable until a screen is opened on a device, and the answer being empty is
     * precisely what a silently-dropped contribution looks like.
     */
    fun knownViewModelNames(): List<String> = viewModelProviders.keys.mapNotNull { it.simpleName }.sorted()
}
