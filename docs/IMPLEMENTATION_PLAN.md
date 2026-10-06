# OpenScanner v1.0: Implementation Plan

| | |
|---|---|
| **Status** | Draft v0.1 |
| **Date** | 2026-10-06 |
| **Owner** | @sayantanroy47 |
| **Scope** | v1.0 Scanner MVP: all 60 P0 requirements ([PRD §8–§13](PRD.md#13-release-plan)) |
| **Related** | [PRD](PRD.md) · [ARD](ARD.md) · [ADRs](adr/README.md) · [Design](design/README.md) |

---

## Contents
1. [How this plan works](#1-how-this-plan-works)
2. [Phase map](#2-phase-map)
3. [Architecture for extensibility](#3-architecture-for-extensibility)
4. [Phases](#4-phases)
5. [Parallel tracks](#5-parallel-tracks)
6. [Traceability: P0 requirements → phase](#6-traceability-p0-requirements--phase)
7. [Spikes → phase](#7-spikes--phase)
8. [Risks and cut lines](#8-risks-and-cut-lines)
9. [Inputs needed before Phase 0](#9-inputs-needed-before-phase-0)

---

## 1. How this plan works

**Decisions behind this plan (2026-10-06)**
- **14 small phases (0–13).** Each one is a vertical slice and ends with an installable app that can be tested by
  hand and by CI.
- **Spikes are folded into phases.** Each ARD spike (S1–S16) runs in the phase that first needs it, and its exit
  criterion becomes a gate for that phase. This replaces the separate "v0: Foundations" spike phase in PRD §13.
- **Theme engine with two themes.** The MVP ships a token-based theme registry. Quiet glass dark and light are its
  only entries. Adding a theme later means adding one `ThemeSpec`, with no screen changes (§3.4).
- **Native code: prebuilt first, from source later.** Phases 4–12 use published artifacts (MuPDF `fitz` AAR,
  ONNX Runtime AAR, OpenCV Maven AAR, zxing-cpp wrapper) behind the engine interfaces. Phase 13 swaps in the
  from-source builds that ADR-0013 requires for F-Droid. Only the timing of ADR-0013 changes, so it gets an
  amendment (§3.7).
- **Modular by default.** Everything the app will have many of (screens, document actions, capture modes, filters,
  export formats, OCR engines, pipeline steps, search sources, settings sections, themes) is an extension point
  from its first instance (§3).

**Rules for every phase**
1. `main` always builds. Each phase is a branch `impl/pN-<slug>`, merged by pull request and tagged `pN`.
   Larger phases merge in several PRs.
2. Unfinished work merges behind a feature flag (§3.5), so a half-built feature never blocks a testable build.
3. Every phase meets the **Definition of done** below.

**Definition of done (every phase)**
- Both flavors (`foss`, `play`) build in debug and in R8 release mode, and install on a reference device and an
  API 26 emulator.
- CI is green: unit and Robolectric tests, screenshot tests, Android lint (hard-coded strings are errors), ktlint,
  architecture tests (§3.2), the license allowlist and the `foss` classpath gate.
- The phase's **Try it** script passes on a real device. The result is noted in the PR.
- New UI has screenshots in both themes, all three glass tiers, RTL and 200 % font, and TalkBack labels on every
  new control.
- Spike results, and any decision they change, are written into the ARD or an ADR in the same PR.
- The APK is attached to the PR as a CI artifact.
- Until Phase 12 the manifest has **no `INTERNET` permission**, so "zero network by default" holds by
  construction. Phase 12 adds the permission together with the egress log and the zero-egress test.
- Once a performance budget has a CI gate, no PR may regress it by more than 10 %.

**Sizes** are rough, for one full-time developer: **S** ≈ 1 week, **M** ≈ 2 weeks, **L** ≈ 3 weeks. The whole plan
is roughly 30–34 weeks, less where phases and tracks run in parallel (§2).

---

## 2. Phase map

```mermaid
flowchart LR
    P0["P0 Skeleton & CI"] --> P1["P1 Design system<br/>& theme engine"]
    P1 --> P2["P2 Document store<br/>& library"]
    P2 --> P3["P3 Camera capture"]
    P3 --> P4["P4 Export, share,<br/>save, print"]
    P4 --> P5["P5 Detection, crop<br/>& review"]
    P5 --> P6["P6 Smart capture"]
    P5 --> P7["P7 Enhance"]
    P6 --> P8["P8 Capture modes"]
    P7 --> P8
    P5 --> P9["P9 OCR"]
    P9 --> P10["P10 Search"]
    P7 --> P11["P11 Fit under X"]
    P9 --> P11
    P9 --> P12["P12 Packs & privacy"]
    P8 --> P13["P13 Release hardening"]
    P10 --> P13
    P11 --> P13
    P12 --> P13
```

| Phase | Theme | Size | What you can test at the end |
|---|---|---|---|
| **P0** | Walking skeleton and CI | M | App opens; Library and Settings placeholders; About and licenses; CI gates |
| **P1** | Design system and theme engine | M | Quiet glass shell: dock, Scan orb, theme and glass switching, component gallery |
| **P2** | Document store and library | M | Seeded documents: library, document screen, page ops, rename, trash with undo |
| **P3** | Camera capture | M | Scan orb → batch capture → document in the library; draft recovery after a kill |
| **P4** | Export, share, save, print | M | Capture → share as PDF/JPG/ZIP/long image in ≤ 3 taps; save via SAF; print |
| **P5** | Detection, crop and review | L | Pages arrive cropped and flat; review screen with crop editor; re-crop without loss |
| **P6** | Smart capture | L | ML detection, auto-capture, guidance hints, TalkBack capture, lens choice |
| **P7** | Enhance | M | Filters with instant preview, adjustments, auto-rotation, apply to all, reset |
| **P8** | Capture modes | L | ID card, book, whiteboard, receipt, QR/barcode, each as a plug-in module |
| **P9** | On-device OCR | L | Background OCR, status badges, text view and edit, searchable PDF, TXT export |
| **P10** | Search | M | Search titles and page text, grouped results, highlights on the page image |
| **P11** | "Fit under X" | M | Size presets with predicted size; CCITT G4 for B&W pages; split when needed |
| **P12** | Language packs and privacy | M | Script packs (download or sideload), egress log, zero-egress test |
| **P13** | Release hardening | L | From-source native builds, F-Droid reproducibility, perf gates, a11y and i18n audit, release |

**Parallelism.** After P5, three streams can run side by side: capture (P6 → P8), enhance (P7) and text (P9 → P10,
P12). P11 needs P7 and P9. The from-source native track (§5) can start any time after P6.

---

## 3. Architecture for extensibility

The ARD (§5) already defines the layers. This section adds the rules that let the app grow to hundreds of features
and many themes without the core changing each time. Two new ADRs record it: **ADR-0014** (module taxonomy and
extension points) and **ADR-0015** (theme engine), both written in Phase 0.

### 3.1 Principles
1. **Seams before features.** Anything we will have many of is an interface plus a Metro multibinding from its first
   instance. The first capture mode, the first filter and the first export format each go through the extension
   point, never around it.
2. **Add, don't edit.** A new feature is a new module, or a new class, that contributes to existing extension
   points. Core modules and other features don't change. Phases 0, 1 and 8 each end with a check that proves this.
3. **Features talk through `api` modules only.** No feature implementation depends on another feature's
   implementation.
4. **Engines are pure capabilities** (ARD §5.2 rule 2): input → output, no UI, no storage.
5. **Data packs over code** for things that change often: size presets, device quirks, ID-photo specs, model
   manifests (`core:presets`).
6. **Tokens, never values.** UI reads semantic theme tokens. Themes are data.
7. **Flags let unfinished work merge** without breaking the testable build.

### 3.2 Module taxonomy and dependency rules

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
- Only `core:data` touches storage. Only `core:security` opens network connections (from Phase 12).
- Only `core:designsystem` declares colors, fonts and raw dimensions.
- Every module sets a `resourcePrefix` so resource names can't clash across hundreds of modules.

**Change from ARD §5.2 rule 1:** nav keys live in each feature's `api` module instead of `core:model`. Otherwise
`core:model` would change with every new screen. ADR-0014 records this.

**Auto-wiring.** `settings.gradle.kts` includes every module folder it finds under `core/`, `engine/`, `feature/`
and `capture/`. `app` depends on every `feature:*:impl` and plug-in module automatically. A module generator
(`scripts/new-module`, Phase 0) creates new modules from templates with the right convention plugin. Adding a
feature therefore needs no edits to `app` or `settings.gradle.kts`.

### 3.3 Extension points

Each extension point is an interface. Contributions are collected with Metro multibindings
(`@ContributesIntoSet` / `@ContributesIntoMap` on `AppScope`), so the host never lists its contributors.

| Extension point | Lives in | A contribution provides | Host | First phase | Later examples |
|---|---|---|---|---|---|
| `EntryInstaller` | `core:navigation` | Navigation 3 entries for its keys | `NavDisplay` in `app` | P0 | Every screen |
| `SettingsSection` | `core:ui` | Title, order, content, search keywords | Settings | P0 | AI, destinations, vault, app lock |
| `FeatureFlag` | `core:flags` | Key, default, stage | Debug drawer, `FlagStore` | P0 | All staged work |
| `ThemeSpec` (map by `ThemeId`) | `core:designsystem` | A full token set (§3.4) | `ThemeResolver` | P1 | High contrast, AMOLED black, accent packs |
| `HomeSection` | `core:ui` | A library slot with order and visibility | Library | P2 | Quick actions, resume card; later reminders, smart folders |
| `DocumentAction` | `core:ui` | Label, icon, placement, availability, `invoke` | Document screen; Tools hub (v1.1) | P2 | Merge, compress, sign, redact: most of the ~100 PDF tools |
| `CaptureMode` | `feature:camera:api` | Detector config, guide overlay, post-processing, default filter and type, quick action | Camera | P3 (many in P8) | Business card, passport, book pro, evidence |
| `Exporter` (map by `ExportFormat`) | `core:domain` | `export(document, spec) → artifact` | Share, save, print | P4 | DOCX, XLSX, EPUB, PDF/A, TIFF |
| `PipelineStep` | `core:domain` | Id, dependencies, constraints, idempotent `run` | Document pipeline (WorkManager) | P5 | Classify, extract, embed, rules |
| `RecipeOp` | `core:model` | A serializable, versioned edit op | Renderer | P5 | Erase, dewarp, annotations |
| `Detector` | `engine:imaging:api` | A quad detector | Camera | P5 (classic), P6 (ML) | Multi-document, book spread |
| `FilterSpec` | `engine:imaging:api` | Id, parameters, preview shader, native op | Review screen | P7 | Color dropout, crease removal |
| `OcrEngine` | `engine:ocr:api` | `supports(script)`, `recognize` | OCR step and selection policy | P9 | Tesseract, handwriting |
| `SearchProvider` | `core:domain` | Query → grouped results | Search | P10 | Tags, semantic search, people |
| Data packs | `core:presets` | Versioned JSON (size presets, device quirks) | Share sheet, camera | P6 / P11 | Exam-photo specs, court presets, trust lists |
| `ModelPack` | `core:presets` | Manifest entries (id, version, sha256, license) | Model registry | P12 | Layout, classifier, LLM models |
| `EgressClient` | `core:security` | The single network client (a service, not a multibinding) | All network code | P12 | Destinations, LLM gateway, TSA/OCSP |

Sketch of the main SPIs (illustrative, final names settle in the phases):

```kotlin
// core:navigation: each feature installs its own screens
fun interface EntryInstaller {
    fun EntryProviderScope<NavKey>.install()
}

// core:ui: one action on a document; the Document screen (and the Tools hub from v1.1) renders all of them
interface DocumentAction {
    val id: ActionId
    val placement: Placement                         // PRIMARY, BAR, OVERFLOW; TOOLS from v1.1
    val order: Int
    @Composable fun label(): String
    @Composable fun icon(): Painter
    fun isAvailable(doc: DocumentSummary): Boolean
    suspend fun invoke(doc: DocumentSummary, host: ActionHost) // host navigates, opens sheets, shows undo
}

// core:domain: one step of the per-document job graph (ARD §9)
interface PipelineStep {
    val id: StepId
    val dependsOn: Set<StepId>
    val engineVersion: String                        // part of the idempotency key
    val constraints: StepConstraints                 // e.g. batteryNotLow for heavy steps
    suspend fun run(page: PageRef): StepOutcome
}

// A contribution: no host code changes
@ContributesIntoSet(AppScope::class)
@Inject
class ShareAction(private val exportDocument: ExportDocument) : DocumentAction { /* … */ }
```

### 3.4 Theme engine

- **`ThemeSpec`** is pure data: `ColorTokens` (semantic roles: paper, ink, ink-muted, accent, on-accent, glass tint,
  rim, scrim, error, success…), `TypeTokens` (font family, axes such as `wdth`, scale, tabular figures),
  `ShapeTokens`, `GlassTokens` (tint, rim and grain per tier), `PaperTokens` (texture resource, opacity) and
  `MotionTokens` (springs per interaction class).
- A **theme family** has a light and a dark variant. The camera always uses the family's dark variant (PRD §12).
- **`ThemeResolver`** combines the user's choice (theme id; system, dark or light), the system dark setting and the
  glass policy (API level, battery saver, reduced transparency, RAM class) into a `ResolvedTheme`. It is provided
  through a `CompositionLocal` and also mapped onto `MaterialTheme`, so Material 3 components follow it.
- **Rules:** components read tokens only (`OsTheme.colors.accent`), never hex values or raw fonts; Konsist enforces
  it. Screenshot tests are parameterized over the registry, so a new theme gets full screenshot coverage
  automatically.
- **MVP:** one family, Quiet glass (dark, light). Settings offers system, dark or light, plus the glass tier
  (FR-UX-018). A theme picker appears when a second family is registered (v1.1+), so no picker code is needed now.
- **Adding a theme later:** a `theme:<name>` module that contributes one `ThemeSpec` (plus its font and texture
  assets). Phase 1 ends by proving this with a debug-only test theme.

### 3.5 Feature flags
- `FeatureFlag(key, default, stage)` with stages **DEV** (debug builds only; compiled out of release by R8),
  **BETA** (off by default, can be switched on in the debug drawer) and **STABLE** (the flag is deleted soon after).
- Flags never switch off a privacy rule, the egress log or data-safety behavior.

### 3.6 Ownership of settings, data and resources
- **Settings:** each feature owns a typed DataStore file (`settings/<feature>.json`) created through a
  `core:datastore` factory. There is no single global settings object.
- **Database:** one Room 3 database in `core:database`, because search and the library query across features.
  Entities and DAOs are grouped by area, and every migration has a test. Feature-private state that is never
  queried with documents goes into that feature's DataStore or files, not the database.
- **Strings and resources:** each module owns its strings and uses its `resourcePrefix`.

### 3.7 Native libraries: prebuilt now, from source in Phase 13
- Each engine has a native provider chosen by a Gradle property, `openscanner.native = prebuilt | source`.
  Phases 4–12 use `prebuilt`:
  - MuPDF: Artifex's `fitz` AAR (the nearest published version to 1.28.5)
  - ONNX Runtime: `onnxruntime-android` 1.30.0
  - OpenCV: the Maven Central Android AAR (also provides libjpeg-turbo through `imencode` until the source build)
  - zxing-cpp: the 3.1.1 Android wrapper
- Phase 13 builds them from pinned sources (ARD §17), proves output parity with the golden-image and OCR eval
  harnesses, then makes `source` the default and the only option for release builds.
- APK size from prebuilt builds isn't representative (the OpenCV AAR alone is very large), so the size budget
  (NFR-SIZE-001, spike S8) is gated only on source builds. CI reports per-ABI library sizes from Phase 4 so
  growth stays visible.

### 3.8 Recipe forward compatibility
The edit recipe (ADR-0004, ARD §7.4) keeps its core fields (quad, rotation, page size, filter, adjust) and holds an
ordered list of `RecipeOp`s. Each op has a type discriminator and its own version. Ops this app version doesn't
know (for example from a backup made by a newer version, v1.1+) are kept unchanged, and the page is marked "edited
in a newer version" instead of losing the edit. Each op's engine version is part of the render cache key.

### 3.9 Adding a feature: the checklist
1. Run `scripts/new-module feature <name>` (or `capture <mode>`, later `export`, `theme`, `tool`).
2. Put nav keys and public contracts in `api`; screens and contributions in `impl`.
3. Contribute to extension points: `EntryInstaller`, and optionally `DocumentAction`, `SettingsSection`,
   `HomeSection`, `PipelineStep`, `Exporter`…
4. Put the work behind a `DEV` flag until it is finished.
5. Strings live in the module. Screenshot tests pick up every registered theme automatically.
6. Nothing outside the new module changes. The architecture tests in CI confirm it.

### 3.10 Module map at the end of v1.0

```
build-logic/convention        convention plugins (application, library, jvm, compose, metro, room, feature-api,
                              feature-impl, engine-api, engine-impl, native, test)
app
core/
  model  common  navigation  flags  designsystem  ui  datastore  database  data  domain  security  presets  testing
engine/
  imaging/api   imaging/native        detection, tracking, warp, filters, orientation (ONNX Runtime + OpenCV)
  ocr/api       ocr/paddle            PP-OCR on ONNX Runtime, reading order
  pdf/api       pdf/mupdf             PdfExporter (scan-PDF writer)
feature/
  library/{api,impl}   document/{api,impl}   camera/{api,impl}   editor/{api,impl}
  search/{api,impl}    sendto/{api,impl}     settings/{api,impl}  onboarding/{api,impl}
capture/
  document  idcard  book  whiteboard  receipt  barcode
benchmarks  baselineprofile
third_party/          from Phase 13: mupdf, onnxruntime, opencv, kleidicv, zxing-cpp, libjpeg-turbo (pinned)
```

`feature:document` (the document screen) is new compared with the ARD's v1.0 list. It hosts `DocumentAction`s from
many features, so it gets its own module instead of living inside the library.

---

## 4. Phases

Each phase lists: **goal**, **build**, the **extension points** it introduces, the **requirements** it completes
(work on some of them starts earlier; §6 has the full map), the **spikes and gates**, the **automated tests**, a
manual **Try it** script and the **exit gate**.

### Phase 0: Walking skeleton and CI (M)

**Goal.** An app that opens on every target device, built from conventions that every later module reuses, with
CI gates on from the first commit.

**Build**
- Merge `planning/prd-ard-design` into `main`; work continues trunk-based.
- Gradle 9.8 and AGP 9.4 with built-in Kotlin; a version catalog with the ARD §17.1 pins; `build-logic` convention
  plugins (§3.10); `foss` and `play` flavors declared once in a convention plugin.
- Module auto-discovery and auto-wiring (§3.2); the `scripts/new-module` generator.
- Modules: `app`, `core:model`, `core:common`, `core:navigation`, `core:flags`, `core:ui` (UDF base:
  `StateFlow<UiState>`, `onAction`, one-shot effects), `core:testing`, `feature:library` (placeholder),
  `feature:settings` with **About**: version, source-code link and the third-party licenses screen generated by
  `licensee` (NFR-LEGAL-001).
- Metro app graph (`@DependencyGraph(AppScope::class)`), created lazily; `metrox-viewmodel`.
- Navigation 3 `NavDisplay` built from the `EntryInstaller` set; saveable back stack; predictive back.
- Splash screen API, edge-to-edge, StrictMode in debug.
- Debug drawer (debug builds only): build info, feature flags.
- CI on GitHub Actions: build both flavors (debug and R8 release), unit tests, ktlint, Android lint with
  hard-coded text as an error, Dependency Analysis plugin, Konsist architecture tests, `licensee` allowlist,
  `foss` classpath gate (no `com.google.android.gms`, ML Kit or Firebase), APKs uploaded as artifacts.
- `benchmarks` and `baselineprofile` modules with a cold-start macrobenchmark (recorded, not yet gated).
- Write ADR-0014 (modules and extension points), ADR-0015 (theme engine) and an amendment to ADR-0013 (native
  build timing).

**Extension points:** `EntryInstaller`, `SettingsSection`, `FeatureFlag`.

**Requirements:** foundations for FR-UX-010 (string lint) and NFR-MAINT-001 (layering in CI).

**Spikes and gates:** S13 harness only (cold start measured, not gated).

**Automated tests:** Konsist rules; a Robolectric navigation test (navigate, back, recreate the activity).

**Try it**
1. Install the `foss` and `play` debug APKs.
2. The app opens on the Library placeholder. Go to Settings → About → open-source licenses.
3. Rotate the phone and use the predictive back gesture.
4. Send the app to the background and kill it (`adb shell am kill app.openscanner`). Reopen: the back stack is
   restored.
5. In the debug drawer, toggle a sample flag and see its placeholder appear and disappear.

**Exit gate:** CI green on both flavors. A throwaway PR that adds a `feature:hello` module shows its screen in the
app with no edits outside that module (proves auto-wiring); the PR is then closed.

---

### Phase 1: Design system and theme engine (M)

**Goal.** Quiet glass as a token-driven theme engine, and the app shell (dock, Scan orb, Library and Settings
frames) built from it.

**Build**
- `core:designsystem`:
  - the token model and `ThemeRegistry`/`ThemeResolver` (§3.4); Quiet glass dark and light: Saffron accent
    (`#F2B13A` / `#955A09`), paper `#161412` / `#F3EFE7`, ink `#F5F0E8` / `#221C14`
  - Mona Sans variable font, bundled: wide cut for titles, tabular figures for numbers
  - paper texture: one pre-baked tile per theme, drawn once with `drawWithCache`
  - `GlassSurface` on Haze 2.0.1 in three tiers (full, reduced, frosted) with the automatic tier policy
  - `MotionTokens` (springs per interaction class), honoring reduce motion and battery saver; haptics spec
  - line icon set; components: buttons, icon buttons, chips, switch, slider, segmented control, bottom sheet,
    undo snackbar host, list rows, section headers, empty state, page-stack thumbnail, dock, Scan orb (saffron
    glass, shape morph with `graphics-shapes`)
- `core:datastore`: typed DataStore with kotlinx.serialization and the per-feature factory; appearance settings
  (system/dark/light, glass auto/full/reduced/frosted).
- Shell: Library frame (search field at the top, empty state), the floating dock (Library · Scan orb · Settings),
  Settings → Appearance.
- A debug-only design-system gallery that mirrors the prototype's DesignSystem board.

**Extension points:** `ThemeSpec` registry.

**Requirements completed:** FR-UX-001, FR-UX-004, FR-UX-018.

**Spikes and gates:** **S14** glass cost: P90/P99 frame overrun with the dock over a scrolling grid of placeholder
stacks at 60 and 120 Hz, Haze Performance vs Balanced, frosted tier on a 3 GB device. The result sets the
automatic tier policy.

**Automated tests:** Roborazzi matrix: components and shell × dark/light × three glass tiers × LTR/RTL × 100/200 %
font. A contrast check for text on glass (≥ 4.5:1 per tier). Konsist: no color literals or raw fonts outside the
design system.

**Try it**
1. Switch theme between system, dark and light, and the glass tier between its four settings. Changes apply
   immediately.
2. Turn on battery saver: glass drops to frosted.
3. Set "Remove animations" in the system settings: no decorative motion plays.
4. Set font size to 200 %: the shell stays usable.
5. Compare the gallery side by side with the prototype artifact.

**Exit gate:** screenshots reviewed against the prototype; S14 recorded (ADR-0011 amended if the tier policy
changes). A debug-only third theme (e.g. high contrast) is added in under an hour without touching any screen
(proves the theme seam).

---

### Phase 2: Document store and library (M)

**Goal.** The document model, crash-safe storage and the library, filled with seeded documents so everything can
be tested before the camera exists.

**Build**
- `core:model`: `Document`, `Page`, `Recipe` v1 (§3.8), ids, `ProcessingState`.
- `core:database`: Room 3 on `BundledSQLiteDriver`; tables `document`, `page`, `ocr_result` (empty until P9),
  `version`; exported schemas and migration tests from the first version.
- `core:data`: `FileStore` (atomic `*.tmp` → `fsync` → rename; layout from ARD §7.3), document, page and trash
  repositories; the startup reconciliation task for orphan files and rows (deferred, low priority).
- `core:domain` use cases: create, rename, trash, restore, purge, reorder pages, delete pages, duplicate page,
  snapshot (a version snapshot of the document manifest before destructive operations).
- Coil 3 with a page-image `Fetcher` keyed on page id and recipe revision (loads the downscaled original for now).
- `feature:library`: recent documents as page stacks, empty state, open a document.
- `feature:document`: page grid, page scrubber ("go to page N"), drag reorder, multi-select delete and duplicate,
  rename, details sheet, delete with an undo snackbar.
- Trash with 30-day retention, restore and empty; the purge runs as periodic WorkManager work (WorkManager
  initialized on demand, ARD §16).
- Debug: "Seed sample library" from bundled fixture photos (documents of 1, 5, 50 and 300 pages).

**Extension points:** `DocumentAction` (Rename and Delete are the first contributions), `HomeSection`.

**Requirements completed:** FR-LIB-005, FR-LIB-006, FR-UX-005, FR-SEC-009.

**Spikes and gates:** **S5, part 1**: Room 3 accepts `BundledSQLiteDriver` through `setDriver()`; an instrumented
test asserts `sqlite_version()` and that FTS5 and trigram appear in `compile_options`; Room 3's minSdk is checked.

**Automated tests:** repository and use-case unit tests; Room migration scaffold; a FileStore crash-safety test
(the process dies between write and rename → no row points at a broken file); Compose UI test for delete → undo;
screenshots of the library and document screens with seeded data.

**Try it**
1. Debug drawer → seed the sample library.
2. Open the 300-page document and jump to page 250 with the scrubber.
3. Drag pages to reorder them; multi-select and duplicate two pages.
4. Delete a document, then tap Undo. Delete it again, open Trash and restore it.
5. Force-stop the app in the middle of seeding, then relaunch: no broken documents.

**Exit gate:** S5 part 1 answered; the 300-page document scrolls without visible jank on the reference device
(checked with JankStats in debug).

---

### Phase 3: Camera capture (M)

**Goal.** Real scans: Scan orb → camera → batch capture → a document in the library, surviving process death.

**Build**
- `feature:camera`:
  - CameraX 1.6.2 behind an internal `CameraFacade`: Preview, ImageAnalysis and ImageCapture in one
    `UseCaseGroup` with a shared `ViewPort` (ARD §8)
  - `ProcessCameraProvider` warmed off the main thread at app start, limited to the default back camera
  - the Scan orb and a static launcher shortcut start with a back stack of `[Camera]`
  - manual shutter (`MINIMIZE_LATENCY`, ZSL only when supported); single and batch modes; page tray with
    thumbnails, retake, delete and reorder; page counter
  - torch (optionally kept on between scans), grid, level indicator, shutter-sound toggle that respects
    `mustPlayShutterSound()`; tap to focus and expose, focus lock
  - the camera always uses the theme's dark variant
- Data safety: the original JPEG is written atomically before any processing; the session is a draft document
  from the first capture; a resume card on the library offers recovery; reopening the camera within a
  configurable window offers "Add pages to ‹last document›?".
- `feature:onboarding`: only the first-run camera permission explainer in plain language (interactive onboarding,
  FR-UX-012, is P1).
- The `CaptureMode` SPI in `feature:camera:api`; `capture:document` is its first contribution (full frame for now).
- Debug: **dataset capture** saves raw frames, EXIF and device info for the eval datasets (§5).

**Extension points:** `CaptureMode`.

**Requirements completed:** FR-CAP-007, FR-CAP-009, FR-CAP-010, FR-CAP-011.

**Spikes and gates:** **S12, part 1**: orb → first preview frame, warm and cold; provider init with and without the
camera limiter; hardware level and ZSL support on both reference devices; `CameraXViewfinder` vs `PreviewView`
(choose one). **S15, part 1**: memory during a 50-page capture.

**Automated tests:** draft-session state machine unit tests; an instrumented CameraX smoke test on the emulator;
an instrumented process-death test with a fake camera source (capture 30 pages, kill, recover 30); a
macrobenchmark for orb → first preview frame.

**Try it**
1. Tap the Scan orb; the camera opens.
2. Capture 10 pages. Reorder, retake and delete pages in the tray, then tap Done: the document is in the library.
3. Capture 30 pages, then kill the app (`adb shell am kill`). Reopen: the resume card restores all 30.
4. Reopen the camera within the window: "Add pages to ‹last document›?" appends the new pages.
5. Turn the torch on; it is still on in the next scan if that option is set. Toggle the shutter sound.
6. Long-press the launcher icon → Scan shortcut opens straight into the camera.

**Exit gate:** warm orb → preview < 700 ms on the reference device (NFR-PERF-002), or a recorded gap with a plan;
the 30-page recovery test passes; viewfinder choice recorded.

---

### Phase 4: Export, share, save, print (M)

**Goal.** Close the loop early: capture → share as PDF or images in three taps.

**Build**
- `engine:pdf:api` with `PdfExporter`; `engine:pdf:mupdf` on the prebuilt `fitz` AAR: one new document per export
  on its own single-threaded dispatcher, pages added one at a time, JPEG bytes embedded unchanged as `DCTDecode`
  (originals for now; renders from P5). The reproducible-output option is used if the prebuilt version has it.
- Export pipeline in `core:domain`: `ExportSpec`, the `Exporter` SPI, export cache in `cache/export/{specHash}`.
  Exporters: PDF, JPG (one file per page), ZIP, long image (vertical stitch). TXT follows in P9.
- Filename templates (`{title}`, `{date:yyyy-MM-dd}`, `{counter}`) and page ranges.
- `feature:sendto`: share sheet (format, page range, quality, filename; the size estimate arrives in P11) through
  `FileProvider` with temporary grants; Save via SAF with a remembered default folder (persisted URI permission);
  Print through the Android print framework (page range, preview).
- Document actions: Share (primary), Save, Print.
- Camera "Done" opens the document with Share as the primary action (the full review screen comes in P5).
- The details sheet shows the last export.

**Extension points:** `Exporter`.

**Requirements completed:** FR-SND-002, FR-SND-004, FR-CNV-003, FR-PDF-008, FR-UX-003.

**Spikes and gates:** **S1, v1.0 part** on the prebuilt: writer throughput and memory for a 300-page export (the
choice between `fitz` bindings and our own JNI over the C API is confirmed in P13 with the source build). **S8**
starts: CI reports per-ABI native library sizes.

**Automated tests:** exporter unit tests (filename tokens, page ranges); an instrumented test that exports PDFs,
checks that the embedded JPEG bytes equal the source bytes, and hands the files to a CI step running
`qpdf --check`; a Compose UI test proving capture (fake camera) → Done → Share → chooser in ≤ 3 taps.

**Try it**
1. Scan 3 pages → Done → Share → PDF → send to an email or chat app. Open it in Chrome and in Acrobat.
2. Save to Downloads through the system picker. Save again: the same folder is offered first.
3. Print → the preview shows all pages; print pages 2–3 only.
4. Share the same document as ZIP and as a long image.

**Exit gate:** a 20-page PDF export finishes in < 3 s (NFR-PERF-008) and passes `qpdf --check`; the ≤ 3-tap UI test
passes.

---

### Phase 5: Detection, crop and the review screen (L)

**Goal.** Pages come out cropped and flat, and any page can be re-cropped later without loss.

**Build**
- `engine:imaging:api` (`Quad`, `PageImage`, `Detector`, `Warper`, `Renderer`) and `engine:imaging:native` (C++
  through JNI on the prebuilt OpenCV):
  - classic detector (Hough lines + perimeter scoring), which stays as the fallback and verifier in P6
  - quad re-fit on the full-resolution still through the shared `ViewPort`
  - full-resolution `warpPerspective`, aspect-ratio estimation, paper-size override
  - frame hand-off as in ARD §8: Y plane by direct `ByteBuffer`, detection in sensor orientation, only the eight
    output floats rotated, pooled buffers
- Live overlay from the classic detector on the analysis stream.
- Recipe v1 per page (quad, rotation, page size); render cache keyed by `sha256(recipe ‖ originalHash ‖
  engineVersion)`; thumbnails come from renders; the Coil fetcher keys on the recipe revision.
- **Job graph:** the `PipelineStep` SPI and a `DocPipeline` with one unique WorkManager chain per document
  (`APPEND_OR_REPLACE`); steps are idempotent, keyed by `(pageId, inputHash, engineVersion)`. First step: Render.
- `feature:editor`: the single review screen with a page strip. Crop editor: drag corners and whole edges, loupe at
  ≥ 2.5×, snap to detected edges, Auto / Full / Reset; rotate; delete and retake from the strip. Filters join in P7.
- Shared-element transition from thumbnail to editor (key `page/{id}`).
- Exports switch from originals to renders.
- Golden-image harness in `core:testing` (perceptual diff), running on device or emulator.

**Extension points:** `PipelineStep`, `RecipeOp`, `Detector`.

**Requirements completed:** FR-EDT-001, FR-EDT-002, FR-EDT-008, FR-UX-002.

**Spikes and gates:** **S4, part 1**: classic detector time per frame and corner error on the first eval set.

**Automated tests:** golden tests for warp on fixture photos; recipe round-trip and cache-key tests; render
idempotency (running a step twice changes nothing); accessibility actions to move crop handles; review-screen
screenshots.

**Try it**
1. Scan a page held at a tilt: it appears cropped and rectangular.
2. Open the review screen. Drag one whole edge, then a corner with the loupe. Let it snap to the edge. Rotate.
   Reset.
3. Close the app, reopen, re-crop the same page and export it: no visible quality loss compared with the first
   export.
4. Scan a page at about 45° tilt: the output is rectangular.

**Exit gate:** crop drag latency ≤ 1 frame (FR-EDT-001); re-editing after a restart is pixel-identical to a fresh
render (FR-EDT-007 for crop and rotate).

---

### Phase 6: Smart capture (L)

**Goal.** Hands-off capture: ML detection at display rate, auto-capture and spoken guidance.

**Build**
- ONNX Runtime from the prebuilt AAR; an ORT session manager in `engine:imaging:native` (the session is created
  while the preview starts and released when the camera closes or on `onTrimMemory`).
- DocQuadNet-256 baseline (Apache-2.0) at 10–15 Hz; Lucas-Kanade optical-flow tracking between passes; One-Euro
  smoothing; overlay drawn in a Compose `Canvas` at display rate; the classic detector as fallback and verifier;
  full-frame fallback when nothing is found.
- Signals: stability, sharpness (variance of Laplacian), glare, exposure, edge cut-off, distance.
- Auto-capture with countdown ring, haptic and sound; can be switched off.
- Guidance engine: one state machine that drives hint chips, a single polite live region for TalkBack, a TalkBack
  custom action "Capture", and announcements on detection and capture.
- Quality gate: a non-blocking "Retake?" chip, not shown again for that page once dismissed.
- Shutter → cropped preview warped from the last analysis frame, swapped for the full-resolution result when it
  arrives.
- Lens choice: bind the default logical camera first; after the first frame read the minimum focus distance and
  zoom range in the background; prefer zoom < 1.0 over physical camera ids; cache the learned choice per device
  model.
- `core:presets` introduced with its first data pack: the device-quirks table.
- Detection rate throttled by thermal status; device tier detection (T0/T1/T2) in `core:common`.

**Extension points:** a second `Detector`; data packs in `core:presets`.

**Requirements completed:** FR-CAP-002, FR-CAP-003, FR-CAP-004, FR-CAP-005, FR-CAP-006, FR-CAP-008.

**Spikes and gates:** **S4, complete**: ORT time per pass at 192 and 256 px, 2 vs 4 threads, default CPU EP vs
XNNPACK, detection Hz over 10 minutes of thermal load, detection rate and corner error per eval subset. **S12,
part 2**: shutter → cropped preview.

**Automated tests:** table-driven guidance state-machine tests; tracking and One-Euro tests on recorded frame
sequences (replayed from P3 dataset captures); a nightly detection eval (detection rate, corner error); an
accessibility test of the live region.

**Try it**
1. Put a 10-page stack under the phone and turn pages: every page is captured without touching the shutter.
2. Under a desk lamp, angle a glossy page: "Glare" appears. Move far away: "Move closer".
3. Turn on TalkBack, close your eyes and scan 3 pages using only the spoken hints.
4. On a multi-camera phone, hold an A4 page at 15 cm: it is captured sharp with no manual action.

**Exit gate:** overlay ≥ 24 fps (NFR-PERF-003); ≥ 95 % detection on the eval set, or a recorded gap with the
fine-tune plan (§5); shutter → cropped preview < 400 ms (NFR-PERF-004); detector still ≥ 10 Hz after 10 minutes.

---

### Phase 7: Enhance: filters, adjustments, orientation (M)

**Goal.** Scans look clean by default, and switching looks is instant.

**Build**
- Native filters in `engine:imaging:native`:
  - background estimate at 1/8 scale divided out of the Lab L channel (shadow removal, paper whitening, Auto)
  - Original, Magic Color, Grayscale, B&W (adaptive Sauvola/Wolf on integral images, plus true 1-bit), Lighten,
    Eco/ink-saver, Whiteboard (saturation boost, glare flattened to white); white balance
  - brightness, contrast, detail
- The Auto filter picks color, gray or B&W per page; pages with a little color are never forced to gray.
- `FilterSpec` registry. Preview: an AGSL `RuntimeShader` on API 33+ (compiled once; switching is a uniform swap;
  the 1/8-scale background map is a child shader), a downscaled native render below API 33.
- Page orientation with PP-LCNet_x1_0_doc_ori on ORT (0/90/180/270), and deskew from the dominant text-line
  angle, as pipeline steps after capture.
- Review screen: filter row with live preview, adjustments sheet, apply to all or selected pages, Reset to
  original.
- Document mode uses Auto as its default filter.

**Extension points:** `FilterSpec`; more `RecipeOp`s and `PipelineStep`s.

**Requirements completed:** FR-EDT-003, FR-EDT-004, FR-EDT-005, FR-EDT-006, FR-EDT-007.

**Spikes and gates:** **S7**: filter switch time with AGSL and with the native path on an API 30–32 device;
preview vs export parity per filter; shadow normalization quality on a shadowed-page set.

**Automated tests:** golden tests per filter (preview and export within the perceptual threshold); orientation
eval (≥ 98 %); microbenchmarks for native filters; Auto choice against a labelled set (≥ 90 %).

**Try it**
1. Scan a page with a hand shadow on it: Auto removes the shadow.
2. Flick quickly through every filter: no lag.
3. Apply B&W to a receipt, then Grayscale to all pages, then Reset one page to original.
4. Scan a page upside down: it is rotated automatically.
5. Export and compare the PDF with what the review screen showed.

**Exit gate:** filter switch < 100 ms on every tier (otherwise add the GLES 3 path, ARD §8); slider preview
≥ 30 fps; re-editing after restart is pixel-identical (FR-EDT-007 complete).

---

### Phase 8: Capture modes (L)

**Goal.** Every v1.0 capture mode, each one a self-contained plug-in.

**Build**
- Mode switcher in the camera (one swipe); each mode also contributes a quick action to the library.
- `capture:idcard`: ID-1 aspect prior, guided front and back, composed at true size on A4 or Letter.
- `capture:book`: spread detection, spine split, page counter ("pp. 34–35"), LTR/RTL toggle.
- `capture:whiteboard`: glare masked before edge scoring, keystone correction, Whiteboard filter by default.
- `capture:receipt`: tall-aspect prior, receipt filter, document type `receipt`.
- `capture:barcode`: zxing-cpp 3.1.1 on the `ImageProxy` at 1280x720 with formats restricted; actions for URL,
  Wi-Fi, vCard and text; payment URIs are shown, never paid; scan history (its own table and screen).
- Each mode brings its detector config, guide overlay, post-processing, default filter, default document type,
  quick action and strings. The camera core does not change.

**Extension points:** `CaptureMode` with six implementations; `HomeSection` quick actions.

**Requirements completed:** FR-CAP-013, FR-CAP-014, FR-CAP-015, FR-CAP-016, FR-CAP-017, FR-CAP-019, FR-LIB-001.

**Spikes and gates:** **S4** detection rate per mode.

**Automated tests:** ID composition geometry (85.6 × 54 mm ± 1 mm in the PDF); book page order for LTR and RTL;
zxing fixtures for QR, DataMatrix, PDF417, EAN/UPC and Code128; Konsist: capture modules depend only on
`feature:camera:api`, `engine:imaging:api` and UI core.

**Try it**
1. ID card: scan front and back, print at 100 %, measure the card with a ruler.
2. Book: scan two spreads in LTR, then two in RTL; check the page order.
3. Whiteboard: scan a glossy board at an angle.
4. Receipt: scan a 40 cm receipt end to end.
5. QR: scan a Wi-Fi code (join prompt) and a payment code (shown, not paid).

**Exit gate:** every mode meets its acceptance criterion. Removing any one capture module from the build still
compiles and runs (proves plug-in isolation).

---

### Phase 9: On-device OCR (L)

**Goal.** Every page gets text in the background, and exported PDFs become searchable.

**Build**
- `engine:ocr:api` (`OcrEngine`; words, lines and blocks with boxes and confidence; reading order) and
  `engine:ocr:paddle`: PP-OCR detection, Latin recognition and text-line orientation on ORT, bundled (models chosen
  in S3); heuristic reading order (XY-cut or column clustering over line boxes).
- An OCR `PipelineStep` after Render: 2–4 threads, at most one detection and one recognition session resident,
  released on `onTrimMemory`; engine and model versions stored with each result; worker concurrency from S15.
- Engine selection policy: the phone's languages pick engine and pack. Only Latin is installed now; non-Latin phone
  languages show a "pack needed" state that P12 completes.
- Status badges on library and document: processing, queued, done, failed (with retry).
- Invisible text layer in `PdfExporter`: text render mode 3, an embedded glyphless CID font (Identity-H with a
  ToUnicode map), per-word horizontal scaling; an "Include searchable text" switch in the share sheet.
- TXT exporter in reading order.
- Document screen: a Text view (read and edit OCR text; edits are marked `userEdited`); long-press on the page image
  selects a word, then a line, then a block; Copy all (a `DocumentAction`).

**Extension points:** `OcrEngine` and the selection policy; a TXT `Exporter`; the OCR `PipelineStep`.

**Requirements completed:** FR-OCR-001, FR-OCR-004, FR-OCR-005, FR-CNV-004, FR-CNV-005, FR-LIB-008.

**Spikes and gates:** **S3**: CER/WER and word-box IoU, seconds per page, peak RSS on the 3 GB device, thread count,
reading-order accuracy (PP-OCRv5 mobile vs PP-OCRv6 tiny/small vs Tesseract fast); NFR-PERF-005 is re-set from the
data. **S15, part 2**: batch memory with OCR running. **S11, part 1**: text-layer validity (`qpdf`, pdf.js,
Acrobat, MuPDF round-trip; selection IoU ≥ 0.8).

**Automated tests:** nightly OCR eval (CER per script); selection-box IoU on generated PDFs; pipeline idempotency
(re-running never duplicates results); 100-page batch peak PSS < 300 MB on the 3 GB device.

**Try it**
1. In airplane mode, scan a letter. The badge goes processing → done.
2. Open Text, fix a misread word.
3. Long-press a word on the page image, extend to the line, copy it.
4. Share the PDF, open it in Chrome: select text and find a word with Ctrl+F.
5. Export as TXT and check the reading order of a two-column page.

**Exit gate:** CER ≤ 2 % on printed Latin (FR-OCR-003 Latin part); OCR never blocks the UI; S3 numbers recorded and
the PRD target updated.

---

### Phase 10: Search (M)

**Goal.** Find any document by its title or by a word on any page, instantly.

**Build**
- Migration adding two `@Fts5` tables: words (`unicode61 remove_diacritics 2` with prefix indexes, ranked with
  `bm25()`) and substrings (`trigram`). An Index `PipelineStep` after OCR. Title edits and OCR edits re-index the
  page within 2 s.
- `SearchProvider` SPI with title and text providers: snippets, highlight offsets mapped back to word boxes;
  one- and two-character CJK queries fall back to a `LIKE` scan.
- `feature:search`: the field at the top of the library opens search; results grouped by Title and Text; tapping a
  text hit opens the page with the matches highlighted on the image; local search history.

**Extension points:** `SearchProvider`.

**Requirements completed:** FR-OCR-006, FR-OCR-007, FR-LIB-007.

**Spikes and gates:** **S5, part 2**: index size per 1,000 pages; latency of word, prefix, substring and CJK queries
on a 10 k-page library.

**Automated tests:** instrumented FTS tests: "resume" finds "résumé", partial words, CJK; a latency benchmark on a
synthetic 10 k-page database; a UI test from query to highlighted hit.

**Try it**
1. Search for a word from the middle of a scanned page.
2. Search without accents for an accented word.
3. Search three letters from inside a word.
4. Edit an OCR word, then search for the corrected word straight away.
5. Tap a text result: the page opens with the word highlighted.

**Exit gate:** first results ≤ 150 ms on 10 k pages (FR-OCR-007).

---

### Phase 11: "Fit under X" and compact PDFs (M)

**Goal.** Exports meet portal size caps, and the user sees the size before exporting.

**Build**
- CCITT G4 for black-and-white pages in `PdfExporter` (MuPDF's fax encoder).
- The size optimizer (ARD §10): sample encoding per page; per-page PDF overhead plus text layer plus the one-time
  font cost; a search along DPI → gray → B&W → quality with bisection inside each step; JPEG passthrough makes the
  shown size the real size; a split into N parts is proposed when even the floor setting is too big.
- Size presets (≤ 50/100/200/300/500 KB, 1/2/5/10/20/25 MB) as a versioned data pack in `core:presets`; saved user
  presets per portal (`export_preset` table).
- Share and save sheet: preset chips, the predicted size, "best achievable" explanation, auto-split; works for JPG
  exports too.
- jpegli is measured against libjpeg-turbo; adoption waits for the source build in P13.

**Extension points:** size-preset data pack; optimizer options on `ExportSpec`.

**Requirements completed:** FR-PDF-005, FR-SND-001.

**Spikes and gates:** **S11, part 2**: prediction error from 50 KB to 25 MB across document types; a 2-page
certificate legible at 200 KB; identical bytes for identical inputs.

**Automated tests:** optimizer unit tests (chain order, bisection, split); prediction accuracy over the fixture
corpus (± 15 %); a property test that output never exceeds the cap silently.

**Try it**
1. Scan a 2-page certificate → Share → "≤ 200 KB". The predicted size shows; the shared file is ≤ 200 KB and
   legible.
2. Ask for "≤ 1 MB" on a 30-page document: a split is proposed.
3. Save a preset "Visa portal ≤ 2 MB" and use it on another document.

**Exit gate:** prediction within ± 15 %; the cap is never exceeded on the fixture corpus.

---

### Phase 12: Language packs, model registry and privacy guarantees (M)

**Goal.** Non-Latin scripts through verifiable packs, and proof that nothing leaves the device unannounced.

**Build**
- Model registry: a signed manifest (`id`, `version`, `sha256`, `sizeBytes`, `license`, `minAppVersion`, `urls`),
  bundled and refreshable; atomic install into `files/models/{id}/{version}`; the old version is kept until the new
  one loads.
- The app's first network code, and the `INTERNET` permission, arrive here: resumable, checksummed pack downloads
  (unmetered only by default for large packs), user-configured mirror URLs, and sideloading a pack file through SAF.
- Script packs: Cyrillic, Greek, Arabic, Devanagari, Chinese, Japanese and Korean recognizers from GitHub Releases.
- Phone-language-first selection completed: a one-tap pack suggestion when recognition confidence is low; affected
  pages are re-OCRed after install.
- `core:security`: `EgressClient`, the only network client, which logs time, host, bytes and document for every
  request; Settings → Privacy → "What left this device".
- Settings → Text recognition: languages, installed packs, storage used.
- The CI license gate also checks model licenses from the manifest.

**Extension points:** `ModelPack`; `EgressClient` (all later destinations and AI providers go through it).

**Requirements completed:** FR-OCR-002, FR-OCR-003, FR-SEC-002, FR-SEC-003, FR-SEC-008.

**Spikes and gates:** **S3** remainder: CER per added script.

**Automated tests:** a tampered pack is rejected; an interrupted download resumes; a sideload works with networking
off; a **zero-egress test** (fresh install + every P0 flow → 0 requests) in CI; Konsist forbids network APIs outside
`EgressClient`; CER ≤ 5 % per added script.

**Try it**
1. Set the phone language to Russian and scan a Cyrillic page. Accept the pack suggestion: the pack downloads, the
   page is re-OCRed and becomes searchable.
2. Open "What left this device": the download is listed with host and size.
3. In airplane mode, sideload a pack file from Downloads: it installs. Try a corrupted file: it is rejected.

**Exit gate:** the zero-egress test is green; 100 % of network paths go through `EgressClient` (NFR-PRIV-001/002).

---

### Phase 13: Release hardening (L)

**Goal.** v1.0 meets every P0 acceptance criterion and NFR budget, and ships reproducibly to F-Droid and Play.

**Build**
- **From-source native builds** (ADR-0013): MuPDF 1.28.5 as a submodule (`TOFU`, `TOFU_CJK`, unused parts off);
  ONNX Runtime 1.30 reduced-operator, CPU EP only, telemetry off; OpenCV 4.14 slim with KleidiCV; zxing-cpp;
  libjpeg-turbo. Output parity with the prebuilt builds is proven with the golden-image and OCR eval harnesses
  before `source` becomes the default. Native builds are cached in CI. (This can run as a background track from
  P6, §5.)
- Final S1 decision: `fitz` bindings or our own JNI over the C API.
- **F-Droid:** recipe, reproducible builds in a fixed-core container with pinned AGP and R8, `baseline.prof`
  reproducibility; CycloneDX SBOM; Gradle dependency verification; Renovate.
- **Size:** `foss` per-ABI APK < 45 MB, `play` base < 30 MB.
- **Performance:** Baseline and Startup Profiles for startup, library scroll, camera and review; the library shows a
  cached first page and calls `reportFullyDrawn()`; Compose runtime flags only where S13 shows a gain;
  macrobenchmark gates for every v1.0 budget.
- **Accessibility:** TalkBack through every P0 flow; a blind-tester session for FR-CAP-005; 200 % font; ATF checks.
- **Localization:** Weblate or Crowdin set up (PRD open question 11); Arabic RTL verified; per-app language picker.
- **Privacy and compliance:** Exodus scan (0 trackers); permission audit; `dataExtractionRules`; scans absent from
  the gallery; at most one review prompt; third-party notices and source link checked.
- **Diagnostics screen:** engine versions, model inventory, job queue state, ring-buffer log, user-initiated
  export.
- **Release pipeline:** signed APKs on GitHub Releases, F-Droid submission, Play internal → open testing →
  production; `versionCode` scheme from ARD §17.

**Requirements completed:** FR-SEC-001, FR-SEC-007, FR-UX-006, FR-UX-009, FR-UX-010, FR-UX-011, and every v1.0 NFR
gate.

**Spikes and gates:** **S8** (size), **S13** (cold start and jank), **S16** (reproducibility).

**Try it:** the full PRD flow F1 on both reference devices and the 3 GB device, with TalkBack, in Arabic, and in
airplane mode; then install from the F-Droid test build and from Play internal testing.

**Exit gate:** the PRD §13 v1.0 exit criteria: every P0 acceptance criterion and v1.0 NFR budget met, zero-egress
test green, F-Droid submission made, Play open testing live.

---

## 5. Parallel tracks

| Track | Starts | What it delivers | Feeds |
|---|---|---|---|
| **Eval datasets** | P3 (dataset capture) | Labelled quads per mode; OCR pages with transcriptions per script; filter "Auto" labels; orientation set. Only the owner's own documents, public-domain or synthetic material | P6, P7, P8, P9, P12 |
| **Detector fine-tune** | After P5, once the dataset is large enough | DocQuadNet fine-tuned in-house (training-data licenses checked). The baseline ships if the fine-tune isn't ready | P6 gate, P8 |
| **From-source native** | Any time after P6 | `third_party/` builds behind `openscanner.native=source`, parity checks | P13 |
| **Design review** | Every UI phase | Screenshots compared with the prototype artifact; the prototype stays the visual source of truth | P1–P12 |
| **Docs** | Every phase | ARD/ADR updates whenever a spike changes a decision | All |

**Devices.** Pixel 6a and Galaxy A55 (reference), a 3 GB device (memory, frosted glass, T0 tier) and an API 30–32
device (S7, glass tiers). CI uses emulators; device runs are manual until a self-hosted device or Firebase Test Lab
is set up for perf gates.

---

## 6. Traceability: P0 requirements → phase

"Completes" is the phase where the acceptance criterion is met. Work on several requirements starts earlier (for
example FR-EDT-008 page operations start in P2, insert and retake in P3, rotate in P5).

| Phase | Completes |
|---|---|
| P1 | FR-UX-001, FR-UX-004, FR-UX-018 |
| P2 | FR-LIB-005, FR-LIB-006, FR-UX-005, FR-SEC-009 |
| P3 | FR-CAP-007, FR-CAP-009, FR-CAP-010, FR-CAP-011 |
| P4 | FR-SND-002, FR-SND-004, FR-CNV-003, FR-PDF-008, FR-UX-003 |
| P5 | FR-EDT-001, FR-EDT-002, FR-EDT-008, FR-UX-002 |
| P6 | FR-CAP-002, FR-CAP-003, FR-CAP-004, FR-CAP-005, FR-CAP-006, FR-CAP-008 |
| P7 | FR-EDT-003, FR-EDT-004, FR-EDT-005, FR-EDT-006, FR-EDT-007 |
| P8 | FR-CAP-013, FR-CAP-014, FR-CAP-015, FR-CAP-016, FR-CAP-017, FR-CAP-019, FR-LIB-001 |
| P9 | FR-OCR-001, FR-OCR-004, FR-OCR-005, FR-CNV-004, FR-CNV-005, FR-LIB-008 |
| P10 | FR-OCR-006, FR-OCR-007, FR-LIB-007 |
| P11 | FR-PDF-005, FR-SND-001 |
| P12 | FR-OCR-002, FR-OCR-003, FR-SEC-002, FR-SEC-003, FR-SEC-008 |
| P13 | FR-SEC-001, FR-SEC-007, FR-UX-006, FR-UX-009, FR-UX-010, FR-UX-011 |

Total: 60 (44 features + 16 cross-cutting rules), matching PRD §13.

**v1.0 NFRs:** NFR-PERF-001 (P0 measured, P13 gated) · NFR-PERF-002 (P3) · NFR-PERF-003 (P6) · NFR-PERF-004 (P6,
P7) · NFR-PERF-005 (P9) · NFR-PERF-007 (P13) · NFR-PERF-008 (P4, P9) · NFR-MEM-001 (P9, P13) · NFR-SIZE-001 (P13) ·
NFR-BATT-001 (P6, P13) · NFR-REL-001/002 (P3, P13) · NFR-PRIV-001/002/003 (P12, P13) · NFR-SEC-003 (P13) ·
NFR-A11Y-001 (P13) · NFR-I18N-001 (P0 lint, P13) · NFR-LEGAL-001/002 (P0, P12, P13) · NFR-MAINT-001 (P0).

---

## 7. Spikes → phase

| Spike | Phase(s) | Decision it unlocks |
|---|---|---|
| S1 MuPDF writer | P4 (prebuilt), P13 (source, binding choice) | Writer path; export speed |
| S3 OCR bake-off | P9 (Latin), P12 (other scripts) | Default models per script; OCR budget |
| S4 Detector and tracking | P5 (classic), P6 (ML), P8 (per mode) | Model, input size, threads, EP |
| S5 Search on Room 3 | P2 (driver), P10 (performance) | Driver wiring; FTS design confirmed |
| S7 Filter speed and parity | P7 | AGSL vs native preview; GLES path needed or not |
| S8 Size budget | P4 (reporting), P13 (gate) | Which optional native parts to cut |
| S11 "Fit under X" and PDF output | P9 (text layer), P11 (prediction) | Estimator design; jpegli |
| S12 Camera latency | P3 (open), P6 (shutter → preview) | Viewfinder choice; warm-up strategy |
| S13 Cold start and jank | P0 (harness), P13 (gate) | Profiles; Compose flags |
| S14 Glass cost | P1 | Automatic glass tier policy |
| S15 Batch memory | P3 (capture), P9 (OCR) | Worker concurrency; session residency |
| S16 Reproducibility | P13 | F-Droid build setup |

S2, S6, S9 and S10 belong to v1.1+ and are not in this plan.

---

## 8. Risks and cut lines

| Risk | Phase | Cut line if it bites |
|---|---|---|
| ML detector below 95 % or too slow | P6 | Ship the classic detector with tracking; keep ML behind a flag until the fine-tune lands |
| Book spine split unreliable | P8 | Ship Book mode with a manual split line the user can drag |
| AGSL preview doesn't match export | P7 | Use the downscaled native preview on all API levels |
| OCR slower than 1.5 s/page | P9 | OCR is background work anyway; re-set NFR-PERF-005 from S3 data |
| Prebuilt MuPDF lags 1.28.5 or lacks the reproducible option | P4 | Accept it in development; the source build in P13 restores the pin |
| From-source native builds take longer than planned | P13 | Start the track at P6; release `play` from the source build first, F-Droid when reproducible |
| Metro, Haze 2.0 or Room 3 problems | P0–P2 | The documented fallbacks: Hilt 2.60.1; `GlassSurface` over tint (frosted); Room 2.x with raw FTS5 |
| Phases run long | Any | Cut inside the phase, never the Definition of done; move polish to the next phase behind a flag |

---

## 9. Inputs needed before Phase 0

1. **Package name and application ID** (PRD open question 2). Suggestion: Kotlin namespace `app.openscanner`, which
   matches the ARD's intent actions (`app.openscanner.action.SCAN`). The application ID can still change before the
   first store upload, because it is separate from the namespace.
2. **SPDX identifier** (PRD open question 3), needed for source file headers. Suggestion: `AGPL-3.0-or-later`,
   matching MuPDF.
3. **Devices on hand** for the spikes (§5).
4. **CI budget.** The repository is private, and GitHub Actions minutes for private repositories are limited.
   Android builds with native code use many minutes, so decide on the plan tier or a self-hosted runner.
