# 0001. Kotlin, Jetpack Compose, Navigation 3, single-activity UDF

- Status: Accepted
- Date: 2026-10-05
- Related: ARD §5 Module structure, ARD §6 Presentation architecture

## Context
OpenScanner is Android-only and must feel premium: fluid motion, shared-element transitions, adaptive
layouts (phone, foldable, tablet, ChromeOS) and very fast startup. The UI has many dense, stateful editors
(crop, filters, PDF annotation, form fill, signature placement). We want one modern toolkit with
first-class support from Google for Material 3 Expressive, predictive back and adaptive scaffolds.

## Decision
- **Language:** Kotlin 2.x (K2 compiler) for all app code. C++17 (NDK) only for the imaging and PDF hot
  paths.
- **UI:** Jetpack Compose with Material 3 (Expressive) and `material3-adaptive`. No XML layouts, except
  where a platform API requires Views (e.g. PDF tile surfaces may use `AndroidView`/`SurfaceView` if
  profiling demands it).
- **Navigation:** Navigation 3. The back stack is plain observable state owned by the app, scenes give
  list-detail layouts on large screens, and predictive back is supported natively.
- **Architecture:** single Activity. Unidirectional data flow (UDF/MVI-lite) per screen:
  `UiState` (immutable) + `Action` (user intents) + `Effect` (one-shot events), held in a `ViewModel`
  exposing `StateFlow`. Coroutines/Flow everywhere. Hilt (KSP) for DI.
- Glance for widgets; Compose for the Quick Settings tile UI where applicable.

## Consequences
- + One toolkit and one mental model; modern motion and adaptive APIs; strong tooling (previews, screenshot tests).
- + Navigation 3's state-based back stack makes deep links, multi-pane layouts and process-death restore straightforward.
- − Compose performance needs discipline: stable/immutable state, `key`s in lazy lists, no heavy work in
  composition, plus Baseline Profiles. This is enforced in code review and Macrobenchmark gates.
- − Navigation 3 is newer than Navigation 2 and has fewer community examples. That is acceptable.

## Alternatives considered
- **Views/XML + Fragments:** mature, but slower to build premium motion in and not where the platform is going.
- **Kotlin Multiplatform / Compose Multiplatform:** we are Android-only by decision; KMP adds build complexity without benefit now.
- **Flutter / React Native:** extra runtime and slower startup. Bridging to native camera, imaging and PDF engines would add latency and complexity.
- **Koin / Metro for DI:** Koin is runtime-resolved (startup cost, late errors); Metro is promising but young. Hilt is the conservative choice.
