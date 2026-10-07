// SPDX-License-Identifier: AGPL-3.0-or-later
/**
 * Metro (ADR-0008, M1 task 1.1-19).
 *
 * A module applies this **in addition to** its normal convention plugin — `openscanner.android.module`,
 * `openscanner.android.application` — rather than either of those applying it, because only some modules
 * take part in the graph. A module that has nothing to inject should not pay the compiler plugin's cost,
 * and, more importantly, applying Metro everywhere would let a `@DependencyGraph` appear in a feature
 * module, which ADR-0008 rules out: *"The dependency graph (DI root) lives in `app`."*
 *
 * **Why this plugin exists at all.** The alternative is each module writing
 * `plugins { id("dev.zacsweers.metro") }`. That works, and it puts the version in the module's build file
 * instead of the catalog, and it gives the project no single place to state the ADR-0008 rule that
 * **Kotlin and Metro move together**. One plugin means one place to change and one place to read the rule.
 *
 * ## What Metro's plugin does on its own
 *
 * It adds `dev.zacsweers.metro:runtime` to every Metro-enabled compilation, so this plugin deliberately does
 * **not** declare it: two sources for one dependency is how a version ends up disagreeing with the compiler
 * that generated the code expecting it. Measured in 1.1-19: `runtime` resolves to `runtime-jvm`, which
 * depends only on `kotlin-stdlib`.
 *
 * ## What is not here yet
 *
 * `metrox-android` and `metrox-viewmodel` are in the catalog but not added by this plugin. They are needed by
 * the modules that own Android entry points and ViewModels — the graph in `app` and the screens that use
 * `metrox-viewmodel` — and adding them here would put AndroidX on JVM and engine modules that cannot use it.
 * They arrive with those modules in the rest of 1.1-19.
 *
 * ## Generated code and the gates
 *
 * Metro's output lands under `build/generated/`, which `.gitignore` excludes and which no ktlint source set
 * names, so neither the style gate nor the SPDX gate sees it. Noted because the first reaction to a lint or
 * licence failure after enabling Metro is to go looking for a source file, and there will not be one.
 *
 * ## Why `pluginManager` instead of the `plugins {}` block
 *
 * **This is not a style preference; the `plugins {}` block cannot be used here.** Metro's marker is not
 * resolvable from build-logic's plugin repositories (no Gradle Plugin Portal), and putting the plugin jar on
 * the classpath by coordinate instead makes `kotlin-dsl` apply it while generating type-safe accessors —
 * which fails, because Metro's plugin needs Kotlin's `kotlin` extension and that does not exist then:
 *
 * ```
 * Extension with name 'kotlin' does not exist. Currently registered extension names: [ext, versionCatalogs]
 * ```
 *
 * `pluginManager.apply` needs no generated accessor and no marker, so it sidesteps both. The cost is that the
 * plugin id is a string here rather than a checked reference, which is why it appears exactly once.
 */
pluginManager.apply("dev.zacsweers.metro")
