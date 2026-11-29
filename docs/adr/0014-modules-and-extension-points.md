# 0014. Module taxonomy and extension points

- Status: Accepted
- Date: 2026-10-07 (the rules were followed from the first MVP commit; this ADR records them)
- Related: ARD §5 Module structure and layering; ADR-0004, ADR-0008, ADR-0015; [ROADMAP](../ROADMAP.md)

## Context
The PRD lists about 330 requirements. Most of them are "one more of something": another capture mode, filter,
export format, document action, settings section, OCR engine, destination or theme. If each one edits the core,
the core changes on every feature and every feature risks every other one. The ARD (§5) defines the layers.
This ADR adds the rules that let the app grow without the core changing each time. The rules come from the MVP
plan, which said they would be recorded here.

## Decision

### Principles
1. **Seams before features.** Anything we will have many of is an interface plus a Metro multibinding from its
   first instance. The first capture mode, the first filter and the first export format each go through the
   extension point, never around it.
2. **Add, don't edit.** A new feature is a new module, or a new class, that contributes to existing extension
   points. Core modules and other features don't change.
3. **Features talk through `api` modules only.** No feature implementation depends on another feature's
   implementation.
4. **Engines are pure capabilities** (ARD §5.2 rule 2): input → output, no UI, no storage.
5. **Data packs over code** for things that change often: size presets, device quirks, ID-photo specs, model
   manifests (`core:presets`).
6. **Tokens, never values.** UI reads semantic theme tokens. Themes are data (ADR-0015).
7. **Flags let unfinished work merge** without breaking the build. A flag never outlives the phase that delivers
   its feature, and a seam with no real implementation never merges ([ROADMAP §2.1](../ROADMAP.md#21-what-no-mocks-means)).

### Module taxonomy and dependency rules

| Kind | Path pattern | May depend on | Contains |
|---|---|---|---|
| App | `app` | everything (wiring only) | Activity, Metro graph, flavor bindings, manifest |
| Core | `core:<name>` | lower `core` modules | Shared foundations: model, navigation, design system, data, domain |
| Feature API | `feature:<name>:api` | `core:model`, `core:navigation` | Nav keys and the feature's public contracts (e.g. `CaptureMode`) |
| Feature impl | `feature:<name>:impl` | its own `api`, **other features' `api`**, `core:ui`, `core:designsystem`, `core:domain`, `engine:*:api` | Screens, ViewModels, contributions |
| Plug-in | `capture:<mode>`; later `export:<format>`, `destination:<name>`, `theme:<name>`, `tool:<name>` | exactly one host `api`, `engine:*:api`, `core:ui`/`designsystem` | One contribution to one extension point |
| Engine API | `engine:<name>:api` | `core:model`, `core:common` (pure Kotlin/JVM) | Engine interfaces and value types |
| Engine impl | `engine:<name>:<impl>` | its own `api`, native libraries | JNI, native code, model loading |

Enforced in CI (Konsist + a Gradle module-graph check):
- An `impl` or plug-in module never depends on another `impl` or plug-in.
- `engine:*` modules have no Android UI dependencies and don't depend on `core:data`.
- Only `core:data` touches storage. Only `core:security` opens network connections.
- Only `core:designsystem` declares colors, fonts and raw dimensions.
- Every module sets a `resourcePrefix` (`core:designsystem` → `os_core_designsystem_`).

**Change from ARD §5.2 rule 1:** nav keys live in each feature's `api` module instead of `core:model`.
Otherwise `core:model` would change with every new screen.

**Auto-wiring.** `settings.gradle.kts` includes every module folder it finds under `core/`, `engine/`,
`feature/`, `capture/` and `destinations/`. `app` depends on every `feature:*:impl` and plug-in module
automatically. `scripts/new-module` creates new modules from templates with the right convention plugin. Adding
a feature therefore needs no edits to `app` or `settings.gradle.kts`.

### Extension points
Each extension point is an interface. Contributions are collected with Metro multibindings
(`@ContributesIntoSet` / `@ContributesIntoMap` on `AppScope`), so the host never lists its contributors.

| Extension point | Lives in | A contribution provides | Host | Later examples |
|---|---|---|---|---|
| `EntryInstaller` | `core:navigation` | Navigation 3 entries for its keys | `NavDisplay` in `app` | Every screen |
| `SettingsSection` | `core:ui` | Title, order, content, search keywords | Settings | AI, destinations, vault, app lock |
| `FeatureFlag` | `core:flags` | Key, default, stage | Debug drawer, `FlagStore` | All staged work |
| `OsThemeSpec` (map by `ThemeId`) | `core:designsystem` | A full token set (ADR-0015) | `ThemeResolver` | High contrast, AMOLED black, accent packs |
| `HomeSection` | `core:ui` | A library slot with order and visibility | Library | Reminders, smart folders |
| `DocumentAction` | `core:ui` | Label, icon, placement, availability, `invoke` | Document screen; Tools hub | Merge, compress, sign, redact: most PDF tools |
| `CaptureMode` | `feature:camera:api` | Detector config, guide overlay, post-processing, default filter and type, quick action | Camera | Business card, passport, book pro, evidence |
| `Exporter` (map by `ExportFormat`) | `core:domain` | `export(document, spec) → artifact` | Share, save, print | DOCX, XLSX, EPUB, PDF/A, TIFF |
| `PipelineStep` | `core:domain` | Id, dependencies, constraints, idempotent `run` | Document pipeline | Classify, extract, embed, rules |
| `RecipeOp` | `core:model` | A serializable, versioned edit op | Renderer | Erase, dewarp, annotations |
| `DocumentDetector` | `engine:imaging:api` | A quad detector | Camera | Multi-document, book spread |
| `FilterSpec` | `engine:imaging:api` | Id, parameters, preview shader, native op | Review screen | Color dropout, crease removal |
| `TextRecognizer` | `engine:ocr:api` | `supports(script)`, `recognize` | OCR step and selection policy | Tesseract, handwriting |
| `SearchProvider` | `core:domain` | Query → grouped results | Search | Tags, semantic search, people |
| Data packs | `core:presets` | Versioned JSON (size presets, device quirks) | Share sheet, camera | Exam-photo specs, court presets, trust lists |
| `ModelPack` | `core:presets` | Manifest entries (id, version, sha256, license) | Model registry | Layout, classifier, LLM models |
| `EgressClient` | `core:security` | The single network client (a service, not a multibinding) | All network code | Destinations, LLM gateway, TSA/OCSP |

**State on 2026-10-07.** Metro (ADR-0008) is not in use yet: the MVP registers contributions by hand in
`app/…/AppContainer.kt` and `app/…/shell/ShellContributions.kt`, because Metro was blocked on AGP 9's built-in
Kotlin. Task 1.1-19 of the [M1 plan](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md) either moves them to Metro multibindings or
amends this ADR and ADR-0008 to make `ShellContributions` the single registration point. These exist as real seams
with real contributions: `EntryInstaller`,
`SettingsSection`, `FeatureFlag`, `CaptureMode`, `Exporter`, `PipelineStep`, `RecipeOp`, `DocumentDetector`,
`FilterSpec` (through `FilterRegistry`), `TextRecognizer`, `SearchProvider` and `EgressClient`. These are introduced
by the phase that first needs a second contribution, and not before, so no empty seam exists:
- the `OsThemeSpec` map multibinding, with the second theme family (`ThemeResolver` resolves Quiet glass directly
  today);
- `HomeSection`, with the first Home slot contributed by another feature;
- `DocumentAction` as an SPI, with the first document action from another feature (today it is a sealed UI-intent
  type inside `feature:document:impl`);
- `ModelPack`, when the first non-OCR model pack ships (language packs use `LanguagePackRegistry` in
  `core:security`).

### Feature flags
- `FeatureFlag(key, default, stage)` with stages **DEV** (debug builds only; compiled out of release by R8),
  **BETA** (off by default, can be switched on in the debug drawer) and **STABLE** (deleted soon after).
- Flags never switch off a privacy rule, the egress log or data-safety behavior.

### Ownership of settings, data and resources
- **Settings:** each feature owns a typed DataStore file (`settings/<feature>.json`) created through a
  `core:datastore` factory. There is no single global settings object.
- **Database:** one Room 3 database in `core:database`, because search and the library query across features.
  Entities and DAOs are grouped by area, and every migration has a test. Feature-private state that is never
  queried with documents goes into that feature's DataStore or files.
- **Strings and resources:** each module owns its strings and uses its `resourcePrefix`.

### Recipe forward compatibility
The edit recipe (ADR-0004, ARD §7.4) keeps its core fields (quad, rotation, page size, filter, adjust) and holds an
ordered list of `RecipeOp`s. Each op has a type discriminator and its own version. Ops this app version doesn't
know (for example from a backup made by a newer version) are kept unchanged, and the page is marked "edited in a
newer version" instead of losing the edit. Each op's engine version is part of the render cache key.

### Adding a feature: the checklist
1. Run `scripts/new-module feature <name>` (or `capture <mode>`, `engine <name> <impl>`, later `export`, `theme`,
   `tool`).
2. Put nav keys and public contracts in `api`; screens and contributions in `impl`.
3. Contribute to extension points: `EntryInstaller`, and optionally `DocumentAction`, `SettingsSection`,
   `HomeSection`, `PipelineStep`, `Exporter`…
4. Put the work behind a `DEV` flag while it is being built; delete the flag when the phase ends.
5. Strings live in the module. Screenshot tests pick up every registered theme automatically.
6. Nothing outside the new module changes. The architecture tests in CI confirm it.

## Consequences
- + Hundreds of features can land without editing the core; reviews stay local to one module.
- + Every feature is testable in isolation behind its `api`.
- − More modules (47 at the end of the MVP) and more Gradle configuration time; mitigated by auto-discovery,
  convention plugins and the configuration cache.
- − Multibinding hosts can't see their contributors at compile time, so each extension point needs a test that
  its host renders every contribution.

## Alternatives considered
- **Feature folders in one app module:** fastest at first, but no enforced boundaries; rejected for a
  catalogue this size.
- **Nav keys in `core:model` (ARD §5.2 rule 1):** `core:model` would change with every screen.
- **Hand-listed registries in `app`:** every feature would edit `app`; multibindings avoid it.
