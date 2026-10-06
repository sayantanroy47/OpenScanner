# 0008. Metro for dependency injection

- Status: Accepted
- Date: 2026-10-06
- Related: ARD §5 Module structure, ARD §16 Performance engineering, ARD §17 Build; supersedes the DI clause
  of ADR-0001; ADR-0006

## Context
ADR-0001 chose Hilt (KSP) because Metro was "promising but young". That reasoning is out of date. Metro
reached 1.0 on 27 Apr 2026 and is at 1.4.5. Its author's benchmarks put Android graph initialization at
0.101 ms (Dagger 0.131 ms, Koin 23.7 ms) and an ABI-change rebuild at 5.5 s (Dagger on KSP 23.2 s).
Square's migration of more than 7,000 modules measured 21–48 % faster production builds. At runtime Metro
and Hilt cost the same, so this is a build-speed and ergonomics choice, not a startup one. OpenScanner is
a greenfield, Kotlin-only, many-module codebase, which is where build speed matters most.

The risks are a single core maintainer and a compiler plugin that is tied to Kotlin versions.

## Decision
- Use **Metro 1.4.5** (`metrox-android`, `metrox-viewmodel`) for dependency injection. This replaces
  "Hilt (KSP) for DI" in ADR-0001. The rest of ADR-0001 stands.
- The dependency graph (DI root) lives in `app`. Flavor bindings are contributed from `src/foss` and
  `src/play` (ADR-0006). Plug-ins (capture modes, filters, OCR engines, and destinations from v1.1) are
  collected with **Metro multibindings**.
- Per-entry ViewModels come from `lifecycle-viewmodel-navigation3` through a `metrox-viewmodel` factory.
  WorkManager workers get their dependencies from a small custom `WorkerFactory`.
- Metro is a Kotlin compiler plugin, so DI needs no KSP. KSP runs only in `core:database` for Room 3
  (ADR-0010).
- The graph is created lazily. Nothing in it is initialized eagerly at startup.
- Kotlin and Metro versions move together in the version catalog. A Kotlin upgrade waits for a compatible
  Metro release.
- Keep wiring code in `app` and the flavor source sets, and use plain constructor injection elsewhere, so
  that falling back to Hilt rewrites the wiring, not the features.
- **Fallback:** Hilt 2.60.1 + androidx.hilt 1.4.0.

## Consequences
- + Incremental builds after ABI changes are about 4x faster than Dagger on KSP. One fewer
  annotation-processing pass.
- + The graph is validated at compile time, like Dagger. Runtime cost (about 0.1 ms graph init) is
  negligible against the 500 ms cold-start budget.
- − A single core maintainer, and a compiler plugin that can block Kotlin upgrades. Mitigated by the
  documented Hilt fallback and by keeping wiring in one place.
- − Fewer Android examples than Hilt, and no Hilt-specific Jetpack helpers (`hilt-work`,
  `hilt-navigation-compose`). We write the small adapters ourselves.
- Follow-up: spike S13 measures graph init as part of cold start.

## Alternatives considered
- **Hilt 2.60.1 (KSP):** mature and well documented, same runtime cost, but slower builds. Kept as the
  fallback.
- **Koin:** resolved at runtime, so errors show up late, and its about 24 ms graph cost is a real slice of
  a 500 ms cold start.
- **Manual DI:** no dependencies, but the boilerplate grows with every module and plug-in.
