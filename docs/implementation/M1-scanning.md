# Milestone 1: Scanning, implementation plan

| | |
|---|---|
| **Status** | v1.0 of the plan |
| **Date** | 2026-10-07 |
| **Owner** | @sayantanroy47 |
| **Milestone** | [ROADMAP §4](../ROADMAP.md#4-milestone-1-scanning), phases 1.1–1.26, release v1.0 |
| **Rules** | [ROADMAP §2](../ROADMAP.md#2-rules-for-every-phase): no mocks, JDK 24, verification lanes, definition of done |
| **Starting point** | The code audit of 2026-10-07 ([DEFERRALS.md §8](../DEFERRALS.md#8-built-but-not-connected-audit-of-2026-10-07)) |

The roadmap says **what** each phase delivers and how it is accepted. This file says **how**: ordered tasks, the
files each task creates or changes, the tests that prove it, and the pull requests that carry it.

---

## Contents
1. [How to use this plan](#1-how-to-use-this-plan)
2. [Where the code stands](#2-where-the-code-stands)
3. [Decisions this plan makes](#3-decisions-this-plan-makes)
4. [Phase order and parallel work](#4-phase-order-and-parallel-work)
5. [Stage A: Core scanner, for real](#5-stage-a-core-scanner-for-real) (1.1–1.11)
6. [Stage B: Scan from anywhere](#6-stage-b-scan-from-anywhere) (1.12–1.13)
7. [Stage C: Capture pro](#7-stage-c-capture-pro) (1.14–1.24)
8. [Stage D: Ship](#8-stage-d-ship) (1.25–1.26)
9. [Milestone exit checklist](#9-milestone-exit-checklist)

---

## 1. How to use this plan

> **Where the project actually stands: [`STATE.md`](STATE.md).** That file is the authority, and it is kept
> current after every round. This plan states *what to build*; STATE records *what is built, with evidence*.
>
> **The checkboxes in this file are Phase 1.1 only, and only that far.** Phase 1.1's twenty complete tasks are
> ticked; the four partial ones are not. Nothing from Phase 1.2 onward is ticked, because none of it is
> started — **Milestone 1 is 26 phases and 213 tasks, of which Phase 1.1 is 24.** A tick here means a task
> finished *and* was verified; where a task is partly done, STATE.md says which part.

- **Task ids** are `<phase>-<nn>`, for example `1.4-07`. Commits and PR descriptions cite them.
- **Branches** are `impl/m1-<phase>-<slug>`, for example `impl/m1-1.4-smart-capture`. Each phase lists its PRs; a
  PR merges when its own tasks are done and the verification lanes are green. The phase is done when its exit
  checklist is ticked.
- **CI comes later** (owner's decision, 2026-10-07). Until a CI service exists, "in CI" in this plan means the
  local gate from 1.1-12: `./gradlew verifyAll` (host and interop lanes) plus `./gradlew
  connectedFossDebugAndroidTest` on the local emulator, run before every merge. Every check is written as a Gradle
  task, so the CI workflow later only calls those tasks.
- **Paths** are relative to the repository root. Kotlin sources live under `src/main/kotlin/app/openscanner/…`;
  this plan shortens that to the module and file name, for example `feature/camera/impl: CameraViewModel.kt`.
- **Tests** name their lane: **host** (JVM unit, Robolectric, Roborazzi), **emulator** (`androidTest`),
  **interop** (qpdf, pdf.js, mutool, LibreOffice), **eval** (corpus runners), **device** (owner's phone, sign-off).
- **Tick boxes** as work lands. A task that turns out to be wrong is struck through with a one-line reason, never
  silently deleted.
- **Sizes:** S ≈ 1 week, M ≈ 2 weeks, L ≈ 3 weeks, XL ≈ 4 weeks, for one developer.

### Design fidelity
The approved design files are the prototype artboards in `docs/design/prototype/` (Main, Camera, Review, Document,
Share, Search, Settings, each dark and light; Camera is always dark) and the `DesignSystem` board, published in the
private prototype artifact. **No new artboards are drawn** (owner's decision, 2026-10-07): a screen with no artboard of
its own follows the closest approved one, with tokens, components and motion from the DesignSystem board.

Every phase that adds or changes a screen ends with a **fidelity check**: the fidelity report from task 1.2-08 puts
the phase's screenshots next to the approved artboard in both themes, and differences are fixed or recorded in the
PR.

| Screen added in M1 | Compared with |
|---|---|
| Camera mode carousel, live detection and auto-capture, barcode overlay, text grab, continuous and duplex prompts, page-turn capture, AR translate, photo multi-shot guide | `Camera` |
| Crop loupe, edge handles, paper-size sheet, page strip, clean-up panel and brush, dewarp curve handles, split line, ID photo editor | `Review` / `ReviewLight` |
| Page viewer, text sheet, selection, proofreading, side-by-side translation, table result, evidence verify, document picker for move/split/merge | `Document` / `DocumentLight` |
| Barcode result sheet, return sheet for scan-for-result, preset row and save options, import progress, contact and MRZ confirmation sheets, ID photo export | `Share` / `ShareLight` |
| Trash | `Main` / `MainLight` (document rows) |
| Languages, barcode history, licenses, diagnostics, Scanning and Text recognition sections | `Settings` / `SettingsLight` |
| Search with page-jump highlights | `Search` / `SearchLight` |
| Onboarding | `Main` plus the DesignSystem board |
| Widgets and the Quick Settings tile | The DesignSystem board (palette, type, Android notes) |

---

## 2. Where the code stands

The audit (DEFERRALS §8) changes the starting point of Stage A. The MVP built many pieces well and tested them,
but did not connect them. In short:

| Area | Real and tested | Not connected or missing |
|---|---|---|
| Build | 47 auto-discovered modules, conventions, flavors, `resourcePrefix`, lint rules | JDK 21 pin; no CI, ktlint, Konsist, screenshots, `androidTest`, native build, SPDX; Metro not used (hand-written `AppContainer`); leftover `TEMPORARY PROBE` block; missing `proguard-rules.pro` |
| Camera | CameraX facade, session state machine, `GuidanceEngine` (~25 tests), `ClassicDocumentDetector` (14 tests), crash-safe page writes | Analyzer never set; Finish bypasses `CameraAction.Finish`; `onCaptured` before `withPage`; quad never saved; no mode picker; controls are flags only; draft "Resume" doesn't reopen |
| Review | Crop geometry (18 tests), recipe model and codec | Review screen unreachable; crop drawn over the render; no loupe, edges, snap, undo, thumbnails |
| Render | `RenderPipeline` with warp/filter/compose steps, `AutoEnhance` rules (tested) | Rotation not rendered; most filter settings ignored; `AutoEnhance` unused; approximate warp; OpenCV/ORT declared but unused; no pipeline worker |
| OCR | `ocr.json` codec, `PdfTextLayer`, `OcrJob`, registry | `engine/ocr/paddle` empty; `OcrJob` never created; nothing writes the search index |
| Search | FTS4 table, query builder, `SearchViewModel` (12 tests) | Index never written; `MatchInfo` decodes the wrong layout; rowids are Int hashes; no page-jump |
| Export | `HandwrittenPdfExporter` (8 tests), `SizeOptimizer` (24 tests), presets, ZIP/long image | Exports use originals; text layer hard-coded `null`; optimizer unused; non-ASCII → `?`; gray JPEGs as RGB; print broken; no default folder |
| Privacy | `EgressClient`, zero-egress tests, pack manager | Ledger in memory; consent not persisted; `pending-` checksums; no network |
| Data | Room 3 + bundled SQLite, `FileStore` atomic writes | No 1→2 migration; startup reconciliation deletes trashed documents' files; WorkManager not configured |
| Shell | Quiet glass design system, dock, Scan orb, gallery | Trash, Licenses, Diagnostics are placeholder screens; sample flag card; gallery shows one glass tier three times |

Stage A phases therefore **finish and connect** before they extend. Each task below says which it is.

---

## 3. Decisions this plan makes

| # | Decision | Where it is carried out |
|---|---|---|
| D1 | **JDK 24** for Gradle, compilation and tests; bytecode `JVM_17` | 1.1-01 |
| D2 | **Metro, timeboxed.** Try Metro 1.4.5 with AGP 9.4's built-in Kotlin for two days. If it works, replace `AppContainer` and `ShellContributions` with a Metro graph and `@ContributesIntoSet` contributions (ADR-0014 as written). If it doesn't, amend ADR-0008 to keep the hand-written root, and ADR-0014 to name `ShellContributions` as the single registration point with a Konsist rule that every contribution is listed. Either way there is one documented way to add a contribution | 1.1-19 |
| D3 | **Native code:** pinned git submodules under `third_party/<lib>`, CMake in the engine module that owns the library (`src/main/cpp`), NDK 28.2. `openscanner.native = source` is the default; `prebuilt` is accepted only for debug builds and release builds fail with it | 1.1-21 |
| D4 | **One ML runtime module**, `engine/ml/onnx`: ORT environment, session cache, thread policy, memory-trim release. Every model is listed in `docs/models.md` (source, license, training-data license, `foss` eligibility, SHA-256) and is verified against its SHA-256 when loaded | 1.3-05 |
| D5 | **One document pipeline**: WorkManager unique work per document runs `PipelineStep`s in order (render → thumbnail → orientation → OCR → index). The idempotency key is the recipe hash plus engine versions (ARD §9) | 1.5-03, extended in 1.6, 1.8 |
| D6 | **Database:** nothing has shipped, so schema v2 is the baseline (`fallbackToDestructiveMigrationFrom(1)` for development installs only). From then on, every schema change ships a `Migration` and a `MigrationTestHelper` test; the phase that merges first takes the next version number | 1.1-14 |
| D7 | **Real engines in tests:** model-based engines (detector, orientation, OCR) are also run on the host through ONNX Runtime's desktop Java package with the same `.onnx` files, which powers the eval lane. C/C++ libraries (OpenCV, MuPDF, zxing-cpp) are tested on the x86_64 emulator | 1.1-22, every engine phase |
| D8 | **Eval corpora live outside git** under `eval/` (ignored), fetched by `tools/eval/fetch`; the manifest (file list, hashes, license per item) is committed | 1.1-22 |
| D9 | **Searchable-PDF completion moves to 1.10.** A Unicode text layer needs the MuPDF writer's glyphless font, so FR-OCR-004 and FR-CNV-005 finish in 1.11; 1.8 produces the OCR data, text view, selection and TXT | 1.8, 1.11 |
| D10 | **No proprietary review or crash SDKs.** The single review prompt is our own card linking to the store; crash reports are local, opt-in and shared by the user | 1.25 |
| D11 | **The design is fixed.** The approved prototype artboards and the DesignSystem board are the reference; new screens follow the closest artboard (the fidelity table in §1). The prototype generator is re-run only if the owner changes the design | 1.2 and every UI phase |

---

## 4. Phase order and parallel work

| Phase | Needs | Can run alongside |
|---|---|---|
| 1.1 Foundations | — | — |
| 1.2 Quiet glass | 1.1 | 1.3 |
| 1.3 Detection | 1.1 | 1.2 |
| 1.4 Smart capture | 1.3 | 1.5 (after 1.3-04) |
| 1.5 Crop and review | 1.3 | 1.4 |
| 1.6 Enhance | 1.5 | 1.7, 1.8 |
| 1.7 Modes and barcodes | 1.4 | 1.6, 1.8 |
| 1.8 OCR | 1.5 (pipeline worker) | 1.6, 1.7 |
| 1.9 Language packs | 1.8 | 1.10 |
| 1.10 Search | 1.8 | 1.9 |
| 1.11 PDF and export | 1.6, 1.8 | 1.9, 1.10 |
| 1.12 Import | 1.11 | 1.13 |
| 1.13 Quick entry | 1.11 | 1.12 |
| 1.14 Cards and passports | 1.8, 1.7 | other Stage C phases |
| 1.15 Text grab and translate | 1.9 | ″ |
| 1.16 Stacks and duplex | 1.7 | ″ |
| 1.17 Book pro | 1.7, 1.6 | ″ |
| 1.18 Splitting and stitching | 1.5, 1.3 | ″ |
| 1.19 Clean-up | 1.17 (RecipeOp registry) | ″ |
| 1.20 Photos and ID photos | 1.6 | ″ |
| 1.21 Quality and proofreading | 1.8, 1.9 | ″ |
| 1.22 Tables | 1.8, 1.11 | ″ |
| 1.23 Evidence | 1.11 | ″ |
| 1.24 Lite tier | all of Stage C | — |
| 1.25 First run and support | 1.11 | Stage C |
| 1.26 Release | everything | — |

---

## 5. Stage A: Core scanner, for real

### Phase 1.1: Foundations on JDK 24 (L)
**Goal.** One JDK, every quality gate, real test lanes, a correct data layer and no placeholder code
([roadmap](../ROADMAP.md#phase-11-foundations-on-jdk-24-l)).

**PR 1: JDK 24 and build hygiene**
- [x] **1.1-01** Move every toolchain to JDK 24.
  - `build-logic/…/AndroidCommon.kt`: rename `ANDROID_JAVA_TOOLCHAIN` to `JDK_TOOLCHAIN = 24`.
  - `build-logic/build.gradle.kts`: toolchain 24, `jvmTarget` unchanged for build logic.
  - `openscanner.kotlin.jvm.gradle.kts`: add `jvmToolchain(24)`.
  - `openscanner.android.module.gradle.kts`: call `applyUnitTestLauncher()`.
  - Set Kotlin `jvmTarget = AndroidConfig.JVM_TARGET` explicitly for Android modules (it is unused today).
  - Remove the foojay plugin from `settings.gradle.kts` and `build-logic/settings.gradle.kts`, and the
    `jdk-toolchain` entry from `gradle/libs.versions.toml`.

  *Test:* host — `./gradlew check` on a machine with only JDK 24 installed.
- [x] **1.1-02** Make Robolectric run on JDK 24.
  - Upgrade `robolectric` to the newest release.
  - Add `--add-opens java.base/java.io=ALL-UNNAMED`, plus the other packages it reports, to `Test.jvmArgs` in
    `applyUnitTestLauncher()`.
  - Add a canary test in `core/testing`.
  - If it still fails, record why in ADR-0013's amendment, move framework tests to `androidTest`, and use
    Paparazzi for screenshots.

  *Test:* host — the canary passes.
- [x] **1.1-03** Build hygiene.
  - `app/build.gradle.kts`: delete the `TEMPORARY PROBE` block.
  - Add `app/proguard-rules.pro`: serialization of routes, and keep rules for JNI classes as they appear.
  - `AndroidCommon.kt`: deduplicate `applyCommonPolicy`, fix orphaned KDoc and the `Â§` mojibake.
  - Remove unused `AndroidConfig` helpers.
  - `gradle.properties`: delete the stale Metro comment.
  - Delete the duplicate zxing aliases.
- [x] **1.1-04** Make `core/testing` a real module: `TestDispatchers` moved out of the PDF tests, a temp `FileStore`
  rule, `FakeClock`, a Roborazzi theme rule over `ThemeRegistry × GlassTier × layout direction × font scale`. `app`
  depends on it only as `testImplementation`.

**PR 2: Gates**
- [x] **1.1-05** ktlint. Convention plugin `openscanner.quality` registers `ktlintCheck`/`ktlintFormat`
  (`ktlint-cli` 1.8.0 through `JavaExec`) on every module. Add `.editorconfig`, and format the repository once in its
  own commit.
- [x] **1.1-06** Konsist. New standalone module `tools/konsist` (added to the standalone list in
  `settings.gradle.kts`) with the ADR-0014 and ADR-0015 rules:
  - layering by module kind, read from `extra["openscanner.moduleTaxonomy"]`;
  - no `Color(`/hex literals or `FontFamily` outside `core:designsystem`;
  - no `java.net`/`HttpURLConnection` outside `core:security`;
  - no `android.*` in `engine:*:api`;
  - every `EntryInstaller` is registered.
- [x] **1.1-07** Module-graph check: a `checkModuleGraph` task in `build-logic` fails if an `impl` or plug-in module
  depends on another `impl` or plug-in, or an engine depends on `core:data`.
- [x] **1.1-08** Lint with no baseline.
  - Fix current errors: unused `shell_*` strings, and hard-coded text in `DesignGalleryScreen.kt`,
    `EnhancePanel.kt` and `ShellEntries.kt`.
  - `UnusedResources` and `HardcodedText` stay errors.
- [x] **1.1-09** Licenses and supply chain.
  - Apply `licensee` in `app` with an allowlist (OSI licenses; MPL-2.0 and Apache-2.0 for natives).
  - Add a `checkFossClasspath` task that fails if `fossReleaseRuntimeClasspath` contains `com.google.android.gms`,
    `com.google.mlkit` or `com.google.firebase`.
  - Commit `gradle/verification-metadata.xml` and `renovate.json`.
- [x] **1.1-10** SPDX. Add `// SPDX-License-Identifier: AGPL-3.0-or-later` to every source file (confirmed by the
  owner, 2026-10-07). An `spdxCheck` task in `openscanner.quality` keeps it.

**PR 3: Screenshot tests**
- [x] **1.1-11** Convention plugin `openscanner.screenshots` applies Roborazzi (or Paparazzi per 1.1-02). Tests are
  parameterized by the 1.1-04 rule. Roborazzi is applied by `openscanner.quality` instead, so `verifyRoborazzi`
  exists on every module and `verifyAll` cannot skip the lane by name.
  - Cover every existing screen: Library, Document, Review, Share, Search, Settings sections, Camera chrome (fake
    facade) and the design gallery. **All of them: 7 screens, 342 baselines.**
  - Fix `DesignGalleryScreen.kt`'s `GlassSection` so it passes `tierOverride`; today all three tiers look the same.

  *Test:* host — `verifyRoborazzi` runs in CI.
  - **Every baseline was an accessibility overlay until this task was revisited.** Robolectric does not render
    without `@GraphicsMode(GraphicsMode.Mode.NATIVE)`, so the lane compared debug drawings of the semantics tree
    — and passed, because overlays differ from overlays. All baselines re-recorded as real renders, the
    annotation is enforced by a Konsist rule, and the baselines are now declared inputs of the `Test` task so a
    cached run cannot skip the comparison. See STATE §2b item 20.

**PR 4: The local gate and the emulator lane**
- [x] **1.1-12** Local gate (CI comes later).
  - A root `verifyAll` task depends on `assembleFossDebug assemblePlayDebug assembleFossRelease
    assemblePlayRelease check verifyRoborazzi ktlintCheck checkModuleGraph checkFossClasspath spdxCheck`, plus the
    interop tasks once they exist.
  - `tools/emulator/` documents and scripts the API 26, 30 and 35 x86_64 AVDs for `connectedFossDebugAndroidTest`.
  - **Deferred by the owner:** the `.github/workflows/ci.yml` that runs the same tasks on a service, with APK
    artifacts and caches. It is written when the owner schedules CI (ROADMAP input 2).
- [x] **1.1-13** The first `androidTest` source sets: `core/database` (`MigrationTestHelper` harness) and `core/data`
  (`CapturePersistence`, trash). **Both source sets exist with 8 green tests on the emulator** — 5 in
  `core:database`, 3 in `core:data`. `MigrationTestHelper` is deferred: it needs `androidx.room3:room3-testing`,
  which nothing depends on yet, and there is no migration to exercise until a version 3 exists. `docs/database.md`
  §4 states the six-step process the phase that adds the first migration must follow.

**PR 5: Data correctness and placeholders**
- [x] **1.1-14** Set the database baseline (D6).
  - `OpenScannerDatabase.kt`: v2 is the baseline, `fallbackToDestructiveMigrationFrom(1)`, and a comment saying no
    install below v2 ever shipped.
  - Fix the KDoc that claims a 1→2 migration exists.
  - Write `docs/database.md` with the migration policy.
- [x] **1.1-15** Fix the reconciliation bug: `DocumentDao.allIds()` excludes trashed documents, so
  `CapturePersistence.reconcileAtStartup()` deletes trashed documents' files.
  - Add `allIdsIncludingTrashed()` and use it.

  *Test:* emulator — trashed document survives a restart and is restorable.
- [x] **1.1-16** Remove stand-ins and build what they stood for.
  - Delete `Flags.SAMPLE`, `SampleFlagCard` (`LibraryScreen.kt`), its strings, and the hard-coded `"ml_detection"`
    key in `AppContainer.kt` (use `Flags.ML_DETECTION.key`).
  - Build the **Trash screen** in `feature/library/impl`: trashed documents, days left, restore, delete forever with
    an undo window. This completes FR-LIB-006.
  - Build the **Licenses screen** from `licensee` output (NFR-LEGAL-001) in `feature/settings/impl`.
  - Remove `DiagnosticsRoute` until 1.25, and delete `PendingScreen`.
- [x] **1.1-17** WorkManager configuration.
  - `OpenScannerApplication` implements `Configuration.Provider`.
  - The manifest removes `WorkManagerInitializer`.
  - A `WorkerFactory` registry in `core/domain` replaces the static `TrashWorkerFactory` bridge.

  *Test:* emulator — trash purge runs from the registry.
- [x] **1.1-18** Move `EngineSessions` from `app/OpenScannerApplication.kt` to `core/common` as `EngineMemory`, so
  engine modules can register sessions that are released on `onTrimMemory`.

**PR 6: DI, tooling and docs**
- [x] **1.1-19** Metro, timeboxed (D2).
  - On success: add the `metro` runtime to the catalog, create the `AppGraph`, and move contributions out of
    `ShellContributions.kt`. Contributions are `EntryInstaller`, `SettingsSection`, `CaptureMode`, `Exporter`,
    `PipelineStep`, `DocumentDetector` and `TextRecognizer`.
  - On failure: ADR-0008 and ADR-0014 amendments, plus the Konsist "registered" rule.
  - **Success, all five steps.** The convention plugin, `AppGraph`, all eight installers via
    `@ContributesIntoSet`, `WorkerRegistry` through the graph, and the ViewModel migration — seven ViewModels
    from the graph, with `SearchViewModel` and `CameraViewModel` deliberately excluded because their
    dependencies are per-entry callbacks and a per-composition facade. `DocumentSession` was deleted, replaced
    by assisted injection. See STATE §2b item 9.
- [x] **1.1-20** Module generator: a Gradle task `./gradlew newModule -Pkind=feature|capture|engine -Pname=…` in
  `build-logic`, with templates (build file, `AndroidManifest.xml`, package, strings, a test). It works on Windows and
  Linux, so no shell scripts are needed. Fix the `scripts/new-module` reference in `settings.gradle.kts`.
- [x] **1.1-21** Native convention (D3).
  - `openscanner.android.native` sets `ndkVersion = "28.2.13676358"`, `externalNativeBuild { cmake }`, `abiFilters`
    (arm64-v8a, armeabi-v7a, x86_64) and `-DOS_NATIVE_SOURCE=ON`, and enforces the `openscanner.native` rule.
  - Proven with **libjpeg-turbo 3.2.0** (`third_party/libjpeg-turbo`) in a new `engine/imaging/codec` module that
    exposes `JpegCodec.encode/decode` (used by 1.6 and 1.11).

  *Test:* emulator — round-trip encode/decode.
- [x] **1.1-22** Eval harness (D7, D8).
  - Standalone module `tools/eval` (JVM) with:
    - a `Corpus` manifest loader;
    - a `Runner` interface;
    - JSON and Markdown reports in `build/eval/`;
    - `tools/eval/fetch` (a Gradle task) that pulls corpora into `eval/`.
  - Create `docs/models.md` (the model register) and `eval/README.md`.
- [x] **1.1-23** Docs.
  - PRD §13 release table updated to the roadmap's numbering.
  - ARD §17 says JDK 24.
  - The `jdk 17` text in `settings.gradle.kts` comments removed.
  - DEFERRALS updated.
- [x] **1.1-24** Acceptance tests for already-built P0s:
  - FR-LIB-005 rename and details sheet (`DocumentViewModel` host test);
  - FR-SEC-009: a MediaStore query on the emulator finds no scans;
  - FR-UX-005: every destructive action shows undo (host test over `DocumentActions`).

**Exit checklist**
- [ ] A fresh clone builds and checks green with only JDK 24 installed.
- [ ] `./gradlew verifyAll` and the local emulator lane pass; every check is a Gradle task CI can call later.
- [ ] `grep -rn "PendingScreen\|sample_placeholder\|TEMPORARY PROBE" --include=*.kt --include=*.kts` finds nothing.
- [ ] D2 resolved and recorded.

---

### Phase 1.2: Quiet glass, for real (L)
**Goal.** The app looks and moves like the approved prototype, and every later phase can be checked against it
([roadmap](../ROADMAP.md#phase-12-quiet-glass-for-real-l)).

**PR 1: Type, paper and tokens**
- [x] **1.2-01** Mona Sans. Bundle the variable font (OFL) in `core/designsystem/src/main/res/font/`.
  - `TypeTokens.fontFamily` uses it, replacing `FontFamily.Default`. Titles use the wide cut through
    `FontVariation` (`wdth` ≈ 120, weight 700, slight negative tracking); interface text uses normal width; numbers
    use tabular figures (`fontFeatureSettings = "tnum"`).
  - The OFL notice goes on the Licenses screen; the font's bytes are counted against the size budget.
- [x] **1.2-02** Paper textures. Pre-baked tileable WebP textures for dark (warm graphite) and light (warm
  off-white), drawn once on their own layer at the token alpha, never animated. `PaperTokens.textureAsset` is set
  (it is `null` today). The frosted tier keeps the texture; only glass changes per tier.
- [x] **1.2-03** Token audit against `DesignSystem.dc.html`: Saffron values (`#F2B13A` / `#955A09`), paper and ink,
  radii, spacing, and glass tint, rim and grain per tier. Fix every difference.
  - *Test:* host — text on glass ≥ 4.5:1 in every tier and theme (a contrast test over the token pairs).

**PR 2: Motion vocabulary**
- [x] **1.2-04** `core/designsystem: motion/` with the vocabulary from the DesignSystem board, each piece reading
  `OsTheme.motion` springs:
  - `riseIn(index)` (staggered entry), `pressScale`, `settle` (dock and Scan orb), `fanOnPress` (page stacks),
    `processingShimmer`, `developSweep` (Review), `RollingNumber` (size estimate), `highlighterSweep` (search hits),
    spring switch;
  - camera pieces: `DetectionLight` (edge search, then lock), the 3.2 s auto-capture ring (`CountdownRing`), the
    white capture flash, `flyToTray`.
  - **All eleven pieces exist** in `motion/Entry.kt`, `Content.kt`, `Camera.kt` and `Switch.kt`, each reading
    `OsTheme.motion` and gating on `animationsEnabled`. **Wiring them into the screens is 1.2-06 and 1.2-07**,
    which is where they get their call sites; building them was this task.
- [x] **1.2-05** Reduce motion and battery saver. Under either, every piece renders its resting end state with no
  animation (`MainActivity` already reads both; `motion.reduced()` must cover the new pieces).
  - *Test:* host — with reduce motion on, the first frame of each screen equals its resting screenshot.
  - **`MotionTokens.animationsEnabled`** is the flag, replacing a `scrimMillis > 0` proxy that would have read
    `false` for any theme that zeroed a duration for an unrelated reason. `ReduceMotionTest` (7 tests) measures
    real rendered pixels against a plain `Box` as the resting control, and covers the stagger arithmetic, which a
    screenshot cannot see at all.

**PR 3: Existing screens to their artboards**
- [x] **1.2-06** Library (`Main`):
  - search at the top;
  - the resume card in glass;
  - recent documents as page stacks with `fanOnPress`;
  - the dock with the Scan orb in its round cut-out;
  - Saffron used only on the orb;
  - `riseIn` on entry.
  - **Done**: the resume card is a `GlassSurface` (it was a flat `accentSoft` fill, which put one of the four
    floating surfaces on the paper *and* made a second Saffron thing on a screen allowed one); the rows carry
    `riseIn` by document position, not by the lazy list's visible index; the page stack's **real sheets** spread
    on press through the row's own `InteractionSource`; and the empty state's "Scan a document" is now
    `ButtonTone.INK`. **That last one is a visible design decision worth reviewing**: the board's rule is
    "Saffron used only on the orb", and the empty state's copy already points at the orb below, so the button
    was changed to ink rather than the rule being bent. Revert it by dropping the `tone` argument if the owner
    prefers a Saffron empty-state button.
  - `OsPrimaryButton` gained `ButtonTone` for this, and its press scale now reads `OsTheme.motion` — it was
    hard-coded, so the most noticeable motion on the library screen ignored reduce motion.

  Real thumbnails arrive in 1.5-04; until then the stacks show the page's original.
- [x] **1.2-07** Document, Share, Search and Settings to their artboards.
  - Document: the recognized-text panel and the Share / Edit / Copy text / Delete actions in the artboard's layout.
    The panel shows text from 1.8 onward.
  - **Settings** done: Scanning and Text recognition sections, each contributed by the module that owns the
    behaviour. **Search** done: `All · Titles · Text` filter chips, the board's `In titles`/`In text` grouping,
    and `ChipTone` because the board's selected filter is ink rather than Saffron. **Document** done: the board's
    metadata line (pages · size · saved · position, replacing a bare "Page 1 of 6") and the
    Share / Edit / Copy text / Delete bar. **Share** done: the board's `Size` row
    (`Original · Under 1 MB · Under 500 KB · Under 200 KB`) and the estimate card with its bar, using
    `ChipTone.INK` so the sheet's two chip rows do not both spend the accent.
  - **Deliberate omissions, each recorded in the code rather than left to look like an oversight**: the status
    chips (`Searchable text`, `English`) are not drawn, because `DocumentUiState` carries no recognition state
    until 1.8 and a chip claiming searchable text nothing has recognised is a worse lie than a missing chip; and
    `Copy text` is drawn **disabled** rather than hidden, so the layout does not gain a gap for 1.8 to
    rediscover.
  - Share: layout for format, presets and estimate, with `RollingNumber`. Its content arrives in 1.11.
  - Search: grouped results with `highlighterSweep`.
  - Settings: add **Scanning** (auto-capture, shutter sound, torch memory, continuation window, default mode and
    filter) and **Text recognition** (languages entry from 1.9, recognition on/off) sections. They are contributed by
    `feature/camera/impl` and a new settings section in `feature/document/impl`, each over its own DataStore.
    Camera and Review are brought to their artboards in 1.4-17 and 1.5-15, where their behaviour changes.
- [x] **1.2-08** Fidelity report.
  - `tools/design/render-artboards` renders the approved artboards to PNG through `generator/check.js` and a
    headless browser.
  - `./gradlew designFidelity` builds `build/design-fidelity/index.html`, which puts each Roborazzi screenshot next to
    its artboard (or the one named in the [fidelity table](#design-fidelity)), per theme and glass tier.
  - It is reviewed by eye, not pixel-diffed, because font rendering differs between Chrome and Android.
  - **Done**, on tools already present: the prototype's own `check.js` under Node, and Chrome's
    `--headless --screenshot`. **No dependency was added** — Puppeteer or Playwright would have meant a Node tree
    downloaded at build time, which is what the supply-chain gates exist to prevent. The task `onlyIf` skips with a
    message naming any missing tool, and is **not** part of `check`/`verifyAll` because it is a review artefact.
    **13 artboards beside 324 baselines.** It found a real mismatch on its first run: the board draws one
    `Scanning` card, and the new Settings section had invented two nested sub-headings. See STATE §2d.
- [x] **1.2-09** Design gallery.
  - **Done**: `GlassSection` already passed the tier itself rather than only its label (fixed in 1.1-11). New
    **`MotionSection`** with replay for `riseIn`, `settle`, the page-stack press fan, `processingShimmer` and
    `developSweep` — a gallery needs one because every other section shows a *state* and motion is the one part
    of the system whose whole subject is the transition, which a single frame cannot show. `field` and `card`
    were missing from the token list and are now drawn **composited over the background**, since both are
    low-alpha washes that show nothing as raw swatches.
  - The literals-to-strings item was already mostly true. The type-scale labels and colour token names stay
    hard-coded **on purpose**: they are the board's own identifiers, and the gallery's documented job is to be
    compared side by side with that board, so translating `displayLarge` would defeat it.
  - Fix `GlassSection` so it passes `tierOverride`.
  - Add the motion pieces with replay buttons.
  - Move every hard-coded literal to strings.

**Tests:**
- host: screenshot tests for each screen × theme × tier × RTL × 200 % font; reduce-motion resting frames; the
  contrast test;
- emulator: `riseIn` and shared motion don't drop frames on API 26 (macrobenchmark smoke).

**Exit checklist**
- [ ] Mona Sans and the paper textures ship.
- [ ] Every DesignSystem motion exists and respects reduce motion and battery saver.
- [ ] The owner signs off the fidelity report for Library, Document, Share, Search and Settings in both themes.

---

### Phase 1.3: Page detection on a real model (L)
**Goal.** Detection runs live in the camera on a learned model with tracking, and the detected quad becomes the
page's crop ([roadmap](../ROADMAP.md#phase-13-page-detection-on-a-real-model-l)).

**PR 1: Connect the live analysis path** (connects what exists)
- [ ] **1.3-01** `ImageProxy` → `LumaImage` converter.
  - `feature/camera/impl: analysis/LumaFrames.kt`: copy the Y plane honouring `rowStride`, reuse buffers, and carry
    `rotationDegrees`.

  *Test:* host — synthetic planes with padded strides.
- [ ] **1.3-02** Wire the analyzer.
  - `CameraScreen.kt` calls `facade.setAnalyzer`.
  - `CameraViewModel.onAnalysisFrame` drops `runBlocking` for a single-thread analysis dispatcher with conflation
    (latest frame wins).

  *Test:* host — `CameraViewModel` with a fake `CameraFacade` delivering frames.
- [ ] **1.3-03** Quad overlay: `feature/camera/impl: QuadOverlay.kt` maps analysis-frame coordinates to the preview
  through the shared `ViewPort`, with corner smoothing (EMA). *Test:* host — screenshot test of the mapped overlay.
- [ ] **1.3-04** Save the quad.
  - `core/data: CapturePersistence.persistPage(…, quad: Quad?, detectionSource)` writes it into the page `Recipe`.
  - The analysis-frame quad is mapped onto the still with the use-case-group crop rect.

  *Test:* emulator — a captured page's recipe holds the detected quad.

**PR 2: Native runtimes from source**
- [ ] **1.3-05** `engine/ml/onnx` (D4).
  - ONNX Runtime 1.30.0 as `third_party/onnxruntime`, built by `tools/native/build-ort` as a minimal build with the
    reduced operator set from the shipped models (`--include_ops_by_config`), XNNPACK EP, and no telemetry.
  - Exposes `OrtRuntime` (environment, `sessionFor(model)`, a thread policy from `DeviceTier`, release on
    `EngineMemory` trim).
  - Remove `libs.onnxruntime.android` from `engine/imaging/native` and `engine/ocr/paddle`.
- [ ] **1.3-06** OpenCV 4.14.0 slim as `third_party/opencv`.
  - Modules: `core`, `imgproc`, `video` (for LK), `photo`, `features2d` and `calib3d` (for 1.18).
  - KleidiCV HAL; no Java bindings.
  - Built by CMake in `engine/imaging/native/src/main/cpp` with the JNI bridge `ImagingNative.kt`.
  - Remove `libs.opencv`.

  *Test:* emulator — JNI smoke test.

**PR 3: The model**
- [ ] **1.3-07** Spike S4.
  - Compare the DocQuadNet baseline against an LC050-class model at 192 and 256 px, with 2 vs 4 threads and CPU vs
    XNNPACK.
  - Check licenses first and add them to `docs/models.md`.
  - Results go in ARD §22 and an ADR-0009 amendment.
- [ ] **1.3-08** `engine/imaging/ml` (new engine module): `MlDocumentDetector : DocumentDetector` with
  `source = ML`.
  - Preprocessing: letterbox, normalize.
  - Postprocessing: heatmap or corner regression → normalized `Quad` plus confidence.
  - The model lives in `assets/models/detector/` and is SHA-256-checked when loaded.
- [ ] **1.3-09** Tracking.
  - `engine/imaging/api: FrameTracker` interface: `track(frame) → Detection?`, `reset()`.
  - `engine/imaging/native: LkQuadTracker` uses `calcOpticalFlowPyrLK` on corner neighbourhoods.
  - `DetectorRegistry` gains a detect-every-N, track-in-between loop at 10–15 Hz detection.
- [ ] **1.3-10** Mode hints. `DetectionHints(aspectPrior, toleratesGlare)` built from `CaptureMode` (whose
  `preferredAspectRatio` and `toleratesGlare` are unread today) and passed to `detect()`.
- [ ] **1.3-11** ML becomes the default.
  - `AppContainer.detectorRegistry` prefers ML; the classic detector is kept for tier and failure degradation, with
    the reason logged.
  - Delete `Flags.ML_DETECTION`.

**PR 4: Eval**
- [ ] **1.3-12** `tools/eval: DetectionRunner` measures, on the host through ORT desktop (D7):
  - detection rate;
  - corner error (px at 1000-px long edge), per mode and per hard case.

  The classic detector is measured too. The 95 % gate runs in CI when the corpus is present.
- [ ] **1.3-13** Fine-tune track: if the gate misses, fine-tune on the in-house set (scripts in `tools/train/detector`,
  outputs recorded in `docs/models.md`).

**Tests:**
- host: `ClassicDocumentDetectorTest` (kept), `MlDocumentDetectorTest` on fixture frames with the real model,
  `LumaFramesTest`, `CameraViewModelTest`;
- emulator: the detector runs on x86_64; the overlay appears on the scene camera; fallback on a corrupt model file.

**Device sign-off:** overlay ≥ 24 fps; detection ≥ 10 Hz after 10 minutes (S4).

**Exit checklist**
- [ ] Eval ≥ 95 % detection.
- [ ] Quad saved on every captured page.
- [ ] No unused native dependency left in any build file.

---

### Phase 1.4: Smart capture, finished (XL)
**Goal.** The capture session is correct, auto-capture and guidance run live, every camera control works, and
TalkBack users can scan unaided ([roadmap](../ROADMAP.md#phase-14-smart-capture-finished-xl)).

**PR 1: Session correctness** (fixes)
- [ ] **1.4-01** Finish goes through `CameraAction.Finish`, so `mode.onSessionFinished` and
  `persistence.finishSession` always run (`CameraScreen.kt` today calls `onFinished` directly). *Test:* host —
  ViewModel finish → document is no longer a draft.
- [ ] **1.4-02** Add the page to the session **before** `mode.onCaptured`, so `CaptureContext.lastPageId()` is the new
  page. *Test:* host — a Book-mode capture with a fake `CaptureContext`.
- [ ] **1.4-03** Real resume and scan continuation.
  - `core/navigation: Routes.kt`: `CameraRoute(documentId: String? = null, modeId: String? = null)` replaces the data
    object; `CameraLauncherImpl` honours both.
  - `CapturePersistence.resumeSession(documentId)` rebuilds the `CaptureSession` from page rows.
  - `LibraryViewModel.ResumeDraft` opens the camera instead of promoting the draft.
  - Continuation prompt "Add pages to ‹last›?" within a window stored in a `camera` DataStore (FR-CAP-010).
- [ ] **1.4-04** Remove the dead `pages` StateFlow and the unused `CameraFacadeFactory` (or use it in tests).

**PR 2: Guidance and auto-capture, live**
- [ ] **1.4-05** Connect `GuidanceEngine` to the analysis loop from 1.3-02.
  - Hint chip with localized strings.
  - `CountdownRing` (exists in `ScanOrb.kt`, unused) before an auto-capture, plus a capture flash.
  - Auto-capture toggle (calls the unused `setAutoCapture`), persisted.
  - Delete `Flags.AUTO_CAPTURE`.
- [ ] **1.4-06** `GuidanceEngine` upgrades:
  - steadiness from tracked-corner jitter (1.3-09) instead of pixel difference only;
  - centring in the ready check;
  - a cooldown plus move-away requirement after a fire;
  - a per-mode `Config` supplied by `CaptureMode`.

  *Test:* host — new cases in `GuidanceEngineTest`.
- [ ] **1.4-07** Quality gate (FR-CAP-008).
  - Post-capture blur, glare and cut-off check on the saved page.
  - A non-blocking "Retake?" chip on the tray thumbnail.
  - Dismissal saved per page in a new `PageEntity.qualityFlags` (migration).
- [ ] **1.4-08** Tuning harness: `tools/eval: AutoCaptureRunner` replays recorded frame sequences (corpus "capture
  sessions") through `DetectorRegistry` + `GuidanceEngine` on the host. It reports the auto-capture rate (≥ 90 %) and
  false triggers (< 5 %).

**PR 3: Camera controls**
- [ ] **1.4-09** Lens choice.
  - `facade/LensSelector.kt` uses Camera2 interop (`LENS_INFO_MINIMUM_FOCUS_DISTANCE`, physical camera ids) to pick
    the back camera with the best close focus.
  - Manual lens switch control and pinch zoom (`setZoom` exists).
- [ ] **1.4-10** Focus and exposure.
  - Tap-to-focus and exposure via `FocusMeteringAction`; long-press locks AF/AE.
  - Refocus before `takePicture` when the last focus is stale.
- [ ] **1.4-11** Torch button (persisted per setting).
  - Level indicator: a rotation-vector sensor drives `LevelNeedle` (in the design system, unused).
  - Grid kept.
- [ ] **1.4-12** Shutter sound and haptics.
  - Shutter sound plays through `MediaActionSound`, and is forced on where `MediaActionSound.mustPlayShutterSound()`
    (API 33+) or the region rule says so.
  - `core/designsystem: OsHaptics` implements the haptic spec (capture, snap, drop, success, error).
- [ ] **1.4-13** Warm start (spike S12).
  - Request `ProcessCameraProvider.getInstance` when Home becomes visible.
  - Measure orb → first frame.
  - Read `isZslSupported` (hard-coded false today).
  - Decide between `CameraXViewfinder` and `PreviewView` and record it in ADR-0012.

**PR 4: Accessibility and batch**
- [ ] **1.4-14** TalkBack.
  - Throttled live-region announcements: hint changes, "page found" / "page lost", "Page N captured".
  - A custom accessibility action "Capture" on the viewfinder.
  - Content descriptions audited.

  *Test:* emulator — ATF checks and announcement assertions.
- [ ] **1.4-15** Batch tray.
  - Real thumbnails from the capture JPEG (downsampled into `FileStore` thumb), keyed `LazyRow`, bounded bitmap cache.
  - Full-resolution bytes are written immediately and never held in memory (S15, capture half).
- [ ] **1.4-16** Real retake. `CaptureContext.replacePage(pageId)` re-captures in place; `RetakePage` no longer just
  deletes.
- [ ] **1.4-17** Camera to its artboard (`Camera`, always dark).
  - The detection edge is the screen's one accent: `DetectionLight` searches, then locks.
  - Auto-capture shows the 3.2 s ring, a white flash and `flyToTray`.
  - The mode switch, glass controls and page tray follow the artboard's layout.
  - Fidelity check (§1).

**Tests:**
- host: `CameraViewModelTest` (state machine, resume, finish, retake);
- emulator:
  - CameraX smoke on the scene camera;
  - 30 captured pages survive a process kill and resume (`am kill` from the instrumentation, then a relaunch);
  - TalkBack assertions.

**Device sign-off:**
- warm orb → preview < 700 ms; shutter → cropped preview < 400 ms;
- A4 at 15 cm sharp with no manual action;
- a 10-minute session uses ≤ 5 % battery;
- a blind tester completes a 3-page scan.

**Exit checklist**
- [ ] DEFERRALS §8 camera and draft rows cleared.
- [ ] Auto-capture targets met in the replay eval.
- [ ] No control in the camera is state-only.

---

### Phase 1.5: Crop and review, complete (L)
**Goal.** The review screen can be reached, is correct, has every editing aid, and every page operation can be
undone ([roadmap](../ROADMAP.md#phase-15-crop-and-review-complete-l)).

**PR 1: Reachability, correctness and the pipeline**
- [ ] **1.5-01** Navigation into review.
  - Camera Finish → `EditorRoute(documentId, firstPageId)`.
  - A page in the document grid → its review.
  - Retake from review → `CameraRoute(documentId)` in replace mode.
- [ ] **1.5-02** The crop surface always shows the **original**.
  - `CropEditorSurface.kt` draws `page.originalPath`, decoded with `inSampleSize` to screen size (no more
    full-resolution decode), with the quad in original coordinates.
  - The render is shown in a separate "result" view.
- [ ] **1.5-03** Document pipeline (D5).
  - `core/domain: pipeline/DocumentPipeline.kt` plus `PipelineWorker` (unique work per document) runs render →
    thumbnail.
  - It calls the existing but unused `repository.setRender/setThumbnail` and updates `ProcessingState`.
  - The render cache key includes engine versions (`renderingEngines()` is dead today), and `PageRenderer` reads
    preview cache hits.
- [ ] **1.5-04** Real thumbnails in the document grid, library cards and camera tray (Coil keyed by `renderRevision`).

**PR 2: Editing aids**
- [ ] **1.5-05** Edge handles: `CropHandle.TOP/RIGHT/BOTTOM/LEFT` plus `CropEditor.moveEdge` that keeps the quad
  convex. *Test:* host — `CropEditorTest`.
- [ ] **1.5-06** Snap and Auto.
  - When review opens, the still-image detector runs on the original and keeps the candidate quad and edge map.
  - Corners snap within 12 dp.
  - Toolbar: **Auto** (detected), **Full**, **Reset** (the quad at capture).
- [ ] **1.5-07** Magnifier loupe.
  - `feature/editor/impl: CropLoupe.kt` decodes the region around the touch with `BitmapRegionDecoder` at ≥ 2.5× and
    places it opposite the dragged corner.

  *Test:* host — screenshot test.
- [ ] **1.5-08** Aspect estimation and paper size.
  - `engine/imaging/api: PerspectiveGeometry.estimateAspect(quad)` replaces the internal `approximateAspectRatio`;
    `WarpStep` sizes output from it.
  - `core/model: PaperPreset.Custom(widthMm, heightMm)`, with a codec test.
  - Paper-size sheet in review.
- [ ] **1.5-09** True perspective warp: `ImageOps.warp` uses OpenCV `warpPerspective` (`INTER_AREA` down,
  `INTER_CUBIC` up) through `ImagingNative`, replacing `Matrix.setPolyToPoly`. *Test:* emulator — a 45° tilted
  synthetic page comes out rectangular.
- [ ] **1.5-10** Rotation that renders.
  - `RotateStep` plus `ImageOps.rotate` apply `Recipe.rotation` (ignored today).
  - Our own `core/designsystem` vector icon `ic_rotate_right`, replacing the borrowed refresh glyph.
- [ ] **1.5-11** Page strip in review: thumbnails, current page, drag to reorder.

**PR 3: Page operations and undo**
- [ ] **1.5-12** Undo for every page operation.
  - `DocumentActions` returns an `UndoToken` (snapshot-based) for rotate, reset, move, duplicate, crop commit and
    delete.
  - The review delete keeps its files until undo expires.
  - `UndoHost` shows the snackbar (FR-UX-005).
- [ ] **1.5-13** Document screen.
  - Drag-reorder grid, and insert from the camera at a position.
  - Retake, and multi-select operations.
  - A page scrubber with "go to page N" (`GoToPage` exists and is never emitted), verified on 300 pages.
- [ ] **1.5-14** Motion.
  - `SharedTransitionLayout` takes a thumbnail → review → document.
  - Predictive back: `enableOnBackInvokedCallback` in the manifest, plus Navigation 3 predictive pop.
  - Snap haptics from `OsHaptics`.
- [ ] **1.5-15** Review to its artboards (`Review` / `ReviewLight`): crop, filters and rotate on one surface with the
  page strip, `developSweep` when a render lands, and Save as the screen's one accent. Fidelity check (§1).

**Tests:**
- host: `CropEditorTest` (edges), `ReviewViewModelTest`, `DocumentActionsTest`, loupe and review screenshots;
- emulator:
  - pipeline writes render and thumbnail;
  - undo restores every operation;
  - first macrobenchmark journey (new `benchmarks` module): crop drag frame timing.

**Exit checklist**
- [ ] Review is reachable from camera and document.
- [ ] Crop over the original.
- [ ] Rotation visible in renders.
- [ ] Every page operation undoable.

---

### Phase 1.6: Enhance, complete (L)
**Goal.** Every filter and adjustment does what it says, preview matches export, orientation comes from a model,
and exports use the edited pages ([roadmap](../ROADMAP.md#phase-16-enhance-complete-l)).

**PR 1: Real filters** (fixes)
- [x] **1.6-01** Native filter ops in `engine/imaging/native/src/main/cpp/filters/`:
  - adjustments: white balance (paper-white estimate), shadow removal (background estimation by a large-kernel close
    and blur, then divide), paper whitening, detail (unsharp);
  - binarization: Sauvola/Wolf adaptive (our own code), with true 1-bit output;
  - filters: lighten, eco, whiteboard, receipt, id_card, magic color.

  `ImageOps.applyFilter` goes through JNI. `AndroidImageOps` keeps only what isn't image processing.
- [ ] **1.6-02** Golden images. A corpus of 30 fixture pages × every filter; the expected outputs are committed under
  `engine/imaging/native/src/androidTest/assets/golden/`. *Test:* emulator — SSIM ≥ 0.995 against golden.
- [x] **1.6-03** Auto for real.
  - `FilterStep` runs `AutoEnhance.statsOf` (luma stats from native) when the filter is `auto`, resolves filter and
    adjustments, and records the choice in render metadata so the UI shows "Auto (B&W)".
  - Pages with a little colour stay colour (`isColourful`).
- [x] **1.6-04** Apply to all or to selected pages (FR-EDT-006): `ReviewAction.ApplyToAll(scope)` →
  `DocumentActions.applyEnhance(pages, filter, adjust)`, with undo.
- [x] **1.6-05** Engine versions: bump `EngineVersions.FILTERS` to `filters-1`, so existing renders invalidate through
  the 1.5-03 key.

**PR 2: Preview path** (spike S7)
- [x] **1.6-06** AGSL preview shaders in `feature/editor/impl/src/main/res/raw/*.agsl` (`RuntimeShader`, API 33+), one
  per filter, using the same parameters as the native ops.
  - Below API 33, `PageRenderer.render(preview = true)` at 0.4×, cached.
  - Swatches in `EnhancePanel.kt` become real downscaled thumbnails, replacing the `Tone` colours.
  - Hard-coded labels move to strings.
- [ ] **1.6-07** Parity harness.
  - Preview vs export for every filter on the corpus, using SSIM and ΔE.
  - *Test:* emulator — API 33 and API 30 images.
  - Record the decision, then delete `Flags.AGSL_FILTER_PREVIEW`.
- [ ] **1.6-08** Slider pipeline: throttle to frame rate and preview from a cached warped base (no re-warp per
  frame).

**PR 3: Orientation and deskew**
- [x] **1.6-09** Orientation model on `engine/ml/onnx` (candidate: PaddleOCR document-orientation classifier; license
  in `docs/models.md`).
  - `OrientationStep` in the document pipeline sets `Recipe.rotation` only while `rotationSource = AUTO`; a user
    rotation sets `USER` (codec field plus test).
  - `EngineVersions.ORIENTATION` is used.
- [x] **1.6-10** Deskew: small-angle (≤ ±10°) estimate from text-line projection profiles, folded into the warp.
- [ ] **1.6-11** Eval:
  - `OrientationRunner` on the host, through ORT desktop: ≥ 98 %.
  - `AutoFilterRunner`: agreement with expert labels ≥ 90 %. Labels live in the corpus manifest.

**PR 4: Learned enhancement decision**
- [ ] **1.6-12** Spike: an openly licensed illumination or shadow-removal model against the classic chain, on the
  shadowed-page set (owner MOS + SSIM against flatbed references).
  - If it wins, add `LearnedEnhanceStep` behind Auto.
  - If not, record the result, remove the stale `ml_enhance` mentions from KDoc and docs, and leave FR-EDT-013 to
    1.18.

**PR 5: Exports use edited pages** (fix)
- [x] **1.6-13** `core/domain: export/RenderedPageSource.kt` replaces `OriginalPageSource`
  (`PAGES_FROM_RENDERER = true`, then remove the constant).
  - The export cache key adds per-page `contentHash` (original SHA-256 + recipe hash) and engine versions.
  - *Test:* emulator — an edit changes the exported bytes, and an unchanged document hits the cache.
- [x] **1.6-14** FR-EDT-007: render, discard the renderer, render again → identical bytes. *Test:* emulator.

**Device sign-off:** filter switch < 100 ms on API 33+ and on an API 30–32 path; sliders ≥ 30 fps.

**Exit checklist**
- [ ] Every `Adjustments` field and every filter has a golden test.
- [ ] Exports reflect edits.
- [ ] Orientation ≥ 98 %.
- [ ] Learned-enhance decision recorded.

**Status, recorded 2026-10-08 (what was built, what was not).**
- **Done and verified:** 01 (native filters in `engine/imaging/filters`, 14 emulator tests), 03 (Auto resolves per page and
  the choice is stored beside the render as `autoFilterId`; the "Auto (X)" label in the UI is **not** drawn yet),
  04, 05 (`filters-1`, `rotate-2`), 06 (swatches are real thumbnails and the labels are strings; **the AGSL shaders were
  not built**), 09 (`doc_orientation_v1`, `OrientationStage`; a user rotation sets `RotationSource.USER`), 10 (projection-profile
  deskew, `DeskewTest`), 13 (`RenderedPageSource`, content-keyed cache), 14 (`FilterDeviceTest.a_render_is_a_pure_function_of_its_inputs`, emulator).
- **Decision (1.6-07):** no AGSL preview. The preview and the export call the same native code on the same pixels, so
  they cannot disagree, which is what the parity harness was meant to prove; a second implementation in AGSL would
  reintroduce the possibility. `Flags.AGSL_FILTER_PREVIEW` is deleted.
- **Not done:** 02 (the 30-page golden corpus with SSIM >= 0.995 - replaced by property tests on a synthetic page that
  assert what each filter must do, in `FilterDeviceTest`); 08 (slider throttling); 11 (`OrientationRunner` >= 98 % and
  `AutoFilterRunner` >= 90 % on a real corpus - the orientation model measured 61 of 64 (95 %) on *rendered* test pages and has
  never seen a photograph); 12 (the learned-enhancement spike, so 1.19-04 stands). Device sign-off (filter switch under
  100 ms, sliders at 30 fps) has not been done.

---

### Phase 1.7: Capture modes and barcodes (L)
**Goal.** Every v1.0 mode can be chosen and meets its criterion; barcodes decode live
([roadmap](../ROADMAP.md#phase-17-capture-modes-and-barcodes-l)).

**PR 1: Choosing a mode**
- [x] **1.7-01** Mode picker.
  - A horizontal swipe carousel above the shutter (≤ 1 swipe); `CameraRoute(modeId)` honoured.
  - Fix the `"id_card"` vs `SourceMode.ID_CARD("idcard")` mismatch with one id and a test.
  - Home quick actions per mode in the library (FR-LIB-001).
- [x] **1.7-02** Mode tests: a `FakeCaptureContext` in `core/testing`, plus host tests for every `capture/*` module
  (none exist today).

**PR 2: ID card**
- [x] **1.7-03** Front and back as one item.
  - `pagesPerItem = 2` drives a "Flip the card" prompt, with an ISO ID-1 aspect prior.
  - `onSessionFinished` composes both sides onto `compositionPaper` (A4/Letter) at true size through `ComposeStep`
    with millimetre placement and exact page points.
  - *Test:* host — the PDF page box gives 85.6 × 54 mm ± 1 mm at 100 %.

**PR 3: Book**
- [ ] **1.7-04** Gutter detection.
  - `capture/book: GutterFinder` (vertical shading valley + edge evidence) replaces the fixed `GUTTER_FRACTION`
    midline.
  - A draggable split line in review.
  - Page counter "pp. 34–35" from a start page.
  - *Test:* host — LTR and RTL ordering tests.

**PR 4: Whiteboard and receipt**
- [ ] **1.7-05** Whiteboard: detection profile with specular-edge suppression and relaxed edge coverage; keystone;
  whiteboard filter tuned on the eval set.
- [ ] **1.7-06** Receipt: tall aspect prior (up to 1:6), end-to-end detection of long receipts, tuned filter, *receipt*
  type stored.

**PR 5: Barcodes**
- [x] **1.7-07** zxing-cpp 3.1.1 as `third_party/zxing-cpp`.
  - New modules `engine/barcode/api` (`BarcodeDecoder`, `BarcodeValue`, `Symbology`) and `engine/barcode/zxing` (JNI,
    decodes `LumaImage`).
  - The seam moves out of `capture/barcode`.
- [x] **1.7-08** Live barcode mode.
  - It runs as an analyzer, with no photo and no auto-capture.
  - Overlay box, then a result sheet with parsed actions: URL (open after confirm), Wi-Fi (suggest network or copy
    password), vCard (contacts insert intent), text (copy/share), email, phone, geo, calendar.
  - Payment URIs are shown, never acted on.
  - Delete the "no decoder" path.
- [x] **1.7-09** History: Room table `barcode_scan` (migration), a history screen, clear history.

**Tests:**
- host: every mode with `FakeCaptureContext`; book ordering; ID-1 geometry; URI parsers;
- emulator: a zxing-cpp symbology corpus (QR, DataMatrix, PDF417, EAN-13, UPC-A, Code128); the mode-switch UI test;
- eval: per-mode detection sets.

**Device sign-off:** ID card printed at 100 % measures 85.6 × 54 mm ± 1 mm.

**Exit checklist**
- [ ] Every mode can be chosen.
- [ ] Every mode has tests.
- [ ] Barcodes decode offline.
- [x] No `BarcodeDecoder?` null path left.

**Status, recorded 2026-10-08.**
- **Done and verified:** 01 (the mode row of the Camera artboard; `idcard` is the one id a route, a session and the
  registry share, `CaptureModesTest`), 02 (`FakeCaptureContext`, host tests for all six `capture/*` modules), 03 (front and
  back composed by `SheetComposer` at 85.6 x 54 mm on A4 or Letter, measured on the emulator by `SheetDeviceTest`; the PDF
  page is the sheet's paper, `PdfPageSizeTest`), 04 (`GutterFinder`, LTR and RTL ordering - the tests found that the RTL
  order had been reversed by an extra reorder, fixed), 07 (zxing-cpp 3.1.1 vendored, `engine/barcode/api` and `zxing`;
  39 of 39 pictures of 13 codes read on the emulator, the corpus encoded by a different implementation), 08 (live reading,
  result sheet, actions, payments shown and never acted on, links shown before opening), 09 (`barcode_scan`, schema 5,
  migration test on the device, history screen with delete and clear).
- **Partly:** 05 and 06 carry the aspect and glare priors the detector takes; no eval set exists to tune them on.
- **Not done:** see docs/DEFERRALS.md section 8 for each item - library quick actions, the draggable split line, small-code
  reading, device sign-offs.

---

### Phase 1.8: On-device OCR (L)
**Goal.** Every page gets real text in the background, and the text can be selected, copied, viewed, edited and
exported as TXT ([roadmap](../ROADMAP.md#phase-18-on-device-ocr-l)). The searchable PDF completes in 1.11 (D9).

**PR 1: Engine**
- [x] **1.8-01** Spike S3 (Latin).
  - `tools/eval: OcrRunner` compares PP-OCRv5 mobile, PP-OCRv6 tiny/small and Tesseract 5.5 fast (reference only) on
    CER, word-box IoU, seconds per page and peak RSS.
  - Choose the default and record it in ARD §22 and `docs/models.md`.
- [x] **1.8-02** `engine/ocr/paddle` sources (empty today). `PaddleRecognizer : TextRecognizer` on `OrtRuntime`:
  - DB detection postprocessing: threshold, contours, unclip, minimum-area rectangle → page-fraction quads, via
    `ImagingNative`;
  - text-line 0/180 classifier;
  - SVTR/CRNN recognition with CTC greedy decoding plus a dictionary asset;
  - width-bucketed batching and a thread count from S3.
- [x] **1.8-03** Reading order: `engine/ocr/api: ReadingOrder` (XY-cut) assigns `lineIndex`/`blockIndex`. *Test:*
  host — multi-column fixtures.
- [x] **1.8-04** Latin models bundled in `engine/ocr/paddle/src/main/assets/models/ocr/latin/` and SHA-256-checked
  when loaded; licenses shown in About.

**PR 2: Pipeline** (connects what exists)
- [x] **1.8-05** Wiring.
  - `AppContainer` (or the Metro graph) creates `RecognizerRegistry`, `OcrJob` and the first `OcrSaver`.
  - The `OcrSaver` lives in `core/data: ocr/OcrStore.kt`: it writes `ocr.json` and upserts `OcrResultEntity`.
  - An `OcrStep` runs after render in the document pipeline.
  - `recognizeAll` continues past a failed page and marks it FAILED instead of stopping.
- [x] **1.8-06** Status (FR-LIB-008): `ProcessingState` is set by the pipeline (nothing sets it today); badges in the
  library and document views with **Retry**.
- [x] **1.8-07** "Text recognition unavailable" remains only for a script with no installed pack.
- [x] **1.8-08** Index hook: `core/data: search/SearchIndexer` is called by `OcrStore` and on rename. It writes FTS4
  for now and moves to FTS5 in 1.9. Nothing writes the index today.

**PR 3: Text features**
- [x] **1.8-09** Page viewer: `feature/document/impl: PageViewerScreen` is a zoomable pager over renders. It is
  reused by 1.10 page-jump and 1.21 proofreading.
- [x] **1.8-10** Selection (FR-OCR-005): `TextSelectionOverlay` — long press selects a word, then the line, then the
  block (from `OcrWord.bounds`, `OcrLine.bounds`, `blockIndex`), with handles, copy, and **Copy all**.
- [x] **1.8-11** View and edit (FR-OCR-006): `PageTextSheet` shows the reading-order text. Saving calls
  `OcrJob.markEdited`, then `SearchIndexer` synchronously. *Test:* emulator — an edited word is searchable within 2 s.
- [x] **1.8-12** TXT export (FR-CNV-004):
  - register `TextExporter` with `textOf = OcrJob::textOf`;
  - fix the TXT label in `ShareScreen.kt` (today it maps to the PDF string);
  - add TXT to `FormatRow`.
- [x] **1.8-13** Fix `PdfTextLayer.overlapOf`: it compares a height with itself, so it is always 1. Replace it with a
  true IoU against the source word box. *Test:* host.
- [x] **1.8-14** Memory (S15, OCR half): worker concurrency from `DeviceTier`, session residency, release through
  `EngineMemory`.

**Tests:**
- host: `PaddleRecognizerTest` with real weights on fixture lines through ORT desktop; `OcrJobTest`; `ReadingOrderTest`;
  `PdfTextLayerTest` (fixed);
- emulator: OCR job end to end with badges; selection; edit-to-search;
- eval: Latin CER ≤ 2 %.

**Device sign-off:** ≤ 1.5 s/page (or re-set from S3 and written into the PRD); peak PSS < 300 MB during 100 pages on
a 3 GB device.

**Exit checklist**
- [ ] Every new page gets OCR with no user action.
- [ ] The index is written.
- [ ] TXT export works.
- [x] `engine/ocr/paddle` has real code and tests.

**Status, recorded 2026-10-09.**
- **Done and verified:** 02 (the engine, host tests through ORT desktop and a device test on the Android runtime), 03
  (XY-cut reading order, including the receipt rule that keeps a label with its figure), 04 (the models are bundled and
  hash-checked), 05 (the pipeline reads each page after its render and thumbnail and carries on past a failed page; the
  `OcrStore` writes the row and the index), 06 (the library badge has a Retry on a failed run), 08 (the index is written on
  every save, retitled on rename, and cleared on delete; `OcrToSearchDeviceTest` on the emulator), 09 (the page viewer:
  a zoomable pager over the renders), 10 (long press selects a word, then line, block, page; Copy, Select all, Copy all),
  11 (page text editor; a corrected word is findable in under 2 s on the emulator), 12 (TXT export, and the format row now
  labels it), 13 (`PdfTextLayer.overlapOf` is a true IoU, and the padding was lowered to 8 % because the old 15 % could
  not reach 0.8 once measured honestly).
- **Not done:** 01 (the S3 bake-off: PP-OCRv6 and Tesseract were not compared; PP-OCRv5 mobile was chosen on its own
  measurements), the text-line 0/180 classifier, selection *handles* (the selection widens by long press and is copied from
  a bar), and 14 (worker concurrency by device tier, and session residency beyond what `OrtRuntime` already releases under
  memory pressure). The device sign-offs (1.5 s/page, PSS under 300 MB for 100 pages on a 3 GB phone) are open.

---

### Phase 1.9: Language packs and the network (M)
**Goal.** The first network permission, with the egress log persisted and a zero-egress test. Packs download,
resume, verify and sideload. Recognition picks languages from the phone and suggests better packs
([roadmap](../ROADMAP.md#phase-19-language-packs-and-the-network-m)).

**PR 1: Network base**
- [x] **1.9-01** `INTERNET` in `app/src/main/AndroidManifest.xml`.
  - `EgressClient.request` performs real HTTPS (`HttpsURLConnection`, TLS only, no downgrade redirects) and records
    bytes sent and received (always 0 today).
  - Update `ZeroEgressTest`'s permission assertion (today: exactly CAMERA).
- [x] **1.9-02** Persist the ledger and consent.
  - A Room table `egress_entry` (migration) replaces `InMemoryEgressAuditLog`.
  - A `privacy` DataStore holds consent (in-memory today).
  - The consent switch in `PrivacySection` is enabled.
- [ ] **1.9-03** Zero-egress test on the emulator: a fresh install plus every core flow, measured by `TrafficStats` for
  the app's UID → 0 bytes. A ledger completeness test checks that each `EgressClient` call is recorded. Konsist (from
  1.1-06) forbids network APIs elsewhere.

**PR 2: Packs**
- [x] **1.9-04** Catalogue v2 in `core/security: LanguagePack.kt`:
  - per-file entries (det, rec, dictionary) with upstream URLs, mirror list, real SHA-256 and size, and license;
  - delete `PLACEHOLDER_PREFIX`, its acceptance branch and its test;
  - drop the custom container format;
  - delete `DEFAULT_BASE_URL`.
- [x] **1.9-05** `PackDownloadWorker` (WorkManager):
  - streaming download with `Range` resume, a Wi-Fi-only option and progress notifications;
  - checksum verification per file;
  - staging-directory install with rename;
  - replaces the whole-file `fetch(): ByteArray`.
- [x] **1.9-06** Sideload: pick a folder or ZIP through SAF, verify against the catalogue, install. *Test:* emulator in
  airplane mode.
- [x] **1.9-07** Settings › Languages: the catalogue with sizes and states, install and remove, and a size prompt
  above `SMALL_PACK_BYTES`.
- [x] **1.9-08** Language choice (FR-OCR-002).
  - Phone locales → recognition tags (`LanguagePackRegistry.defaultFor`).
  - A low-confidence suggestion chip on the document (`meanConfidence` below threshold) offers the pack the script
    classifier names.

**PR 3: Scripts**
- [x] **1.9-09** S3 for Cyrillic, Greek, Arabic, Devanagari, Chinese, Japanese and Korean.
  - `PaddleRecognizer` selects its model set by script.
  - Arabic lines use RTL order.
- [ ] **1.9-10** Script detection (FR-OCR-021): `engine/ocr/script` classifier on detected lines. Use an openly
  licensed model, or a small in-house CNN trained on synthetic renders (`tools/train/script`). Target ≥ 95 %.

**Tests:**
- host: the catalogue has no placeholder; `PackDownloadWorker` resume logic on a local HTTP server;
- emulator: zero egress, ledger completeness, sideload offline;
- eval: CER ≤ 5 % per script; script detection ≥ 95 %.

**Status, recorded 2026-10-09.**

Built: `INTERNET` with consent-gated `EgressClient` (TLS only, byte metering, refusals recorded); the ledger in Room
(`egress_entry`, schema 6) and consent in a `privacy` DataStore; the verified catalogue (pinned commits, SHA-256, no
placeholder); `PackInstaller` (Range resume, staging directory, atomic rename), `PackDownloadWorker`
(Wi-Fi-only by default); sideload by hash; the Languages section; `PaddleRecognizer` choosing recognisers from the
installed packs; locale to pack defaults. Not built, and recorded in DEFERRALS section 8: 1.9-03 (the `TrafficStats`
emulator run), 1.9-10 (the script classifier and the suggestion chip), the per-script CER eval, a download
notification, and a folder-tree sideload.

**Exit checklist**
- [ ] No `pending-` checksum anywhere.
- [ ] Every request appears in the persisted ledger.
- [ ] Zero-egress test green.

---

### Phase 1.10: Search on FTS5 (M)
**Goal.** Fast search across the whole library with diacritics, substrings and CJK, landing on the matched page
([roadmap](../ROADMAP.md#phase-110-search-on-fts5-m)).

- [x] **1.10-01** Schema migration.
  - New entity `page_text(page_id TEXT PRIMARY KEY, document_id, title, text, updated_at)`.
  - The migration creates FTS5 `page_text_fts` (`tokenize='unicode61 remove_diacritics 2'`) and `page_text_tri`
    (`tokenize='trigram'`) as external-content tables with sync triggers.
  - The same SQL runs in `RoomDatabase.Callback.onCreate`.
  - Drop `ocr_fts` and `OcrFtsEntity` (which use Int-hash rowids).
- [x] **1.10-02** S5 check on the emulator: `sqlite_version()` and `compile_options` of `sqlite-bundled` 2.7.1 include
  FTS5 and trigram; the result is recorded.
- [x] **1.10-03** Queries in `SearchDao` with `@SkipQueryVerification`:
  - word search with `bm25()` (title weight 4), plus `snippet()` and `highlight()`;
  - prefix search;
  - trigram substring search for ≥ 3 characters;
  - a bounded scan for 1–2 character CJK queries, time-boxed and measured.
  - Recency comes from `updated_at`.
- [x] **1.10-04** Delete `MatchInfo.kt` (which decodes the wrong layout), `SearchSource.SUBSTRING` and
  `SUBSTRING_SCAN_LIMIT`. Rewrite `SearchProvider` and `FtsQuery` for FTS5 syntax.
- [x] **1.10-05** Reindex worker: build `page_text` from every `ocr.json` and title; resumable.
- [x] **1.10-06** Page-jump.
  - `SearchAction.Open(documentId, pageId, query)` → `DocumentRoute(documentId, pageId, query)`.
  - `PageViewerScreen` (1.8-09) opens at the page and highlights the matching word boxes from `ocr.json`.
- [x] **1.10-07** Performance: a 10,000-page synthetic library generator (androidTest utility), query < 150 ms as an
  emulator guide, index size recorded in ARD §7.6.

**Tests:**
- emulator: FTS5 suite (word, prefix, substring, diacritics, CJK); `MigrationTestHelper` from the previous version
  with data; page-jump UI test;
- host: `SearchViewModelTest` updated; `FtsQueryTest`.

**Device sign-off:** 10 k-page query < 150 ms.

**Status, recorded 2026-10-09.**

Built: schema 7 (`page_text` plus the FTS5 word and trigram indexes and their triggers, by `AutoMigration` with a spec and
by `onCreate`); `SearchDao` rewritten with the ranking query done in two stages; `SearchProvider` (words, substrings,
and a scan for one- and two-character queries); `SearchReindexer` and its worker, which runs at start-up when pages have
text but no row; results open the page viewer on the matched page with the matching words marked. Measured on the
emulator: 46 ms for a word query over 10,000 pages (docs/database.md section 6). Not done, in DEFERRALS section 8: a
page-jump UI test, zooming to the first match, and the real-phone sign-off.

**Exit checklist**
- [x] No FTS4 left.
- [x] No scan bound (one- and two-character queries only).
- [x] Results open on the right page.

---

### Phase 1.11: PDF engine and export, complete (XL)
**Goal.** MuPDF writes every PDF: Unicode text layer, true grayscale, G4 bilevel pages, deterministic bytes. Exports
honour size caps, presets, saving and printing ([roadmap](../ROADMAP.md#phase-111-pdf-engine-and-export-complete-xl)).

**PR 1: MuPDF from source** (spike S1)
- [x] **1.11-01** `third_party/mupdf` at 1.28.5 with its third-party submodules.
  - CMake in `engine/pdf/mupdf/src/main/cpp`: the fitz core, the PDF writer, the image loaders (JPEG, PNG, TIFF), the
    CCITT fax encoder, zlib; `TOFU` and `TOFU_CJK`; no JavaScript.
  - The parser and renderer are included too, because 1.12 needs them.
  - S1 decision: our own JNI over the C API vs the `fitz` bindings (expected: our own, a small surface).
- [x] **1.11-02** `engine/pdf/api` changes.
  - `PdfPageImage` becomes sealed: `Jpeg(bytes, components)` or `Bilevel(bits, w, h)`.
  - A streaming `PdfExporter.write(destination, title, pages: Sequence<…>, textLayers)`.
- [x] **1.11-03** `MuPdfExporter`:
  - JPEG passthrough with `DeviceGray` or `DeviceRGB` from the JPEG's SOF component count;
  - CCITT G4 for `Bilevel` pages;
  - text layer in render mode 3 with an embedded glyphless font (Type0, Identity-H, full-Unicode ToUnicode);
  - deterministic output: no dates, `/ID` derived from the content hash;
  - page-by-page streaming to a temp file, fsync, rename.
- [x] **1.11-04** Port the 8 tests in `HandwrittenPdfExporterTest.kt` to `MuPdfExporterTest` (emulator), and add
  Unicode text, grayscale and G4 cases. Then delete `HandwrittenPdfExporter.kt` and
  `PdfEngineVersion.HANDWRITTEN`, and rewire `AppContainer`.

**PR 2: Export correctness** (connects what exists)
- [x] **1.11-05** Searchable PDF (FR-OCR-004, FR-CNV-005).
  - `PdfDocumentExporter` passes real text layers (`PdfTextLayer.of` from `ocr.json`) instead of the hard-coded
    `null`, and the "Searchable text" switch works.
  - *Test:* interop — word-box IoU ≥ 0.8 measured from pdf.js text positions.
- [x] **1.11-06** The spec is applied: `RenderedPageSource` re-encodes to `quality` and `maxLongEdgePx` through
  `JpegCodec` (1.1-21); `oneBit` → native Sauvola (1.6-01) → `Bilevel`.
- [ ] **1.11-07** "Fit under X" (FR-PDF-005).
  - When `maxBytes` is set, `ExportDocument` calls `SizeOptimizer.fit` (unused today).
  - `ClosestAttempt` explains the best achievable size.
  - Auto-split uses `FilenameTemplate.partName`.
  - *Test:* eval — S11 estimator within ± 15 % on the corpus; a 2-page certificate legible at 200 KB.
- [x] **1.11-08** Safe saving (FR-PDF-008): `JpegExporter` writes its directory atomically.
  - *Test:* emulator — a fault-injecting `FileStore` kills the write midway; no partial file, and the temp file is
    swept.

**PR 3: Share sheet**
- [ ] **1.11-09** Presets.
  - `core/presets` (empty today) gets `PresetRepository` over the unused `ExportPresetDao` plus the built-ins.
  - A preset row in `ShareScreen.kt` with predicted size (`SizeOptimizer.estimateBytes`).
  - Save a preset per portal.
  - Quality slider, page-size picker, TXT format; strings fixed.
- [ ] **1.11-10** Save (FR-SND-002).
  - A default folder via `OpenDocumentTree` plus `takePersistableUriPermission`, stored in a `sendto` DataStore.
  - JPG saves every page into the folder (today only the first).
  - The filename template is a setting.
- [x] **1.11-11** Print (FR-SND-004): a `PdfPrintAdapter : PrintDocumentAdapter` streams the PDF with page ranges. It
  replaces the `WebView` path, which cannot render PDFs, and the static `retainedPrintView`.
- [x] **1.11-12** Long image: stream-stitch row bands so documents with more than 25 pages work within memory, or show
  a clear limit message.

**PR 4: Verification**
- [x] **1.11-13** Interop lane.
  - An `androidTest` writes the export corpus.
  - CI pulls the files, and `tools/interop/` runs `qpdf --check`, `pdfjs-check.mjs` (text extraction and positions)
    and `mutool clean -s` / `mutool draw` round-trips.
- [ ] **1.11-14** Tap count: a UIAutomator test on the scene camera checks capture → share in ≤ 3 taps (FR-UX-003).

**Status, recorded 2026-10-09.**

Built and tested: MuPDF from source (PR 1, above); the recorded OCR text becomes the invisible text layer, with the switch
(1.11-05); the spec is applied to the render - re-encode to a quality and a long edge, or a bilevel Sauvola page written as
Group 4 (1.11-06); "Fit under X" runs the optimizer through the export pipeline and marks a result that missed the cap
(1.11-07, in part); a JPG folder is written whole or not at all, with stale temporaries swept (1.11-08); a preset row with
the person's own presets (1.11-09, in part); saving into a folder chosen once, every page of a JPG export (1.11-10, in part);
printing through a streaming `PdfPrintAdapter` (1.11-11); the long image refuses by name when it cannot be built
(1.11-12); an interop lane that reads the written files with pdf.js - sizes, text in five scripts, word boxes at IoU >= 0.8
(1.11-13). Not done, in DEFERRALS section 8: auto-split by `partName`, the size-estimator evaluation, the per-preset predicted
size, the quality slider and page-size picker, a filename-template control, stitching in bands, qpdf and mutool in the
interop lane (not installed here), the tap-count test (1.11-14), and the device sign-offs.

**Device sign-off:** 20-page searchable export < 3 s with renders cached. The owner opens the corpus in Acrobat.

**Exit checklist**
- [x] One PDF engine.
- [x] Unicode text layer verified by pdf.js.
- [x] Fit-under-X honours caps (a cap nothing can meet is reported as missed, not hidden).
- [x] Print and save work (unit-tested; not yet run through a real print service).

---

## 6. Stage B: Scan from anywhere

### Phase 1.12: Import and share target (M)
- [x] **1.12-01** `ImportRoute` plus entry points:
  - Home **Import** quick action (FR-LIB-001);
  - Document › Insert from file (FR-EDT-008).
- [x] **1.12-02** Pickers: `PickMultipleVisualMedia` and `OpenMultipleDocuments` (`image/*`, `application/pdf`,
  `image/tiff`). No storage permission is needed.
- [x] **1.12-03** `engine/imaging/codec: ImageImporter`:
  - JPEG, PNG, WebP and BMP through `ImageDecoder` (API 28+) or `BitmapFactory` (26–27);
  - HEIC/HEIF (28+), AVIF (31+), and GIF (first frame);
  - multi-page TIFF through MuPDF's image loader (1.11-01), one page each;
  - EXIF orientation applied.

  Results are normalized to a JPEG original through `JpegCodec` and written with `FileStore.writeAtomically`.
- [x] **1.12-04** PDF **edit as scan**: MuPDF renders each page at 300 dpi (capped by `DeviceTier`) into scan pages.
  Embedded text is ignored and OCR runs. The `SourceMode.IMPORT` value is added, with a migration.
- [x] **1.12-05** Share target: a translucent `ImportActivity` with `SEND` / `SEND_MULTIPLE` filters (`image/*`,
  `application/pdf`) → `ImportRoute`. `VIEW` for PDFs waits for the viewer (Phase 3.1).
- [x] **1.12-06** `ImportWorker`: imports run in WorkManager with progress, and then the document pipeline (detect on
  still → enhance → OCR).

**Tests:**
- emulator: one decoder corpus file per format; a 50-file import while the library stays interactive; share from the
  Files app;
- host: importer format detection.

**Status, recorded 2026-10-09.**

Built and tested: the Import screen (photographs through the photo picker, files through the document picker, no storage
permission), reached from an Import chip on the library and from Insert from file on a document; `AndroidImageImporter`
(JPEG kept byte for byte when it fits, PNG, WebP, BMP, GIF first frame, HEIC and AVIF through the platform decoder,
transparency laid on white, orientation applied); `MuPdfRasterizer` (PDF and multi-page TIFF, 300 dpi capped by device
tier); `ImportJob` (pictures become one document, each PDF or TIFF its own, or everything is appended to a target document;
pictures are cropped to the page the detector finds; one bad file does not stop the others); `ImportWorker` with progress;
`ImportActivity` as the share target. The device corpus has one file per format, written by Pillow, and every page is the
same composition so a pass means right way up. An application-level test imports the corpus through the real container,
imports fifty files while the library's own queries run on the main thread (the slowest answered inside the guide), and
shares a picture to the app through its `SEND` intent. Not done, in DEFERRALS section 8.

### Phase 1.13: Quick entry and scan-for-result (M)
- [x] **1.13-01** Static `shortcuts.xml` per mode, plus a dynamic "Continue ‹last document›" shortcut.
  - The optional launcher alias `ScanLauncherAlias` is toggled through `setComponentEnabledSetting` from Settings.
- [x] **1.13-02** Glance widgets (`androidx.glance`, Apache-2.0): quick scan by mode, and recent documents with
  thumbnails.
- [x] **1.13-03** `ScanTileService`: Quick Settings tile → camera (`startActivityAndCollapse(PendingIntent)` on API
  34+).
- [x] **1.13-04** Volume-key shutter: `MainActivity.onKeyDown` forwards to the camera through a `KeyEventDispatcher`
  composition local, only while the camera is shown.
- [x] **1.13-05** `ScanForResultActivity`:
  - Filters:
    - `app.openscanner.action.SCAN`
    - `ACTION_IMAGE_CAPTURE` (honours `EXTRA_OUTPUT`)
    - `GET_CONTENT` / `OPEN_DOCUMENT` with `CATEGORY_OPENABLE` for `image/*` and `application/pdf`
  - Return sheet with the "Fit under X" preset and predicted size.
  - The result is a FileProvider URI with a read grant, or is written to `EXTRA_OUTPUT`.
  - Optionally keep a copy in the library.
- [x] **1.13-06** `docs/integrations/scan-intent.md` (extras, MIME types, size cap, examples), plus `ScanContract`
  (`ActivityResultContract`) in `feature/camera/api`.
- [x] **1.13-07** Spike S10.
  - A test caller app `tools/scan-caller` exercises every intent on the emulator.
  - Manual checks in emulator Chrome (`<input type=file>`) and ODK Collect, written into the PR.

**Status, recorded 2026-10-09.**

Built and tested: static shortcuts per mode (a separate file per build type, because a shortcut cannot name its own package
through a string resource), a dynamic "Continue" shortcut for the last document, the optional launcher icon (activity alias,
toggled from the Scanning card in Settings), the Quick Settings tile, the volume-key shutter (only while the camera is
shown), two Glance widgets (quick scan by mode, recent documents with thumbnails), `ScanForResultActivity` answering
`app.openscanner.action.SCAN`, `ACTION_IMAGE_CAPTURE` and the two pickers, the return sheet (what is sent, to which app,
nothing leaves before Send), `EXTRA_OUTPUT`, a size cap through the export fitter, keep-a-copy, `ScanContract`, and
`docs/integrations/scan-intent.md`. `tools/scan-caller` is a dependency-free caller app; `exercise.py` installs it beside the
debug app and sends all nine requests - on the emulator every request reached the scan activity, backing out returned
`RESULT_CANCELED`, and the text-file picker request was not answered. Eighteen instrumented tests in `app` cover the entry
points and the three ways of answering. A real bug found by them: `FilenameTemplate` used a bare `}` in a regex that
Android's ICU engine rejects (host JVM accepts it); fixed and covered by a device test. Not done, in DEFERRALS section 8.

**Device sign-off:** widget or tile → preview < 700 ms warm.

---

## 7. Stage C: Capture pro

Every new mode is a `capture/<mode>` module created with `newModule` (1.1-20), with host tests using
`FakeCaptureContext` and an eval set. New `DocumentType` and `SourceMode` values ship with their migration.

### Phase 1.14: Business cards and passports (M)
- [x] **1.14-01** `capture/businesscard`: aspect prior 85 × 55 mm; *business card* type.
- [x] **1.14-02** `core/domain: extract/ContactExtractor`: phones, emails, URLs and addresses by pattern; name and
  title from word-box height and position.
  - A confirmation sheet, then an `ACTION_INSERT` contacts intent (no contacts permission).
  - The phone-number library choice is made against the size budget.
- [x] **1.14-03** `capture/passport` (ICAO 9303).
  - MRZ band detection: two or three lines with high `<` density.
  - Recognition is constrained to `A–Z0–9<`, with a dedicated OCR-B model if the constrained decode misses.
  - TD1, TD2 and TD3 parsing with check digits.
  - Invalid digits are flagged.
  - Fields are stored as document metadata JSON (moved to custom fields in M6).
- [x] **1.14-04** Tests:
  - host: ICAO 9303 parser on the specification's examples, plus contact parsing;
  - eval: card and MRZ sets.

**Status, recorded 2026-10-09.**

Built and tested: two capture modules (`capture/businesscard`, 85 x 55 mm prior with a spread that takes the American and
Japanese cards; `capture/passport`, the 125 x 88 mm data page, glare not tolerated because it falls across the zone), both
colour-keeping and both on their own page shape. `SourceMode` gains `businesscard` and `passport`, `DocumentType` gains
`passport` (text columns, no migration of those). `ContactExtractor` finds phones (with the label printed beside them),
e-mail, web addresses and the street address by pattern, and the name, title and company from word-box height and position.
`MrzParser` reads TD1, TD2 and TD3 with every check digit; `MrzFinder` finds the zone among OCR lines and reads each
position as the class of character it can hold. The fields are stored as a JSON row per document (`document_fields`, schema 8,
deleted with its document) by `DocumentFieldsStage` at the end of the pipeline. The document's Details sheet gains a row that
opens a contact sheet (editable, then `ACTION_INSERT` to the Contacts app, no permission) or a passport sheet (each field
flagged when its check digit failed, the value shown as read). Tests: the ICAO 9303 specimens for all three layouts, a wrong
digit flagged on exactly the fields it guards, OCR-style noise (O/0, B/8, guillemets, a run of K for filler, a lost last
character), contact patterns including a date that is not a number, the intent's extras, the stage, the view model, the
migration, and on the emulator a drawn business card and a drawn passport page through the real pipeline and the real
recogniser (`CardAndPassportEvalTest`): the card's name, title, company, numbers, e-mail, web address and address were all
right; the passport's four per-field check digits matched, the recogniser having dropped the zone's last character, so the
composite digit is flagged. Not done, in DEFERRALS section 8.

### Phase 1.15: Text grab and live translate (L)
- [x] **1.15-01** `CaptureMode.createsDocument` is added to `feature/camera/api`. `capture/textgrab` runs OCR
  detection at low Hz and recognition on stable lines. Tap to select; copy or share in ≤ 2 s. No document is created.
- [ ] **1.15-02** `engine/translate/api` and `engine/translate/bergamot`: bergamot-translator from source
  (`third_party/bergamot-translator`, MPL-2.0) through JNI. Model licenses go in `docs/models.md`.
- [ ] **1.15-03** Generalize packs. `LanguagePack` becomes `ModelPack(kind = OCR | TRANSLATION, …)`, which introduces
  the `ModelPack` extension point (ADR-0014). Translation pairs use the 1.9 downloader, sideload and ledger.
- [ ] **1.15-04** Side-by-side translation of a saved document's OCR text (a document action).
- [ ] **1.15-05** AR overlay: translated lines are re-drawn in place over the camera, with background colour sampled
  around the line. Positions follow the 1.3 tracker.

**Tests:**
- emulator: translation with a real model offline; overlay screenshot;
- device: copy ≤ 2 s; overlay frame rate.

**Status, recorded 2026-10-09. Partly done: 1.15-01 only.**

Built and tested: `CaptureMode.createsDocument`, a `TextGrabber` contract in `feature/camera/api`, the `capture/textgrab` mode
(no document, no auto-capture), the camera's Text grab path (a still is taken, read by the app's own recogniser after
being turned upright and cut to 1600 px, and the lines are offered on a sheet to select, copy or share; nothing is written
to the library), `RecognizerTextGrabber`, and tests (the mode, the view model: no page made, lines shown, unavailable and
failed states, dismissal, other modes unaffected; and on the emulator a sideways EXIF-turned still read upright through the
real recogniser with no document created). **Not done: 1.15-02 (bergamot-translator through JNI), 1.15-03 (the `ModelPack`
generalisation for translation pairs), 1.15-04 (side-by-side translation of a saved document) and 1.15-05 (the AR overlay).**
All four need the translation engine, which was not built (DEFERRALS section 8); building the pack generalisation, the
document action or the overlay without it would produce screens with nothing behind them, so none was started.

### Phase 1.16: Stacks and duplex (L)
- [x] **1.16-01** Continuous mode: a `ContinuousPolicy` in `GuidanceEngine` (scene change, then stability), best frame
  by sharpness within the window, and duplicate skip by perceptual hash against the last N pages.
- [x] **1.16-02** Duplex helper: fronts pass, a flip prompt, then a backs pass → reverse interleave. Blank backs are
  dropped by ink fraction (`AutoEnhance.Stats`), with undo.
- [x] **1.16-03** Separator sheets.
  - QR separators with an `OS:SEP` payload.
  - A PATCH-T detector written by us (zxing-cpp has no patch codes).
  - ASN QR labels set `DocumentEntity.asn` (migration).
  - A `{barcode}` token in `FilenameTemplate`.
- [x] **1.16-04** `CapturePersistence.finishSessionSplit` turns one session into N documents at separators.

**Tests:**
- host: interleave and split logic;
- eval: 10 double-sided sheets → 20 ordered pages; 3 separators → 4 documents; replayed sheet-swap sequences.

**Status, recorded 2026-10-09.** How it works for a person is in [../integrations/separator-sheets.md](../integrations/separator-sheets.md).

Built and tested: `PerceptualHash` and `DuplicateGuard` (a 64-bit difference hash, the last five pages), `ContinuousPolicy`
(waits for the top of the sharpness climb, with a ceiling); `Duplex` (interleave with the backs reversed or in order, mismatched
passes, blank-back detection from `AutoEnhance.Stats`, drop and restore); `SeparatorReader` (`OS:SEP`, `ASN<digits>`, any other
code), `PatchT` (our own three-bar pattern, tolerant of noise and a soft photograph), `SessionSplit` (cuts a run of pages into
groups, a label on a separator going to the document after it); `QrEncoder` (byte mode, versions 1 to 4, levels M and Q,
because the vendored zxing-cpp has its writers left out) and `SeparatorSheet` (the picture of the printed page); schema 9
(`document.asn`, `document.barcode`); `DocumentRepository.movePages` (files, paths, recognised-text record and search row move
with the page) and `setLabels`; `CapturePersistence.finishSessionSplit`; `{barcode}` and `{asn}` in `FilenameTemplate`; in the
camera, a Continuous chip and a Two sides chip with Now the backs, the prompts, the split and the merge on Done with an Undo for
the blank backs, and in Settings > Scanning the three switches and the separator sheet (an A4 PDF through the share sheet); the
serial number and barcode in a document's details. Tests: host (the interleave, 10 double-sided sheets to 20 ordered pages, 3
separators to 4 documents, the patch under noise, the encoder against ISO's worked Reed-Solomon example and its format bits,
the view model end to end with pictures standing for the camera), a cross-check of every symbol the encoder makes with the
published zxing-cpp wheel (`tools/separators/check_qr.py`), and on the emulator the encoder's symbols read by the app's own
reader, a heavily compressed separator sheet read as a separator with its number, and a session cut into documents through the
real Room database with its files and search rows. Not done, in DEFERRALS section 8.

### Phase 1.17: Book pro (L)
- [x] **1.17-01** RecipeOp registry (first real consumer of `RecipeOp`):
  - `core/domain: ops/RecipeOpStep` dispatch by `op` id;
  - typed parameter schemas;
  - op engine versions in the render key;
  - a `RecipeCodec` fix so non-string parameters don't drop the whole recipe.

  *Test:* host — codec and dispatch.
- [x] **1.17-02** Page-turn auto-capture: a motion burst, then stability, triggers capture. An interval timer is the
  fallback.
- [x] **1.17-03** `DewarpOp`.
  - A spike picks an openly licensed dewarp model on ORT, whose grid output goes through OpenCV `remap`.
  - Fallback: a text-line cylinder model.
  - Manual top and bottom curve handles in review.
- [x] **1.17-04** `FingerRemovalOp`: skin segmentation in page margins, then inpainting (OpenCV `photo`). Available in
  every mode.

**Tests:**
- eval: 100-page book with < 2 % missed or double pages; baseline straightness; finger removal without text loss;
- device: hands-free session on a real book.

**Status, recorded 2026-10-09.** Done with the classical fallback the plan names second; the learned dewarper is not.

Built and tested: the recipe operation registry (`OpSchema` with typed, clamped parameters, `RecipeOpHandler`, `OpRegistry`,
`RecipeOpStep` between the warp and the rotation; an unknown or newer operation is skipped and stays in the recipe, a failing one
is skipped, no operation means no decode; each handler's engine version is part of the render key, so improving one re-renders
only the pages that use it) and the `RecipeCodec` fix (a parameter written as a number or a flag is read as the text it spells,
and a recipe that still will not decode keeps its crop, turn and filter, with the operations set aside); `PixelImage` and
`PixelCodec` (libjpeg-turbo through `NativePixelCodec`); `DewarpOp` (two bowed curves, found by tracking the text lines across
the page and fitting a parabola to the first and last full-width line, or set by hand through `top`, `bottom` and `apex`; a
straight page or one it cannot read is returned as it was); `FingerRemovalOp` (skin in YCbCr, regions that lie mostly in the
margin band, painted over by push-pull interpolation; only those pixels change); `PageTurnPolicy` (a burst of movement, then
stillness, with a timer as the fallback) behind a Hands-free chip in the book modes, with the duplicate guard so the timer
cannot take a page twice; both operations on by default for book pages (`CaptureContext.setRecipeOps`) and two switches in the
review screen's panel, "Straighten lines" and "Remove fingers", with an undo. Tests: host (schemas, dispatch, the render key,
the codec; a page of text lines bowed by a known curve found and straightened to under 30% of its waviness, the other way
round, by hand, a straight page and a blank page left alone; a thumb in the margin gone and the text exactly as it was, a
picture in the middle kept; the policy; a scripted hundred-page book taken once per page with none missed or doubled) and on
the emulator the whole thing through the real renderer and codec (a bowed page of the system's font: waviness 3.7 to 1.2 px in
1.2 s at 1100 x 1500; a thumb painted out of the margin with the text untouched; an operation this build lacks still renders).
The device test found a real race, now fixed with a test: two renders of one page wrote the same scratch file
(`FileStore.writeAtomically`). Not done, in DEFERRALS section 8.

### Phase 1.18: Splitting, joining and stitching (M)
- [x] **1.18-01** `DocumentDetector.detectAll(): List<Detection>` (multi-instance model output, plus classic
  components). The camera shows every quad; one capture produces N documents.
- [x] **1.18-02** Long-document stitching.
  - Segments are registered with ORB features and a vertical-constrained homography (OpenCV `features2d`/`calib3d`).
  - Seams are blended.
  - Duplicated lines are removed using OCR overlap.
  - The result is one tall original.
- [x] **1.18-03** Page moves (FR-EDT-019): `DocumentRepository.movePages`, `splitDocument` and `mergeDocuments`, with
  file relocation, re-indexing and undo, plus a document-picker sheet.

**Tests:**
- emulator: move, split and merge with undo;
- eval: ≥ 4 receipts separated; seamless stitch.

**Status, recorded 2026-10-09.** Done with a classical detector for several pages and a translation-only stitcher; neither
uses a learned or feature-based method, which the plan names.

Built and tested: `DocumentDetector.detectAll` (the classic detector returns every convincing outline in the frame, best
first, with overlapping ones dropped and a smaller minimum area; the registry takes the answer of whichever detector finds the
most); a **Several** chip in the camera that outlines every page it sees, keeps all of them from one press of the shutter (each
cut from the same still by its own outline) and, on Done, makes each page of the session a document of its own;
`LongStitcher` (the pieces are brought to one width, the overlap and the sideways drift of each join are found by comparing the
two strips - coarse on a small copy, then the best few measured again at full size - and a join is refused unless its match is
nearly exact and clearly better than every other, so a till roll that repeats its own lines is never guessed at; exposure
differences are corrected and the seam is blended); `PageMoves` (move pages to another document, split off a new one, merge a
document into another and trash the emptied one, stitch two or more pages into one tall page in the first one's place; every
one returns an undo that puts every page back in its own document at its own place, removes a document made for the purpose
and restores a merged one) over `DocumentRepository.movePages` (written in 1.16); in the document screen a Move chip and a
Stitch chip in the selection bar, a picker sheet (New document, or any other document), "Merge into another document" in the
details sheet, and an Undo message for each. Tests: the detector on four receipts on a table (each found where it is), one page,
none, and the registry; the stitcher on a roll cut into four overlapping pieces, with sideways drift, exposure changes and noise,
at different widths, unrelated pieces, identical lines and one piece; page moves, split, merge, stitch and every undo against the
fake store; the view model for each; and on the emulator a drawn till roll in four pieces through the app's own import,
render, stitch and recogniser: the joined page is the roll's height to the pixel and all 35 lines are read once, none lost and
none repeated. Not done, in DEFERRALS section 8.

### Phase 1.19: Clean-up tools (L)
- [x] **1.19-01** Classic ops:
  - `FadedRestoreOp`
  - `ColorDropoutOp`
  - `GridRemovalOp` (morphological line removal that keeps strokes)
  - `NormalizePageOp` (page size and margins)
  - `InpaintOp` (mask strokes stored as vector paths)
- [x] **1.19-02** "Clean up" tool panel in review, with a brush and mask editor.
- [ ] **1.19-03** Learned ops on ORT, each after its own spike and license check:
  - `CreaseRemovalOp`
  - `HandwritingRemovalOp`
  - `SuperResolutionOp` (low light and low resolution)
  - `MoireRemovalOp`

  An op ships only if it passes its eval. If it doesn't, it is not exposed, and the requirement is marked at risk in
  the roadmap with the evidence (rule 2.1.4).
- [ ] **1.19-04** Learned enhancement, if 1.6-12 deferred it.

**Tests:**
- eval: faded-receipt CER improves; crease MOS ≥ 4; handwriting removed with print intact;
- host: op codecs.

**Status, recorded 2026-10-09.** The five classic operations and the clean-up panel with the eraser are built; the learned
operations (1.19-03) and learned enhancement (1.19-04) are **not**, and the eval criteria that need photographs are not
measured.

Built and tested: five `RecipeOpHandler`s registered in the app - `FadedRestoreOp` (a flat-field correction: the paper is
estimated block by block from the bright percentile, divided out, and the ink stretched; it lifts a faded or shadowed receipt to
white paper and dark ink), `ColorDropoutOp` (an HSV band for red, green, blue or the strongest hue found on the page, with the
dropped pixels filled from the paper around them; black and grey ink are never in a band), `GridRemovalOp` (run-length ink
detection along rows and columns, a run counts as a rule only if it is long one way and thin the other, so strokes that cross a
rule and heavy bars stay; where two rules cross, the crossing goes too), `NormalizePageOp` (finds the content box, trims to it
with a margin and can fit an A4 sheet) and `InpaintOp` (strokes stored as vector paths in thousandths of the picture, filled
with a push-pull fill from the pixels around them). The eraser runs in a new **LATE** render stage (`OpStage`, a second
`RecipeOpStep` after the sheet is composed) so a stroke means the pixels it was drawn on; the other four run early with the
other operations. In the review screen the Enhance panel has a scrolling row of clean-up chips (Straighten, Remove fingers,
Restore faded, Drop colour - cycling auto/red/green/blue/off, Remove grid, Fit page - cycling crop/A4/off, Erase), and the
Erase chip opens the eraser: the page with a finger brush in three sizes, undo stroke, clear, cancel and Done; what is kept
joins the page's earlier strokes and goes through `PageOperations.setOp`, so it has the usual undo. Host tests cover each
operation on drawn pages (including crossings, strokes kept, blank pages returned unchanged), the view model's eraser and
operation actions and the codec leniency; emulator tests (`CleanUpDeviceTest`) run all four user-visible effects through the
real pipeline and JPEG codec: faded paper to white with darker ink, a blue form dropped with the black writing kept, a ruled
grid removed with the lettering kept, a stamp rubbed out with the text elsewhere untouched.

Not done, or not verified - see DEFERRALS §8: the learned operations (crease, handwriting, super-resolution, moire) were not
started and **are not exposed**, which is what the plan says to do for an op without an eval; the learned enhancement; the
faded-receipt CER improvement on real receipts (measured only on drawn pages); the eraser's touch feel on a phone.

### Phase 1.20: Photos and ID photos (M)
- [x] **1.20-01** `capture/photo`: guided 3–4 shot capture, registration, a glare mask (high luminance, low
  saturation) and per-pixel fusion.
- [x] **1.20-02** `feature/idphoto/{api,impl}`.
  - Country presets as JSON in `core/presets` (pixels, millimetres, head ratio, background).
  - An openly licensed face detector for the guide and auto-crop.
  - A segmentation model for background replacement.
  - A 4 × 6 or A4 print sheet.
  - Export within KB limits through `SizeOptimizer`.

**Tests:**
- host: every preset's output conforms;
- eval: glare area reduced ≥ 80 %.

**Status, recorded 2026-10-09.** Both tasks are built and tested, but 1.20-02 is **without the learned face detector and the
segmentation model** the plan names, and nothing is measured on real photographs.

Built and tested: **Photo mode** (`capture/photo`, a new source mode and document type): the camera walks the person through
three or four shots ("tilt the print a little so the glare is somewhere else") with the filter off and glare tolerated in
detection, and on Done the shots are combined. `GlareFusion` finds the glare in each shot (very bright and nearly colourless,
grown and feathered), slides each shot to meet the first (a coarse-to-fine search that ignores glare in either, with a "sharp
valley" check that refuses pictures with nothing in common), brings each to the first one's exposure, and keeps the first shot
wherever it is clean; where it is glare or brighter than the others show the place to be (the halo of a reflection), the pixel
comes from the others, weighted by how clean each is. The same is offered from the document screen as **Remove glare** with two
to four pages selected (`PageMoves.fuseGlare`, with an undo that gives the shots back). Photographs are no longer turned or
levelled by the pipeline's orientation stage. **ID photo** (`feature/idphoto`, `core/presets`): ten presets as a data pack
(`idphoto-v1.json`: size in millimetres and pixels, the head's share of the height, the background, the kilobytes), a guide
that puts the head's crown, eye line and chin where the preset asks, a framing window with drag, pinch and button controls,
background replacement for a plain wall (`BackgroundReplacer`, classical), a 4 x 6 inch or A4 print sheet with as many copies as
fit (borderless when that fits more, turned a quarter turn when that fits more), the file fitted under the preset's kilobytes by
`SizeOptimizer` with the pixel size locked, and **Save to library** (the photograph and the sheet as two pages that keep their
pixels) and Share. It opens from the document screen with one page selected. Host tests: glare reduction 100% on drawn shots
(the plan's >= 80%), registration offsets found, exposure matched, unrelated shots refused, every preset's pixel size matches its
millimetres, every guide conforms, every preset renders at its exact size with its own background, the wall is replaced to
within 1% of the face and refused when busy, sheet counts, the kilobyte search; the view model; baselines for both steps in the
36 theme variants. Emulator: three drawn shots with the reflection in different places combined through the real pipeline and JPEG
codec (glare 3.7% to 0.0003%), and a drawn portrait cut, given a white wall, fitted under 240 KB with a 4 x 6 sheet and filed.

Not done, or not verified - see DEFERRALS §8: the learned face detector (there is no auto-crop and no measurement of the head
in the picture: the guide is what makes the head the right size); the learned segmentation model (the wall is replaced only
where it is plain); glare removal on real glossy prints; the preset data against each office's current published rules.

### Phase 1.21: Quality and proofreading (M)
- [x] **1.21-01** A per-page grade (A–D) from OCR confidence and text-region sharpness. Review flags "Retake
  suggested". *Eval:* the grade correlates with CER.
- [x] **1.21-02** Proofreading in `PageViewerScreen`.
  - Low-confidence words are highlighted.
  - Tapping one edits it with suggestions: `ocr.json` v2 adds top-k alternatives from the CTC beam, with a codec
    migration.
  - Re-OCR of a word or region adds `OcrRequest.region`.
- [x] **1.21-03** `OcrBackfillWorker` finds pages whose OCR is missing, from an older engine, or in the wrong language.
  It is resumable, battery-aware and shows progress. A Settings toggle controls it, and it starts on pack install or
  engine upgrade.

**Tests:**
- emulator: backfill resumes after a kill;
- host: alternatives codec.

**Status, recorded 2026-10-09.** All three tasks are built and tested; the grade's evidence is on rendered pages with synthetic
damage, and the alternatives are one-character swaps, not a beam search's strings.

Built and tested: **the grade** (`PageGrading`, A to D): a score from the recogniser's confidence over the page's characters, the
share of characters in words it was unsure of, and the **sharpness the recogniser now measures** on the 48-pixel strips it reads
(the steepest edges as a share of the strip's contrast, so it does not depend on type size or photograph size); it is stored in
`ocr.json`. The review screen shows **Retake suggested - grade C or D** over the picture, taps to retake and can be dismissed for
the page (the page's existing "retake dismissed" flag). **`ocr.json` is version 2**: words carry `alternatives` (written only when
there are some) and the page a `sharpness`; a version 1 file reads as before with neither (the migration is the defaults, tested), and
the engine's version moved to `pp-ocrv5-mobile-3` so older pages are reread by the backfill. **Proofreading** in the page viewer:
a **Check text** switch outlines the words the recogniser was under 80% sure of, a tap opens one with its alternatives to tap, a
field to type the right one and **Read again**, which asks the recogniser for just that part of the page (`OcrRequest.region`,
read as a page of its own and put back where it was); **Next** walks the doubtful words; using a reading replaces that word where it
stands, marks the page as a person's own so nothing overwrites it, and re-indexes it. **Backfill** (`OcrBackfill`, its worker and
scheduler): the pages to read are a query - no text, text from another engine version, or from a language that is not one of those
wanted, never a corrected one, never a draft or a page in the trash - so a run stopped anywhere is continued by the next from the
database alone; it runs when the battery is not low, shows "Reading older pages: 12 of 80" in Settings, has a switch there, and is
asked for at app start, when a pack is installed and when the languages change. Eval: **Spearman -0.90** between the grade's score and
the character error rate over 39 reads (three fixture pages under 13 kinds of damage: blur of 1 to 7 pixels, noise, faint ink, and
combinations), every clean page graded A, every read with an error above 25% graded C or D. Emulator: four pages with their text
removed, a run stopped after 3 reads 3 and a fresh object reads the remaining 1 (none twice), and the real worker reads two pages
in 2.5 s.

Not done, or not verified - see DEFERRALS §8: alternatives from a CTC **beam search** (they come from the model's second choice at
the least certain character of the greedy reading, one swap at a time, so a word with two wrong letters is fixed in two steps);
the grade on photographs (rendered pages only); a grade in the library list; a word that is really two cannot be split from the
word sheet (the page's text editor does that).

### Phase 1.22: Tables (M)
- [x] **1.22-01** `engine/ocr/table`: an openly licensed table-structure model on ORT. Its cell grid is filled with
  OCR words.
- [x] **1.22-02** `capture/table` mode and a table result view with cell edit.
- [x] **1.22-03** `engine/office`, pure Kotlin (reused by M5):
  - an XLSX writer (SpreadsheetML in a deterministic ZIP);
  - a CSV writer (RFC 4180, optional BOM);
  - `ExportFormat.XLSX` and `ExportFormat.CSV` with their exporters registered.

**Tests:**
- eval: cell F1 ≥ 0.85;
- interop: LibreOffice headless opens and converts the XLSX in CI.

**Status, recorded 2026-10-09.** All three tasks are built; **1.22-01 is built classically, not with a learned model** (see
DEFERRALS §8). Built and tested on the host: **the table** (`engine/ocr/table`): a page's OCR words become a grid. When the page has
drawn rules (`RulingDetector` finds long dark horizontal and vertical lines and where they cross) the cells are the rule
rectangles and the table is marked *ruled*; otherwise rows come from clustering the words by height and columns from the gaps that
stay empty down the whole table. `TableEdit` (set text, add and delete rows and columns) and `TableCodec`/`TableDocument`
(`table.json`, versioned, `userEdited` stops a later read replacing a person's work). **The pipeline**: `DocumentTablesStage`
reads every page of a *Table* document after its text and writes `table.json`. **The screen** (`TableScreen`): the grid, tap a
cell, Edit cell, Add row, Add column, Delete, Read again, and Share; opened from the document's *Table* bar. **The mode**
(`capture/table`): a Table capture mode in the camera. **Export** (`engine/office`, pure Kotlin): `Xlsx` (SpreadsheetML in a
deterministic ZIP, one sheet per table; plain numbers are numbers, `007` and long digit runs stay text), `Csv` (RFC 4180, optional
BOM); `ExportFormat.XLSX`/`CSV` with `TableExporter` (a CSV of several tables goes in a folder, one file each); the share sheet
offers them for a Table document. Eval: **cell F1 0.953** (precision 1.000, recall 0.910) over four rendered tables, two ruled and
two plain; every miss is a one- or two-character number the recogniser dropped in a ruled cell. Interop: the XLSX was opened and
converted by **LibreOffice headless on this machine** (`LibreOfficeInteropTest`, skipped where LibreOffice is absent).
Screenshots: the table screen with a cell selected and with no table, in every variant.

Not done, or not verified - see DEFERRALS §8: a learned table-structure model; merged cells (a spanning cell is not recovered);
wrapped text in a cell (it becomes rows); more than one table on a page; a CI job running the LibreOffice check (it runs when
LibreOffice is installed, which no CI image here has); a device test of the table pipeline.

### Phase 1.23: Evidence mode (M)
- [x] **1.23-01** Keys (FR-SEC-005 base).
  - Add Tink to the catalog; it is used for AEAD secrets.
  - `core/security: EvidenceKeys`: an AndroidKeyStore ECDSA P-256 key (StrongBox when available), non-exportable, with
    its attestation chain kept.
- [x] **1.23-02** `capture/evidence`.
  - Location only while this mode is used, with its own rationale.
  - Capture time, plus an optional visible stamp (a render op).
  - A manifest JSON: per-page original SHA-256, recipe hash, time, location, device and app version. It is signed and
    stored beside the document.
- [x] **1.23-03** Export: the manifest goes inside the ZIP, or as an embedded file in the PDF (MuPDF).
  `docs/evidence-format.md` specifies the format for third-party verification.
- [x] **1.23-04** Verify screen. An optional counter-signature uses a second, user-authenticated key.

**Tests:**
- host: tampering with any page or the manifest fails verification;
- emulator: the key is non-exportable.

**Status, recorded 2026-10-09.** All four tasks are built, with the gaps listed below. Built and tested: **the key**
(`AndroidEvidenceSigner`): an ECDSA P-256 key in the Android Keystore, StrongBox when the phone has it and the trusted
environment otherwise, made with an attestation challenge so its certificate chain is kept; it signs without asking, and the private
half cannot be read out. **The mode** (`capture/evidence`): pages are kept as taken (no filter), typed as evidence, and the host is
asked once per document where the phone is - location is read only there (`AndroidEvidenceCapture`), only after the person allows
it from a rationale card shown the first time the mode is on the screen, only while that mode is open, from the system's fresh fix
or one waited for up to four seconds; a test (`ZeroEgressTest`) holds the manifest to exactly the camera, the internet and the two
location permissions and holds the code that reads the location to that one file. The optional **stamp** (a Settings switch,
off by default) is a `stamp` render operation that writes the time in UTC and the place into a corner of the render in a built-in
5 x 7 font; the original has no stamp. **The seal**: when a finished evidence document is processed, `EvidenceService` hashes every
original, writes the manifest (SHA-256 and recipe hash of each page, time, location, phone, app, whether stamped) as deterministic
JSON, signs those exact bytes and keeps manifest, signature, key and attestation chain in the document's `evidence/` folder. It is done
once; pages added afterwards show as added when the record is checked. **Export** (`ExportFormat.EVIDENCE`, offered first for an
evidence document): a ZIP of the original pages under the names the manifest gives and the four record files, specified in
`docs/evidence-format.md` so that `openssl` and `sha256sum` check it. **Verify** (`VerifyScreen`, from "Check evidence" on the
document): re-hashes the originals as they are now and checks the signature, or does the same for an evidence ZIP the person picks
(streamed, so a ZIP of fifty photographs is not held in memory); says "holds" or "does not hold" with the plain reasons - manifest
unreadable, version unknown, signature wrong, a page changed, missing or added - and whether the key is this phone's. Tests: host -
tampering with any page, the manifest, the signature or the key fails (`EvidenceTest`, `EvidenceServiceTest`, `VerifyViewModelTest`);
the stamp and its text (`StampTest`); emulator - the key cannot be read out, signs, verifies, comes with an attestation chain
(`EvidenceKeyDeviceTest`), and a document runs through the real pipeline, is sealed with the Keystore key, stamped in its render and
not its original, exported, checked as a file and found broken when a byte of a page changes (`EvidenceDeviceTest`).

Not done, or not verified - see DEFERRALS §8: Tink (nothing needs an AEAD secret yet); the counter-signature with a second,
user-authenticated key; the manifest as an embedded file in a PDF (the ZIP is the export); checking the attestation chain against
Google's roots (it is kept and exported, not validated); a key in secure hardware on a real phone (the emulator's key is software and
says so); location on a device (nothing here moved a phone or set a mock location); a person taking evidence pages through the
camera screen on a device.

### Phase 1.24: Lite tier (M)
- [ ] **1.24-01** `DeviceTier` drives everything that has a tier:
  - glass policy (today `GlassPolicy` uses `isLowRamDevice` instead);
  - analysis fps;
  - detector input size;
  - OCR model variant;
  - worker concurrency.
- [ ] **1.24-02** A 2 GB AVD job in CI runs the core flows with memory assertions (`dumpsys meminfo` from
  instrumentation).
- [ ] **1.24-03** Every Stage C feature is checked on T0. A feature that can't run there is disabled with a stated
  reason in its UI and in the docs.

**Device sign-off:** a 3 GB device stays within the memory budget.

---

## 8. Stage D: Ship

### Phase 1.25: First run and support (M)
- [x] **1.25-01** `feature/onboarding/impl` (empty today): at most 3 skippable screens covering the privacy promise,
  the camera permission and a first scan. It ends in the camera and is shown once.
  - *Test:* UI test from first launch to first saved scan.
- [x] **1.25-02** Diagnostics screen (replaces the route removed in 1.1-16). It shows:
  - engine and model versions, and the pack inventory;
  - the WorkManager queue;
  - index counts and `PdfTextLayer.unusableWords`;
  - a ring-buffer log (`core/common: RingLog`), exported through the share sheet.
- [x] **1.25-03** Opt-in crash reports.
  - The uncaught-exception handler writes a scrubbed report (paths, titles and text removed) only with consent.
  - On the next launch, a preview offers to share it through the user's own share sheet.
  - There is no endpoint (D10).
- [x] **1.25-04** A single review card after N successful exports, shown once, linking to the store page. No
  proprietary review API is used.

**Status, recorded 2026-10-09.** All four tasks are built; the gaps are listed below and in DEFERRALS §8.

**1.25-01, first run** (`feature/onboarding/impl`): three screens - your scans stay on your phone, let the camera in, scan your first
page - each leaves at once with Skip (a bug a device test found: the first version drew the Skip button under the screen-filling
column, so it could not be tapped). The second asks for the camera with the reason beside the request and goes on whichever way the
person answers; the third ends in the camera, or in the library for "Look around first". A flag in the settings store is written when they
finish or skip, the splash covers the one small read of it, and a launch that comes with something to do (a share, a shortcut, the tile)
or a screen the system brought back never starts them. Tests: the screens' own rules and baselines in every variant; the decision
(`FirstRun.shouldShow`); and a device test that walks a fresh launch through all three screens to the open camera and checks the next
launch goes to the library, and one that skips.

**1.25-02, diagnostics** (`RingLog`, `DiagnosticsScreen`, About → Diagnostics): the device and tier (in use, automatic, chosen), the
engines and model hashes, the language packs, the background queue by worker (running, waiting, done, failed, cancelled), the library's
counts (documents, unfinished, trashed, pages, pages in the search index, pages waiting to be read), the words that could not go in a
PDF's text layer (`PdfTextLayer.unusableWords`, over the pages read most lately) and the last 400 events of the ring log - all lines of
text, shared through the system's share sheet as a small file. The log records starts, worker runs, exports (format and sizes), the
pipeline's results and OCR failures; every message is scrubbed of paths and addresses, and none carries a title or a word from a page.
A device test makes a document with a distinctive title and a log line with a path and an address and checks that none of them is in the
report.

**1.25-03, crash reports**: off until the person turns on "Keep crash reports on this phone" in Privacy. With it on, an uncaught
exception writes a text file to the app's own storage - the exception classes and stack frames **without their messages** (a message
is where a title or a path would be), the versions, the time and the tail of the ring log - and then the platform's own handler runs as
before; at most three are kept. On the next plain launch the report is put in front of the person once, in full, with Share (the
system's share sheet) and Delete; there is no endpoint and nothing in the app opens a connection for it. Tests: consent off keeps
nothing (host and device), the report has no message text, path or address, the newest unseen report is offered once, a failure while
writing does not hide the crash.

**1.25-04, one review card**: after five files have gone out of the app (the share sheet opened, the print dialog opened, or a folder
saved), a card on the library asks once whether it is working and links to the page of the store the app was installed from (found from
the installer the system reports: Play, F-Droid, or the source page when there is none). No store's review API is used. Whatever the
person answers, it is not shown again.

Not done, or not verified - see DEFERRALS §8: the walk from first launch to a **saved scan** (the camera is not driven past opening);
crashes that are not Java exceptions (a fault inside ONNX Runtime or MuPDF is a native signal and is not seen); readable stack traces
from a release build (the R8 mapping is not published with a build); a screenshot of the review card over the library; no store listing
exists yet for the link to point at.

### Phase 1.26: Release v1.0 (L)
- [ ] **1.26-01** Reproducibility (S16).
  - `tools/release/Dockerfile` with a fixed core count.
  - A draft F-Droid recipe in `metadata/app.openscanner.yml`.
  - Two clean container builds compared with `diffoscope`.
  - `baseline.prof` reproducibility checked.
- [x] **1.26-02** CycloneDX SBOM; dependency verification refreshed; native notices (ORT, OpenCV, MuPDF, zxing-cpp,
  libjpeg-turbo, bergamot) in the Licenses screen.
- [x] **1.26-03** Size (S8): per-ABI size report in CI; trim until `foss` per-ABI < 45 MB and `play` base < 30 MB.
- [ ] **1.26-04** Performance (S13, S14).
  - A `baselineprofile` module (cold start, library scroll, camera open, review).
  - `benchmarks` gates for every v1.0 budget.
  - `reportFullyDrawn()`.
  - Glass cost ≤ 2 ms P90.
- [ ] **1.26-05** Accessibility audit: TalkBack through every flow (owner plus tester), ATF on every UI test, review
  of the 200 % font screenshots.
- [ ] **1.26-06** Localization: hosted Weblate project, Arabic verified in RTL, per-app language picker
  (`locales_config.xml`).
- [ ] **1.26-07** Privacy and compliance: Exodus standalone scan in CI (0 trackers), permission audit,
  `dataExtractionRules` check, the MediaStore no-scans test, the zero-egress test on the release build.
- [ ] **1.26-08** Reliability (NFR-REL-002/003): a 300-page document end to end; idempotent re-run of every worker;
  storage-full handling.
- [ ] **1.26-09** CVE watch: `osv-scanner` on the SBOM weekly in CI; Renovate for native submodules.
- [ ] **1.26-10** Release.
  - The signing key is held by the owner and never committed.
  - `versionCode` scheme from ARD §17.
  - A signed APK, and Play internal testing (an owner action).
- [x] **1.26-11** Publishing checklist, kept ready for when the source goes public: F-Droid merge request, Play open
  testing and production, GitHub Releases, history rewrite or squashed import.

**Status, recorded 2026-10-09.** Phase 1.26 is **partly done**; M1 is not ready to be released, and this section says which half is which.

Done: **1.26-02** a CycloneDX 1.5 SBOM (`./gradlew :app:sbom`: 256 components, the foss release's Maven artefacts and the vendored native
libraries and font; it fails if a component has no licence or no package URL); **1.26-03** the foss per-ABI APK is under 45 MB - arm64-v8a
38.8 MB, armeabi-v7a 37.4 MB, x86_64 40.9 MB, universal 85 MB - by compressing the native libraries inside the APK (ONNX Runtime
alone is 31 MB stored; the cost is that it is unpacked on install); **1.26-11** `docs/release/publishing-checklist.md`. Also done toward
others: every per-ABI APK has its own version code (1000001 armeabi-v7a, 1000002 arm64-v8a, 1000004 x86_64, 1000000 universal), the
language picker's `locales_config.xml` (English), `reportFullyDrawn()`, Renovate watches the git submodules, and a draft F-Droid recipe,
a Dockerfile and a reproducibility procedure were written (`metadata/`, `tools/release/`, `docs/release/`) and **not run**. A release
build, signed with a throwaway **test** key (not a release key), was installed and started on the emulator.

Not done: 1.26-01 (no container runtime here; ONNX Runtime is a prebuilt library, which F-Droid will not take); 1.26-04 (no
baseline-profile module, no benchmarks, glass cost not measured); 1.26-05 (no TalkBack pass, ATF not wired into the UI tests);
1.26-06 beyond the picker (no Weblate, no translations, Arabic is checked only by the RTL screenshots); 1.26-07 (no Exodus scan, no
MediaStore test, and the merged foss manifest holds more permissions than the app's own - see DEFERRALS); 1.26-08 (no 300-page run;
100 pages were run on the Lite lane); 1.26-09 (no CI job); 1.26-10 (no owner key, no Play upload).

---

## 9. Milestone exit checklist

- [ ] Every phase exit checklist above is ticked.
- [ ] Every M1 screen has passed its fidelity check against the approved design files (§1).
- [ ] Every row of DEFERRALS §1–§8 is closed or explicitly moved to a named later phase.
- [ ] Every device sign-off in M1 is recorded as passed.
- [ ] Every P0 acceptance criterion and v1.0 NFR is met (ROADMAP §17).
- [ ] Zero-egress test green on the release build.
- [ ] Reproducible `foss` build verified; Play internal testing live.
