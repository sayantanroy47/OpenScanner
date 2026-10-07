// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.app.Application
import app.openscanner.core.navigation.EntryInstaller
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.DependencyGraph
import dev.zacsweers.metro.Multibinds
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.createGraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * The application's dependency graph (ADR-0008, M1 task 1.1-19).
 *
 * **This is the skeleton, and it is deliberately small.** ADR-0008 says *"The dependency graph (DI root)
 * lives in `app`"* and *"the graph is created lazily. Nothing in it is initialized eagerly at startup."*
 * Nothing has been moved out of [AppContainer] yet: the graph provides one thing, which is enough to prove
 * that a graph compiles here, that the compiler plugin runs as part of this build's own compilation, and
 * that the generated implementation can be created and used at runtime.
 *
 * ## Why it is a partial migration and not a rewrite
 *
 * `AppContainer` holds roughly forty lazily-created values and every screen reaches them through it. Moving
 * them all at once would be one commit nobody can review and a failure that could be anywhere. The
 * contribution points ADR-0008 names — `EntryInstaller`, `SettingsSection`, `CaptureMode`, `Exporter`,
 * `PipelineStep`, `DocumentDetector`, `TextRecognizer` — are the part that *gains* from Metro, because
 * multibindings replace the hand-written lists in `ShellContributions.kt`, and they move next. Plain
 * constructor injection of a repository or a store already works through the container.
 *
 * ## Scope
 *
 * `@SingleIn(AppScope::class)` on every provider, because the graph is the application's: one instance per
 * process, which is what [AppContainer] already gives each of its `by lazy` values. A `@Provides` left
 * unscoped would create a new object per injection — a silent behavioural change rather than a compile
 * error, which is the worst kind for a DI migration to introduce.
 */
@DependencyGraph(AppScope::class)
interface AppGraph {
    /**
     * Every navigation entry the build contributed (ADR-0014).
     *
     * **This replaces a hand-written list, which is the point of the whole migration.** `ShellContributions`
     * used to name all eight installers explicitly, so adding a feature meant editing two files and a
     * feature that nobody remembered to add failed silently — its screens simply did not exist. A
     * `@ContributesIntoSet` contribution is found by the compiler instead.
     *
     * `@Multibinds(allowEmpty = true)` rather than a `Set` accessor alone: a build with no contributions
     * must resolve to an empty set rather than fail to compile, because a graph that cannot be created at
     * all is a worse failure than one with no destinations.
     *
     * The order the shell installs them in is still `EntryInstaller.order`, read by the caller. A `Set` has
     * no order, and Navigation 3 needs a deterministic one.
     */
    @Multibinds(allowEmpty = true)
    val entryInstallers: Set<EntryInstaller>
}

/**
 * Builds the graph.
 *
 * **Called lazily and never eagerly in `Application.onCreate`**, per ADR-0008: the graph is created when
 * something first needs it, which keeps its cost off the cold-start path (NFR-PERF-001). `OpenScannerShell`
 * builds it on the path that installs destinations, so a process that never reaches a screen never builds a
 * graph at all.
 *
 * ## A binding this graph deliberately does not have
 *
 * The first version provided an application `CoroutineScope` here, on the reasoning that [AppContainer] has
 * one and the graph would need it as bindings moved. **It was removed, and the reason is the point:** nothing
 * consumed it, so it was unverifiable — and a `CoroutineScope(SupervisorJob() + Dispatchers.Default)` created
 * lazily inside a Robolectric test is a scope nobody cancels, which is exactly the shape of a leak that
 * surfaces later as an unrelated flake.
 *
 * It goes back when something needs it, with the test that needs it. A binding added ahead of its consumer
 * cannot be shown to be correct, and this project has already paid three times in this phase for a thing that
 * looked wired and was not.
 */
fun createAppGraph(): AppGraph = createGraph<AppGraph>()
