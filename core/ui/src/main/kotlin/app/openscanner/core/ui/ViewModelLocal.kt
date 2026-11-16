// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.DEFAULT_ARGS_KEY
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.SAVED_STATE_REGISTRY_OWNER_KEY
import androidx.lifecycle.VIEW_MODEL_STORE_OWNER_KEY
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.zacsweers.metrox.viewmodel.LocalMetroViewModelFactory
import dev.zacsweers.metrox.viewmodel.MetroViewModelFactory
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import dev.zacsweers.metrox.viewmodel.metroViewModel

/**
 * The ViewModel bridge between a screen and the application's graph (M1 plan 1.1-19, ADR-0008).
 *
 * ## The problem this solves
 *
 * `metrox-viewmodel` creates a ViewModel by resolving its dependencies out of a `DependencyGraph`, so a
 * screen must be able to reach one. **The graph lives in `app`** (ADR-0008: *"The dependency graph (DI
 * root) lives in `app`"*) and `core:ui` cannot name it — `app` depends on `core:ui`, not the reverse, and
 * `checkModuleGraph` enforces that. So the factory arrives as a `CompositionLocal`, provided once at the
 * shell, and a screen reads it without knowing where it came from.
 *
 * That is exactly what `metrox-viewmodel-compose` supplies: [LocalMetroViewModelFactory],
 * [metroViewModel] and [assistedMetroViewModel]. This file does not reimplement them; it states the rule
 * that this project reaches them **only through here**, so the seam has one name.
 *
 * ## Why the local has a default that throws
 *
 * [LocalViewModelFactory] is a `staticCompositionLocalOf` whose default throws with a message naming the
 * cause. The alternative is a nullable local and a null check at every call site, which turns "the shell
 * forgot to provide the factory" — a wiring mistake that should fail immediately and loudly — into a
 * ViewModel that silently is not created. A [staticCompositionLocalOf] rather than a plain one because
 * the factory never changes for the life of the composition, so reads should not be tracked: every screen
 * would otherwise recompose when it was provided.
 */
val LocalViewModelFactory: ProvidableCompositionLocal<MetroViewModelFactory> = staticCompositionLocalOf {
    error(
        "No MetroViewModelFactory in the composition. " +
            "Provide LocalViewModelFactory at the shell — see LocalViewModelFactoryProvider — because a " +
            "screen cannot reach the application's graph itself (ADR-0008).",
    )
}

/**
 * Provides the graph's ViewModel factory to everything below it.
 *
 * Called once, by the shell, with `graph.metroViewModelFactory`. Nothing else should call it: a second
 * provider would shadow the first for its own subtree, and two factories over one graph is the kind of
 * duplicate-binding problem the one-graph Konsist rule exists to prevent.
 */
@Composable
fun LocalViewModelFactoryProvider(
    factory: MetroViewModelFactory,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalMetroViewModelFactory provides factory,
        content = content,
    )
}

/**
 * A ViewModel the graph creates, including its dependencies.
 *
 * `metroViewModel<LibraryViewModel>()`, with no lambda: [LibraryViewModel] carries
 * `@Inject`/`@ViewModelKey` and its dependencies come from the graph. That is the whole point of the
 * migration — a screen stops threading `repository`, `actions` and the rest through its own signature,
 * which is also what shrinks what a screenshot test has to construct.
 *
 * [key] is the `ViewModelStore` key, used when one screen hosts several instances (the document screen
 * keys by document id so two documents do not share a ViewModel).
 */
@Composable
inline fun <reified VM : ViewModel> osViewModel(key: String? = null): VM = metroViewModel(key = key)

/**
 * A ViewModel the graph creates that **also** needs a runtime argument.
 *
 * The argument travels in [CreationExtras] rather than the constructor, because a graph cannot supply a
 * value that only exists once a route is being shown. The ViewModel declares it `@Assisted` and its
 * `@AssistedFactory` reads it back out — see `DocumentViewModel` for the pattern and
 * `ViewModelFactoryTest` for the proof that the chain works.
 *
 * **The key in [extras] and the key the factory reads must be the same string**, and nothing checks that
 * at compile time: a mismatch produces a `ClassCastException` or a missing-value crash at runtime. Each
 * ViewModel therefore owns its key as a constant beside the factory rather than taking one from a caller.
 */
@Composable
inline fun <reified VM : ViewModel> osAssistedViewModel(
    extras: CreationExtras,
    key: String? = null,
): VM = assistedMetroViewModel<VM>(extras = withSavedStateOwner(extras), key = key)

/**
 * [extras] with the saved-state owner of the entry being shown added, so an assisted ViewModel can ask for a saved-state handle
 * (`extras.createSavedStateHandle()`).
 *
 * A screen builds its own [CreationExtras] to carry its runtime argument, and those replace the defaults the entry would have
 * supplied: the saved-state registry owner and the ViewModel store owner were not in them. The first ViewModels to keep their
 * state across process death (Review, Page organise, Merge, ID photo) then failed on their first use, on a device only, with
 * "CreationExtras must have a value by SAVED_STATE_REGISTRY_OWNER_KEY": a unit test hands the handle in directly and never
 * walks this path. The owner comes from the navigation entry (`rememberViewModelStoreNavEntryDecorator`), or from the activity
 * where a screen is shown outside one. Keys the screen set itself are kept.
 */
@Composable
fun withSavedStateOwner(extras: CreationExtras): CreationExtras {
    val owner = LocalViewModelStoreOwner.current
    val defaults = (owner as? HasDefaultViewModelProviderFactory)?.defaultViewModelCreationExtras ?: return extras
    return remember(extras, owner) {
        MutableCreationExtras(extras).apply {
            if (extras[SAVED_STATE_REGISTRY_OWNER_KEY] ==
                null
            )
                defaults[SAVED_STATE_REGISTRY_OWNER_KEY]?.let { set(SAVED_STATE_REGISTRY_OWNER_KEY, it) }
            if (extras[VIEW_MODEL_STORE_OWNER_KEY] ==
                null
            )
                defaults[VIEW_MODEL_STORE_OWNER_KEY]?.let { set(VIEW_MODEL_STORE_OWNER_KEY, it) }
            if (extras[DEFAULT_ARGS_KEY] == null) defaults[DEFAULT_ARGS_KEY]?.let { set(DEFAULT_ARGS_KEY, it) }
        }
    }
}

/**
 * A ViewModel this screen builds itself, for the dependencies a graph cannot hold.
 *
 * **`CameraViewModel` is the one caller, and the reason is that its `CameraFacade` is per-composition.**
 * `CameraScreen` takes a `(Context) -> CameraFacade` factory and builds the facade from the composition's
 * own `Context`; a graph is process-scoped and cannot supply an object that belongs to one screen's
 * composition. The same is true of its `requestedModeId` and of the nullable `DetectorRegistry`, which
 * Metro cannot bind without a qualifier and a null case.
 *
 * This is deliberately not `osViewModel` with a lambda: keeping one name for "the graph supplies this" and
 * another for "this screen supplies it" is what stops the next reader assuming a ViewModel is injected when
 * it is not. `SearchScreen` is the other screen in this position, and it does not even need the helper
 * because it takes its ViewModel as a parameter — which is the better answer where it is available.
 */
@Composable
inline fun <reified VM : ViewModel> osScreenViewModel(
    key: String? = null,
    crossinline create: () -> VM,
): VM {
    val factory = remember(key) {
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = create() as T
        }
    }
    return viewModel(key = key, factory = factory)
}
