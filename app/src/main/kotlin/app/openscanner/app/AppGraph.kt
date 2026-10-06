package app.openscanner.app

import android.app.Application
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.DefaultAppDispatchers
import app.openscanner.core.datastore.SettingsStoreFactory
import app.openscanner.core.flags.DataStoreFlagStore
import app.openscanner.core.flags.FlagStore
import app.openscanner.core.flags.createFlagStore
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.DependencyGraph
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.createGraphFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob

/**
 * The app's dependency graph.
 *
 * Built lazily (ARD §16: nothing heavy in `Application.onCreate`), so a cold start pays for the
 * graph only when the first screen asks for something.
 *
 * The providers live next to the graph so feature modules never see each other (ARD §5.2): a
 * feature declares `@Inject` and Metro finds it, while the assembly is this one file. Contributions
 * from every module (`@ContributesBinding`, `@ContributesIntoSet`, `@ContributesIntoMap` on
 * [AppScope]) are aggregated automatically.
 */
@DependencyGraph(AppScope::class)
interface AppGraph {
    val flagStore: FlagStore
    val dispatchers: AppDispatchers
    val settingsStoreFactory: SettingsStoreFactory
    val applicationScope: CoroutineScope

    @DependencyGraph.Factory
    fun interface Factory {
        fun create(@Provides application: Application): AppGraph
    }

    @Provides
    @SingleIn(AppScope::class)
    fun provideDispatchers(): AppDispatchers = DefaultAppDispatchers()

    @Provides
    @SingleIn(AppScope::class)
    fun provideApplicationScope(dispatchers: AppDispatchers): CoroutineScope =
        CoroutineScope(SupervisorJob() + dispatchers.io)

    @Provides
    @SingleIn(AppScope::class)
    fun provideSettingsStoreFactory(
        application: Application,
        scope: CoroutineScope,
    ): SettingsStoreFactory = SettingsStoreFactory(context = application, scope = scope)

    @Provides
    @SingleIn(AppScope::class)
    fun provideFlagStore(factory: SettingsStoreFactory): FlagStore = createFlagStore(factory)
}

/** Builds the graph from an [Application]; the only place the graph is instantiated. */
fun createAppGraph(application: Application): AppGraph =
    createGraphFactory<AppGraph.Factory>().create(application)

/** The store type the application primes at startup. */
typealias AppFlagStore = DataStoreFlagStore
