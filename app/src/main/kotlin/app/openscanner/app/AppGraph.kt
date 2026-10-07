// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.app.Application
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.DependencyGraph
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
     * The application's coroutine scope.
     *
     * `SupervisorJob` so one failed child does not cancel the scope: this scope carries the flag-cache prime
     * and the startup reconciliation, and a failure in either must not stop the other. That is what
     * [AppContainer] does today, and changing it would be a real behavioural change hidden inside a DI move.
     */
    @Provides
    @SingleIn(AppScope::class)
    fun applicationScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
}

/**
 * The application, for the bindings that need a `Context`.
 *
 * **A deliberate shape, and the note exists because the obvious version does not compile.** The first
 * attempt gave the graph a `@DependencyGraph.Factory` taking `@Provides application: Application`, created
 * with `createGraphFactory<AppGraph.Factory>()`, exactly as Metro's `dependency-graphs.md` documents under
 * "Creating factories". **`createGraphFactory` does not resolve from this module**, and the two wrong
 * guesses on the way there both fail misleadingly:
 *
 * - `createGraph<AppGraph.Factory>()` reports
 *   `` `` `createGraph` type argument 'AppGraph.Factory' must be annotated with a `@DependencyGraph` annotation `` ``
 *   — which reads as "your factory is malformed" and actually means "wrong intrinsic".
 * - `createGraph<AppGraph.Factory.Provider>()` does not resolve at all; there is no such generated type.
 *
 * `createGraph` *does* resolve and *does* work, and a graph with no factory inputs is what this app's shape
 * wants anyway: `Application.onCreate` already owns creating the graph, so the `Application` is not an input
 * the graph must be handed — it is the thing handing it over. A holder scoped to the graph keeps it
 * injectable without pretending the graph needs a parameter to exist.
 */
@SingleIn(AppScope::class)
class GraphApplicationHolder(@Provides val application: Application)

/**
 * Builds the graph.
 *
 * **Called lazily and never eagerly in `Application.onCreate`**, per ADR-0008: the graph is created when
 * something first needs it, which keeps its cost off the cold-start path (NFR-PERF-001). `OpenScannerApplication`
 * backs it with a `by lazy`, so a process that never reaches a screen never builds a graph at all.
 */
fun createAppGraph(): AppGraph = createGraph<AppGraph>()
