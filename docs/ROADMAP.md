# OpenScanner: Milestone Plan (final)

| | |
|---|---|
| **Status** | v1.0 of the final plan |
| **Date** | 2026-10-07 |
| **Owner** | @sayantanroy47 |
| **Scope** | Every requirement in the [PRD](PRD.md), P0, P1 and P2, plus every item in [DEFERRALS.md](DEFERRALS.md) |
| **Replaces** | The MVP implementation plan (phases P0–P13, deleted 2026-10-07; its architecture rules now live in [ADR-0014](adr/0014-modules-and-extension-points.md) and [ADR-0015](adr/0015-theme-engine.md)) |
| **Implementation** | [M1: Scanning](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md) (task level). Later milestones get theirs when they start |
| **Related** | [PRD](PRD.md) · [ARD](ARD.md) · [ADRs](adr/README.md) · [Design](design/README.md) |

---

## Contents
1. [Decisions behind this plan](#1-decisions-behind-this-plan)
2. [Rules for every phase](#2-rules-for-every-phase)
3. [Milestone map](#3-milestone-map)
4. [Milestone 1: Scanning](#4-milestone-1-scanning)
5. [Milestone 2: Organize and send](#5-milestone-2-organize-and-send)
6. [Milestone 3: PDF essentials](#6-milestone-3-pdf-essentials)
7. [Milestone 4: Forms and review](#7-milestone-4-forms-and-review)
8. [Milestone 5: PDF toolkit and conversions](#8-milestone-5-pdf-toolkit-and-conversions)
9. [Milestone 6: Smart organization](#9-milestone-6-smart-organization)
10. [Milestone 7: Connected](#10-milestone-7-connected)
    - [Milestone R: One app (redesign)](#10a-milestone-r-one-app)
11. [Milestone 8: Trust](#11-milestone-8-trust)
12. [Milestone 9: Assistant](#12-milestone-9-assistant)
13. [Milestone 10: Regional packs](#13-milestone-10-regional-packs)
14. [Milestones 11–15: v2 (P2)](#14-milestones-1115-v2-p2)
15. [Milestone 16: Pro unlock](#15-milestone-16-pro-unlock)
16. [Deferrals: where each one is closed](#16-deferrals-where-each-one-is-closed)
17. [P0 requirements: where each one is finished](#17-p0-requirements-where-each-one-is-finished)
18. [Parallel tracks](#18-parallel-tracks)
19. [Inputs needed](#19-inputs-needed)

---

## 1. Decisions behind this plan

Made on 2026-10-07, on top of the PRD (§13) and ARD decisions:

- **Milestones contain phases, and each phase is one complete feature.** A phase ends when its feature works
  end to end with real engines and is verified. It does not end when a seam exists. Several phases make a
  milestone, and each milestone ends in a release.
- **Milestone 1 is everything for scanning.** It finishes the v1.0 scanner with every deferral closed, then
  adds every P1 capture, enhance and scan-OCR feature: import and share target, quick entry and
  scan-for-result, all Capture-pro modes, clean-up tools, proofreading and backfill. It ships as **v1.0**.
  This replaces the PRD's split between v1.0 (scanner MVP) and v1.2 (Capture pro).
- **No mocks in the product.** See §2.1.
- **JDK 24 everywhere.** The JDK 21 pin and the foojay auto-provisioning are removed (Phase 1.1). Nothing in
  the plan installs or needs JDK 21.
- **Verification on the owner's phone.** Host and emulator lanes do everything they can. Checks that need real
  camera hardware, a real GPU or a real battery are listed per phase as **device sign-off**, run on the owner's
  phone over `adb`, and become ship gates for the milestone (§2.3).
- **Going public is not a dependency.** The repository stays private until the owner chooses to publish it. No
  phase waits on public hosting or public source (§19, input 3).
- **Native code from source.** Network access is available, so engines are built from source as each feature
  needs them (ADR-0013). The prebuilt-AAR stage of the MVP plan ends.
- **Every requirement is planned.** P1 waves follow the PRD release order. P2 items are phased into
  Milestones 11–15. The Pro unlock is last (PRD §14).

---

## 2. Rules for every phase

### 2.1 What "no mocks" means

1. **Product code never ships a stand-in.** That means no placeholder screens, sample-data flags, placeholder
   checksums (`pending-…`), stub engines, or "not available in this build" paths for a feature the phase
   claims to deliver.
2. **Every engine runs its real implementation:** real model weights, real native libraries and the real
   database features (FTS5, trigram).
3. **A fallback is allowed only as graceful degradation.** It covers devices that can't run the primary
   engine (low tier, ORT session failure, missing pack), and it has its own tests. The classic detector stays
   on these terms. A fallback never stands in for a primary engine that hasn't been built yet.
4. **A seam with no implementation does not merge.** If a phase finds that a planned engine can't be delivered,
   the seam and its flag are deleted and the work moves to a named later phase. An empty extension point is
   never left in place.
5. **Tests may use small fakes at seams** in unit tests. Every engine also has integration tests against the
   real engine: on the host JVM where the engine runs there, otherwise on the emulator.

### 2.2 Toolchain

- **JDK 24** runs Gradle, compiles every module (`jvmToolchain(24)`) and runs every test. Bytecode stays at
  `JvmTarget.JVM_17` for Android.
- `ANDROID_JAVA_TOOLCHAIN = 21`, the `jdk-toolchain = "17"` catalog entry and the foojay resolver plugin are
  removed (Phase 1.1).
- **Robolectric on JDK 24.** Robolectric 4.17 fails because it reflects into `java.io.FileDescriptor`. Phase 1.1
  fixes this in order of preference:
  1. upgrade Robolectric to the newest release;
  2. open the packages it needs on the `Test` JVM (`--add-opens java.base/java.io=ALL-UNNAMED` and the other
     packages it touches);
  3. if it still fails, framework-dependent tests move to the emulator lane.

  Downgrading the JDK is not an option.

### 2.3 Verification lanes

| Lane | Runs | Used for |
|---|---|---|
| **Host** | `./gradlew verifyAll` on JDK 24, locally (in CI once CI exists) | Unit tests, Robolectric tests, screenshot tests, lint, ktlint, Konsist, license and classpath gates, real-engine tests that run on the JVM |
| **Emulator** | API 26, API 30 and API 35 x86_64 images, locally (in CI once CI exists) | Instrumented tests: Room migrations, FTS5, CameraX with the emulated scene camera, ONNX Runtime and MuPDF on x86_64, accessibility checks (ATF), UI tests for the tap-count rules, macrobenchmark smoke runs |
| **Interop** | Host tools run as Gradle tasks: `qpdf --check`, pdf.js (Node), `mutool`, veraPDF where it applies | Every exported PDF in the corpus |
| **Eval** | Host, against the eval corpora (§18) | Detection rate, corner error, OCR CER and box IoU, orientation accuracy, filter "Auto" agreement, size-prediction error |
| **Device sign-off** | The owner's phone over `adb`, from the phase APK | Budgets and physics an emulator can't measure: frame rates, latency, battery, lens and focus behaviour, TalkBack with a real tester |

A phase is **done** when the host, emulator, interop and eval lanes are green. Device sign-off items are recorded
in the PR. **A milestone cannot ship until every device sign-off in it has passed.**

### 2.4 Definition of done (every phase)

- The feature works end to end in both flavors (`foss`, `play`), debug and R8 release.
- No feature flag is left guarding the phase's feature. Flags are only scaffolding during the phase.
- The verification lanes are green (run locally until CI exists; see input 2): tests, screenshot tests (both themes, three glass tiers, RTL, 200 % font), lint (hard-coded strings
  are errors), ktlint, Konsist architecture tests, the license allowlist and the `foss` classpath gate.
- New UI has TalkBack labels, targets of at least 48 dp, and AA contrast in every glass tier.
- **Design fidelity:** every screen the phase adds or changes is compared, in both themes, with the approved design
  files: its own artboard, or for a screen with no artboard, the closest approved artboard named in the
  [M1 plan's fidelity table](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#design-fidelity) together with the DesignSystem board.
  Differences are fixed or recorded in the PR. No new artboards are drawn (owner's decision, 2026-10-07).
- Every string is externalized. Every network call goes through the egress log.
- Spike results, and any decisions they change, are written into the ARD or an ADR in the same PR.
- The phase's **Try it** script passes on the emulator, and the APK is attached to the PR.
- [DEFERRALS.md](DEFERRALS.md) is updated. A phase may add a deferral only by naming the later phase that
  closes it.

**Sizes** are for one full-time developer: **S** ≈ 1 week, **M** ≈ 2 weeks, **L** ≈ 3 weeks, **XL** ≈ 4 weeks.
The M1 sizes were raised on 2026-10-07 after the code audit ([DEFERRALS §8](DEFERRALS.md#8-built-but-not-connected-audit-of-2026-10-07)):
several MVP parts exist but are not connected, and Stage A connects them before extending them.

---

## 3. Milestone map

| Milestone | Release | Theme | Phases | Requirements |
|---|---|---|---|---|
| **M1 Scanning** | **v1.0** | Complete scanner: real engines, every capture mode, quick entry, Capture pro, clean-up, release-ready | 1.1–1.26 | All 60 P0 + the capture, enhance and scan-OCR P1 items |
| **M2 Organize and send** | v1.1 | Folders and tags, app lock, auto-naming, Drive and auto-export, adaptive layouts | 2.1–2.5 | LIB, SEC, AI, SND, UX (Essentials) |
| **M3 PDF essentials** | v1.2 | Viewer, annotation, visual signatures, page tools, Tools hub | 3.1–3.6 | VWR 001–008, ANN 001–006, SIG 001–004, PDF tools |
| **M4 Forms and review** | v1.3 | Forms, Fill & Sign, full review tools, viewer pro | 4.1–4.5 | FRM, ANN 007–013, VWR 009–018 |
| **M5 PDF toolkit and conversions** | v1.4 | Page workbench, layout OCR, DOCX/PPTX/EPUB, recipes | 5.1–5.5 | PDF pro tools, CNV, OCR layout |
| **M6 Smart organization** | v1.5 | Review inbox, extraction, semantic search, rules, shelves | 6.1–6.7 | AI, WFL 001–002, LIB smart views |
| **M7 Connected** | v1.6 | Every destination, backup, migration, automation, enterprise | 7.1–7.6 | SND 008–017, INT, WFL-004 |
| **R One app** | v1.7 | The whole-app redesign: four dock stops, tools on the document, one delete rule, every screen in Quiet glass | R.1–R.15 | No new requirements; FR-UX quality across every screen |
| **M8 Trust** | v1.8 | PAdES signing and validation, redaction, archival, vault | 8.1–8.6 | SIG 006–012, PDF 018–023, SEC 010–011 |
| **M9 Assistant** | v1.9 | Hybrid generative AI behind a privacy firewall | 9.1–9.5 | GEN 001–009, CNV-014 |
| **M10 Regional packs** | packs | India and EU packs | 10.1–10.4 | REG-IN, REG-EU 001 |
| **M11–M15** | v2.x | Every P2 item | 11.1–15.4 | All P2 |
| **M16 Pro unlock** | — | One-time purchase on Play | 16.1 | PRD §14 |

The PRD's release numbering moves because Capture pro (old v1.2) is now part of v1.0. **The PRD §13 table has
been updated to match this map** (1.1-23), so the two agree: each PRD row now carries its milestone as well as
its release number, and the ROADMAP remains the authority if they ever diverge again.

```mermaid
flowchart LR
    M1["M1 Scanning<br/>v1.0"] --> M2["M2 Organize & send"]
    M2 --> M3["M3 PDF essentials"]
    M3 --> M4["M4 Forms & review"]
    M3 --> M5["M5 Toolkit & conversions"]
    M2 --> M6["M6 Smart organization"]
    M2 --> M7["M7 Connected"]
    M7 --> MR["R One app"]
    MR --> M8["M8 Trust"]
    M4 --> M8
    M5 --> M8
    M6 --> M9["M9 Assistant"]
    M6 --> M10["M10 Regional packs"]
    M8 --> M11["M11–M15 v2"]
    M9 --> M11
    M7 --> M11
    M11 --> M16["M16 Pro unlock"]
```

After M3, milestones M4/M5, M6 and M7 depend only on what came before them and can be reordered on beta
feedback.

---

## 4. Milestone 1: Scanning

**Outcome.** A complete, shipped scanner. Any capture situation (page, book, stack, receipt, card, passport,
photo, whiteboard, table, barcode) goes to a clean, searchable, shareable document. Everything runs on real
on-device engines, works offline, and can be started from anywhere on the phone. **Release: v1.0**, release-ready
and on Play internal testing; public stores follow when the source goes public.

The phases fall into four stages. Stage A turns the MVP into the real v1.0 core. Stage B makes scanning
reachable from anywhere. Stage C is Capture pro. Stage D ships.

| Stage | Phases |
|---|---|
| **A. Core scanner, for real** | 1.1 Foundations · 1.2 Quiet glass · 1.3 Detection · 1.4 Smart capture · 1.5 Crop and review · 1.6 Enhance · 1.7 Capture modes and barcodes · 1.8 OCR · 1.9 Language packs · 1.10 Search · 1.11 PDF engine and export |
| **B. Scan from anywhere** | 1.12 Import and share target · 1.13 Quick entry and scan-for-result |
| **C. Capture pro** | 1.14 Cards and passports · 1.15 Text grab and live translate · 1.16 Stacks and duplex · 1.17 Book pro · 1.18 Splitting, joining, stitching · 1.19 Clean-up tools · 1.20 Photos and ID photos · 1.21 Quality and proofreading · 1.22 Tables · 1.23 Evidence mode · 1.24 Lite tier |
| **D. Ship** | 1.25 First run and support · 1.26 Release v1.0 |

### Stage A: Core scanner, for real

#### Phase 1.1: Foundations on JDK 24 (L)
**Feature.** The engineering base that every later phase relies on: one JDK, every gate the MVP skipped, and no
placeholder code left in the app.

> **Status: tasks complete** — 24 of 24 ([M1 plan](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-11-foundations-on-jdk-24-l),
> [working state](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/STATE.md)). The engineering half of *Done when* is met: `./gradlew verifyAll`
> is green with 186 gates, and no test is skipped because of the JDK. **One criterion has not been exercised —
> a fresh clone on a machine with only JDK 24 installed.** Everything is verified on the development machine,
> which has a full toolchain; the fresh-clone run is the real gap and is recorded as such in STATE.md.
>
> Two items are deferred with reasons rather than ticked silently: `MigrationTestHelper` (1.1-13) needs a Room
> migration to exercise and none exists until a version-3 schema lands, and two ViewModels (1.1-19) stay
> hand-built because their dependencies are per-entry callbacks.

**Requirements.** NFR-MAINT-001, NFR-I18N-001 (lint), FR-UX-001 and FR-UX-018 (screenshot gates); the
acceptance tests for the MVP features that are already complete: FR-LIB-005, FR-LIB-006, FR-SEC-009 and
FR-UX-005.

**Closes.** Deferral §4 (Robolectric) and §6 (tooling row); the placeholders found in the MVP.

**Tasks.** [M1 plan, Phase 1.1](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-11-foundations-on-jdk-24-l).

**Verify.** Host: the whole suite runs on JDK 24, with no test skipped because of the JDK. Emulator: Room
migration tests, trash retention and undo, rename, scans absent from MediaStore.

**Done when** `./gradlew verifyAll` is green on a fresh clone with only JDK 24 installed, and `grep` finds no placeholder or sample
code paths in `src/main`.

#### Phase 1.2: Quiet glass, for real (L)
**Feature.** The app looks and moves like the approved prototype: Mona Sans, the paper textures, Saffron used once
per screen, glass only on what floats, and the full motion vocabulary, all of which turns off with reduce-motion
and battery saver. Existing screens are brought to their artboards, and a fidelity report makes every later phase
checkable against the approved design files.

> **Status: tasks complete** — 9 of 9; **awaiting the owner's sign-off** ([M1 plan](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-12-quiet-glass-for-real-l),
> [working state](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/STATE.md)). The three *Verify* criteria that are machine-checkable are met:
> every screen has screenshot baselines in both themes and three tiers (324 of them), `ContrastTest` holds text
> on glass at ≥ 4.5:1 in every tier, and `ContrastTest` and `ReduceMotionTest` cover the resting-state and
> contrast claims — the latter measuring rendered pixels rather than comparing two settled images, because a
> screenshot cannot show *how* a piece reached its position.
>
> **The fidelity report exists and is the sign-off artefact:** `./gradlew designFidelity` writes
> `build/design-fidelity/index.html`, every artboard beside its baselines. It is deliberately not part of
> `check`/`verifyAll` — it is reviewed by a person, not asserted by a gate. Building it immediately found a real
> layout defect in the new Settings section, which is the argument for the task existing at all.
>
> **Two board elements are drawn and unavailable rather than omitted, with the reasons in code:** `Copy text` on
> Document (no recognised text until 1.8) is drawn disabled, and the `Searchable text` status chip is not drawn
> because a claim nothing has verified is worse than a missing chip. Two Settings rows the board shows (*Torch
> memory*, *default filter*) are likewise absent because they would write values nothing reads yet.

**Requirements.** FR-UX-001, FR-UX-018 · FR-UX-002 (motion; finished with transitions in 1.5) ·
NFR-A11Y-001 (contrast on glass).

**Closes.** Audit items: Mona Sans not bundled (`TypeTokens` uses the system font), the paper texture asset is
`null`, motion exists only in a few components, Settings lacks the Scanning and Text recognition sections, and the
design gallery shows one glass tier three times.

**Tasks.** [M1 plan, Phase 1.2](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-12-quiet-glass-for-real-l).

**Verify.** Host: screenshot tests of every screen in both themes and three tiers; reduce-motion screenshots equal
the resting layout; text on glass ≥ 4.5:1 in every tier. Owner: the fidelity report (screens next to their
artboards) is signed off.

**Done when** Library, Document, Share, Search and Settings match their artboards in both themes, and every motion in
the design-system board exists as a reusable, reduce-motion-aware component.

#### Phase 1.3: Page detection on a real model (L)
**Feature.** Live document detection on a learned model, with tracking between passes. The classic detector
remains as graceful degradation.

**Requirements.** FR-CAP-002 · NFR-PERF-003 · spike **S4**.

**Closes.** Deferral §1, page detection.

**Tasks.** [M1 plan, Phase 1.3](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-13-page-detection-on-a-real-model-l).

**Verify.** Eval: ≥ 95 % detection and corner error within tolerance on the eval set, including low-contrast and
small-document cases. Emulator: the overlay runs on the scene camera; the fallback triggers when the session
fails. Device sign-off: overlay ≥ 24 fps, detector ≥ 10 Hz after 10 minutes of thermal load (S4).

**Done when** the ML detector is the default on every tier that can run it, and the classic detector is reached
only through tested degradation paths.

#### Phase 1.4: Smart capture, finished (XL)
**Feature.** The full live-capture experience: auto-capture, spoken guidance, lens and focus control, camera
controls and the quality gate, all verified against real camera behaviour.

**Requirements.** FR-CAP-003, 004, 005, 006, 007, 008, 009, 010, 011 · FR-UX-004 · NFR-PERF-002, NFR-PERF-004
(capture half), NFR-BATT-001 · spikes **S12**, **S15** (capture half).

**Closes.** Deferral §5: tap-to-focus, lens selection, warm-provider handoff, shutter sound, haptics, camera S12.

**Tasks.** [M1 plan, Phase 1.4](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-14-smart-capture-finished-xl).

**Verify.** Emulator: CameraX instrumented smoke test on the scene camera, draft recovery after
`am kill`, TalkBack announcements through the accessibility test framework. Device sign-off: warm orb → preview
< 700 ms; shutter → cropped preview < 400 ms; A4 at 15 cm sharp with no manual action; a 10-minute session
≤ 5 % battery; a blind tester completes a 3-page scan (FR-CAP-005).

#### Phase 1.5: Crop and review, complete (L)
**Feature.** The review screen as designed: a crop editor with a magnifier loupe and edge dragging, perspective
correction with a paper-size override, and every page operation undoable.

**Requirements.** FR-EDT-001, 002, 008 · FR-UX-002 · NFR-PERF-004 (crop half).

**Closes.** Deferral §6: the crop loupe and the rotate glyph.

**Tasks.** [M1 plan, Phase 1.5](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-15-crop-and-review-complete-l).

**Verify.** Host: geometry tests and screenshot tests of the loupe. Emulator: drag latency trace ≤ 1 frame; undo
for every page operation. Device sign-off: the loupe is readable under a thumb on a real screen.

#### Phase 1.6: Enhance, complete (L)
**Feature.** Filters, adjustments and automatic orientation that match the export on every API level, with
orientation coming from a real model.

**Requirements.** FR-EDT-003, 004, 005, 006, 007 · NFR-PERF-004 (filter half) · spike **S7**.

**Closes.** Deferral §1, learned enhancement (by decision; see below), and the page-orientation weights the MVP's
test notes listed as missing.

**Tasks.** [M1 plan, Phase 1.6](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-16-enhance-complete-l).

**Verify.** Eval: orientation ≥ 98 %; Auto filter ≥ 90 % agreement; preview vs export diff under threshold.
Emulator: re-edit after restart is pixel-identical (FR-EDT-007). Device sign-off: filter switch < 100 ms and
sliders ≥ 30 fps on the API 30–32 path.

#### Phase 1.7: Capture modes and barcodes (L)
**Feature.** Every v1.0 capture mode works to its acceptance criterion, and QR/barcode mode actually decodes.

**Requirements.** FR-CAP-013, 014, 015, 016, 017, 019 · FR-LIB-001.

**Closes.** Deferral §1, barcode decoding.

**Tasks.** [M1 plan, Phase 1.7](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-17-capture-modes-and-barcodes-l).

**Verify.** Host: decoder tests on a symbology corpus (real zxing-cpp built for the host). Eval: the per-mode sets.
Emulator: mode switch in ≤ 1 swipe; barcode actions. Device sign-off: ID card printed at 100 %.

#### Phase 1.8: On-device OCR (L)
**Feature.** Real background text recognition for every page: selectable text on the page image, editable text
and TXT export. The searchable PDF built on this text completes in Phase 1.10.

**Requirements.** FR-OCR-001, 005, 006 · FR-CNV-004 · FR-LIB-008 · NFR-PERF-005, NFR-MEM-001 (OCR
half) · spikes **S3** (Latin), **S15** (OCR half).

**Closes.** Deferral §1, text recognition.

**Tasks.** [M1 plan, Phase 1.8](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-18-on-device-ocr-l).

**Verify.** Eval: Latin CER ≤ 2 %. Interop: text selectable in pdf.js and `mutool`, boxes matching words.
Emulator: OCR runs in the background with status badges and retry. Device sign-off: ≤ 1.5 s/page (or re-set
from S3 data and recorded in the PRD); peak PSS < 300 MB during a 100-page batch on a 3 GB device.

#### Phase 1.9: Language packs and the network (M)
**Feature.** OCR in every launch script. The phone's languages pick the engine, low-confidence pages suggest
a better pack, and packs download or sideload with checksums. The app's first network permission arrives
together with the egress log and the zero-egress test.

**Requirements.** FR-OCR-002, 003, 021 · FR-SEC-002, 003, 008 · NFR-PRIV-001, 002 · spike **S3** (other scripts).

**Closes.** Deferral §6, language pack download UI; the `pending-` placeholder checksums in
`LanguagePackRegistry`.

**Tasks.** [M1 plan, Phase 1.9](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-19-language-packs-and-the-network-m).

**Verify.** Eval: CER ≤ 5 % per non-Latin script; script detection ≥ 95 %. Emulator: an instrumented zero-egress
test (fresh install + all core flows → 0 requests) and an egress-log completeness test; a sideload install in
airplane mode.

#### Phase 1.10: Search on FTS5 (M)
**Feature.** Instant search over titles and page text, with diacritic-insensitive, substring and CJK matching
across the whole library. A result opens the document **at the matched page**, with the hit highlighted.

**Requirements.** FR-OCR-007 · FR-LIB-007 · spike **S5**.

**Closes.** Deferral §3 (FTS5 and trigram) and §6 (search result page-jump).

**Tasks.** [M1 plan, Phase 1.10](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-110-search-on-fts5-m).

**Verify.** Emulator: FTS5 instrumented tests (word, prefix, trigram substring, diacritics, 1–2-character CJK);
the migration from FTS4 with data; 10 k-page library query < 150 ms (S5) on the emulator as a guide, with device
sign-off for the budget.

#### Phase 1.11: PDF engine and export, complete (XL)
**Feature.** Export on MuPDF built from source: compact searchable PDFs, true 1-bit CCITT G4 pages for "Fit under
X", presets in the share sheet, and output verified by third-party readers.

**Requirements.** FR-PDF-005, 008 · FR-SND-001, 002, 004 · FR-CNV-003, 005 · FR-OCR-004 · FR-UX-003 · NFR-PERF-008 ·
spikes **S1**,
**S11**.

**Closes.** Deferral §2 (hand-written writer, CCITT G4), §6 (export preset row), §5 (interop corpus).

**Tasks.** [M1 plan, Phase 1.11](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-111-pdf-engine-and-export-complete-xl).

**Verify.** Interop: the whole corpus passes. Eval: prediction within ± 15 %; a 2-page certificate legible at
200 KB. Emulator: UI test capture → share in ≤ 3 taps; kill during save never corrupts the file. Device sign-off:
20-page searchable export < 3 s with renders cached. Owner check: the corpus opens in Acrobat.

### Stage B: Scan from anywhere

#### Phase 1.12: Import and share target (M)
**Feature.** Bring any image or PDF into OpenScanner and treat it like a scan.

**Requirements.** FR-CAP-012 (scan side) · FR-INT-001 · FR-EDT-008 (insert from import) · FR-LIB-001 (import
action on Home).

**Tasks.** [M1 plan, Phase 1.12](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-112-import-and-share-target-m).

**Verify.** Host: decoder tests per format. Emulator: share from the Files app and the Photo Picker; a 50-file
import without blocking the UI.

#### Phase 1.13: Quick entry and scan-for-result (M)
**Feature.** Start a scan from the home screen, the Quick Settings, a shortcut, a volume key, or from inside
another app that asks for a file.

**Requirements.** FR-CAP-001 · FR-UX-007 · FR-INT-002 · NFR-PERF-002 (widget/tile) · spike **S10**.

**Tasks.** [M1 plan, Phase 1.13](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-113-quick-entry-and-scan-for-result-m).

**Verify.** Emulator: S10 callers (Chrome `<input type=file>`, an `IMAGE_CAPTURE` caller, ODK Collect, Gmail
attach). Device sign-off: widget/tile → preview < 700 ms warm.

### Stage C: Capture pro

#### Phase 1.14: Business cards and passports (M)
**Feature.** Business-card mode that turns a card into a contact, and passport/MRZ mode that reads and validates
the machine-readable zone.

**Requirements.** FR-CAP-018, FR-CAP-021 · FR-AI-010.

**Tasks.** [M1 plan, Phase 1.14](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-114-business-cards-and-passports-m).

**Verify.** Eval: the card and MRZ sets (synthetic MRZ plus specimen documents). Host: ICAO 9303 parser tests.

#### Phase 1.15: Text grab and live translate (L)
**Feature.** Point at text and copy it, without saving a document; or see it translated live over the camera,
offline.

**Requirements.** FR-CAP-020 · FR-CAP-029 · FR-OCR-016.

**Tasks.** [M1 plan, Phase 1.15](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-115-text-grab-and-live-translate-l).

**Verify.** Emulator: text grab on the scene camera; translation offline after the pack is installed. Device
sign-off: copy ≤ 2 s; overlay frame rate.

#### Phase 1.16: Stacks and duplex (L)
**Feature.** Scan a pile of loose sheets hands-free, double-sided, split into documents by separator sheets.

**Requirements.** FR-CAP-024, FR-CAP-025, FR-CAP-032.

**Tasks.** [M1 plan, Phase 1.16](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-116-stacks-and-duplex-l).

**Verify.** Emulator: replayed sheet-swap video sequences. Eval: 10 double-sided sheets → 20 ordered pages with
blanks removed; a stack with 3 separator sheets → 4 documents.

#### Phase 1.17: Book pro (L)
**Feature.** Capture a whole book hands-free with flat pages and no fingers.

**Requirements.** FR-CAP-023 · FR-EDT-010, FR-EDT-011.

**Tasks.** [M1 plan, Phase 1.17](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-117-book-pro-l).

**Verify.** Eval: a 100-page book with < 2 % missed or double pages; straight baselines on curved pages; fingers
removed without text loss. Device sign-off: hands-free session on a real book (PRD flow F9).

#### Phase 1.18: Splitting, joining and stitching (M)
**Feature.** Several documents in one frame become separate documents; long documents stitch into one page;
pages move between documents.

**Requirements.** FR-CAP-026, FR-CAP-027 · FR-EDT-019.

**Tasks.** [M1 plan, Phase 1.18](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-118-splitting-joining-and-stitching-m).

**Verify.** Eval: ≥ 4 receipts separated in one frame; seamless stitch on the long-receipt set.

#### Phase 1.19: Clean-up tools (L)
**Feature.** Repair what the page itself got wrong: creases, faded text, handwriting on a blank form, stains,
color and grid lines, page size, low light and moiré.

**Requirements.** FR-EDT-009, 012, 013, 014, 015, 016, 017.

**Tasks.** [M1 plan, Phase 1.19](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-119-clean-up-tools-l).

**Verify.** Eval: faded-receipt CER improves; crease MOS ≥ 4; handwriting removed with printed text intact.

#### Phase 1.20: Photos and ID photos (M)
**Feature.** Scan glossy photos without glare, and make passport, visa and ID photos to a country's rules.

**Requirements.** FR-CAP-022 · FR-EDT-020.

**Tasks.** [M1 plan, Phase 1.20](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-120-photos-and-id-photos-m).

**Verify.** Eval: glare area reduced ≥ 80 %. Host: output matches each preset (pixels, background).

#### Phase 1.21: Quality and proofreading (M)
**Feature.** The app says which pages need a retake and which words need a look, and re-reads the library when
OCR gets better.

**Requirements.** FR-CAP-030 · FR-OCR-013, FR-OCR-014.

**Tasks.** [M1 plan, Phase 1.21](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-121-quality-and-proofreading-m).

**Verify.** Eval: grades correlate with CER. Emulator: backfill survives a process kill and resumes.

#### Phase 1.22: Tables (M)
**Feature.** Photograph a table and get a spreadsheet.

**Requirements.** FR-CAP-028 · FR-OCR-012 · FR-CNV-007.

**Tasks.** [M1 plan, Phase 1.22](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-122-tables-m).

**Verify.** Eval: cell F1 ≥ 0.85 on the table set. Host: the XLSX opens in LibreOffice in CI.

#### Phase 1.23: Evidence mode (M)
**Feature.** Captures that can prove when and where they were taken, and that they haven't been changed.

**Requirements.** FR-CAP-031 · FR-SEC-005 (the keys this mode needs).

**Tasks.** [M1 plan, Phase 1.23](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-123-evidence-mode-m).

**Verify.** Host: tampering with any page fails verification. Emulator: the Keystore key is non-exportable.

#### Phase 1.24: Lite tier (M)
**Feature.** The full scanner on 2–3 GB phones.

**Requirements.** FR-UX-016 · NFR-MEM-001 · NFR-COMPAT-001.

**Tasks.** [M1 plan, Phase 1.24](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-124-lite-tier-m).

**Verify.** Emulator: a 2 GB AVD runs the core flows. Device sign-off: 3 GB device memory budget.

### Stage D: Ship

#### Phase 1.25: First run and support (M)
**Feature.** A first run that gets someone to their first scan fast, and the tools to diagnose problems without
any tracking.

**Requirements.** FR-UX-012 · FR-SEC-012 · FR-UX-011 · NFR-PRIV-003.

**Tasks.** [M1 plan, Phase 1.25](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-125-first-run-and-support-m).

**Verify.** UI test: first launch → first saved scan; with no consent, no crash data is stored or sent.

#### Phase 1.26: Release v1.0 (L)
**Feature.** OpenScanner v1.0: release-ready, reproducible, signed, and installable as a signed APK and through
Play internal testing. Public store publication follows when the owner makes the source public.

**Requirements.** FR-SEC-001, 007 · FR-UX-006, 009, 010 · NFR-PERF-001, 007 · NFR-SIZE-001 · NFR-REL-001, 002,
003 · NFR-SEC-002, 003 · NFR-A11Y-001 · NFR-LEGAL-001, 002 · spikes **S8**, **S13**, **S14**, **S16**.

**Closes.** Deferral §5 (baseline profiles, perf gates). Deferral §7 (repository history) is handled when the
repository goes public; it is not part of this phase.

**Tasks.** [M1 plan, Phase 1.26](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md#phase-126-release-v10-l).

**Publishing, when the owner makes the repository public** (not a gate for this phase). MuPDF is AGPL, so any
public distribution of the APK must come with its corresponding source. Public distribution therefore means
F-Droid submission, Play open testing and production, and GitHub Releases. It happens together with the source
going public. At that point the history from before the `.gitignore` (8 GiB of build output) is either rewritten
or replaced by a squashed import.

**Exit gate (= milestone gate).** Every P0 acceptance criterion and v1.0 NFR met, every M1 device sign-off passed,
the zero-egress test green, reproducible `foss` build verified, Play internal testing live.

---

## 5. Milestone 2: Organize and send

**Outcome.** The library scales past a few dozen documents, documents name themselves, and they leave the phone
where the user wants. **Release: v1.1.**

| Phase | Feature | Requirements | Key work | Done when |
|---|---|---|---|---|
| **2.1 Organize** (M) | Folders, tags, color labels, pins; sort, filter, grid/list; bulk actions | FR-LIB-002, 003, 004 | Schema migration; folder tree; multi-select bulk move/tag/share/merge/export/delete; search filters by tag and folder (finishes FR-LIB-007) | 1,000-document library stays fluid; every bulk action undoable |
| **2.2 App lock and secrets** (M) | Biometric/PIN lock and encrypted secrets | FR-SEC-004, 005, 006 | Lock with timeout and lock-in-recents; Tink + Keystore for every secret; FLAG_SECURE option | Test proves no plaintext secret in app storage |
| **2.3 Auto-naming** (L) | Documents classified and named on save | FR-AI-001, 003, 004 · NFR-AI-001, 003, 004 | Doc-type classifier on ORT (16 classes, below threshold stays unclassified); token templates; date/issuer/title extraction with source and confidence; grounding validators | Top-1 ≥ 90 % on eval; ≤ 300 ms per doc |
| **2.4 Send** (L) | Auto-export, email, Google Drive, upload queue | FR-SND-003, 005, 006, 007 · NFR-REL-003 · spike **S6** | SAF auto-export with "inbox mode"; email templates; Drive `drive.file` in both flavors; WorkManager upload queue (backoff, Wi-Fi-only, survives reboot, no duplicates); egress log for all | Works with Syncthing, Nextcloud and a Paperless consume folder; Drive upload in `foss` |
| **2.5 Adaptive layouts** (M) | Tablets, foldables, ChromeOS, DeX | FR-UX-008 | List-detail; compact/medium/expanded; keyboard shortcuts; mouse and trackpad | Screenshot tests at three window classes |

---

## 6. Milestone 3: PDF essentials

**Outcome.** OpenScanner opens, marks up, signs and rearranges any PDF, not only its own scans. **Release: v1.2.**

| Phase | Feature | Requirements | Key work | Done when |
|---|---|---|---|---|
| **3.1 PDF viewer** (L) | Fast tiled reading of any PDF | FR-VWR-001, 002, 003, 004 · FR-CAP-012 (PDF documents) · NFR-PERF-006 · spike **S1** (v1.1+ part) | MuPDF engine actor, display lists, progressive tiles, 25–1600 % zoom; view modes per document; thumbnails, outline, links, labels, history; streaming search; PDF import as a PDF document | 500-page PDF first page < 300 ms; ≥ 99 % jank-free at 120 Hz (device sign-off) |
| **3.2 Reading and external files** (M) | Default PDF handler and comfortable reading | FR-VWR-005, 006, 007, 008 | Text selection and copy/share; night (smart invert), sepia, resume position; password PDFs with an encrypted remembered password; open from Gmail/WhatsApp/Files/Chrome without importing; recent external files | Opens from each listed source |
| **3.3 Annotate** (L) | Highlights, ink, shapes, notes | FR-ANN-001, 002, 003, 004, 005, 006 | Standard PDF annotations through MuPDF; front-buffered low-latency ink; undo ≥ 50; recent colors; incremental save | Round-trip corpus (Acrobat, pdf.js, Preview) shows no loss |
| **3.4 Visual signatures** (M) | Create, store and place signatures | FR-SIG-001, 002, 003, 004 | Draw/type/import/camera capture with background removal; encrypted library; guided placement; non-destructive until Finalize | Signature on lined paper → clean transparent result |
| **3.5 Page tools** (L) | Reorder, merge, split, compress, protect | FR-PDF-001, 002, 003, 004, 007 · FR-PDF-008 (incremental) | Incremental updates; merge with bookmarks; split by range/N/size/bookmarks; compress with prediction (extends "Fit under X" to any PDF); AES-256 password and permissions | 10 × 100-page merge ≤ 10 s; encrypted output opens in Acrobat |
| **3.6 Tools hub and image conversions** (M) | Every tool in one place; images ↔ PDF | FR-LIB-009 · FR-CNV-001, 002 | Searchable hub (Scan/Organize/Optimize/Convert/Edit/Sign/Secure/AI) with Recent and Recommended rows; images → PDF; PDF → JPG/PNG/WebP/ZIP | Any tool ≤ 2 taps from Home |

---

## 7. Milestone 4: Forms and review

**Outcome.** Received forms get filled and signed; documents get reviewed with full markup. **Release: v1.3.**

| Phase | Feature | Requirements | Key work | Done when |
|---|---|---|---|---|
| **4.1 Fill & Sign** (L) | Fill any form, interactive or flat | FR-FRM-001, 002, 003, 004, 005 · FR-SIG-005 | AcroForm widgets with field navigation; flat-form toolbar; save or flatten; the Acrobat `AF*` JavaScript subset; encrypted "My Profile" autofill; apply initials or a stamp to every page | Field corpus correct in Acrobat; 20 pages self-attested in ≤ 3 taps (PRD flow F4) |
| **4.2 Form designer and detection** (L) | Make any PDF or paper form fillable | FR-FRM-006, 007, 008 | Every widget type and property, tab and calculation order; field detection on digital and scanned forms (model on ORT); FDF/XFDF data | ≥ 80 % of fields detected on the eval set |
| **4.3 Review tools** (L) | Full markup and review workflow | FR-ANN-007, 008, 009, 010, 011, 012, 013 · FR-EDT-018 | Clouds, callouts, line endings; smart pen; comment threads with status and author colors; voice comments; stamp library with dynamic stamps; XFDF/FDF; hyperlink editor; vector annotations and blur brush on scans | Round-trip corpus passes |
| **4.4 Viewer pro** (L) | Reflow, read aloud, tabs and inspection | FR-VWR-009, 010, 011, 012, 013, 014, 015, 016, 017, 018 · FR-OCR-017 | Reflow from layout (needs 5.2's layout model; if M5 is not done yet, this phase adds the model); TTS with word highlighting; tabs and dual-pane; trim margins; layers; attachments; table selection → CSV/XLSX; regex search; inspector with JSON export; active-content banner and safe mode | Two documents side by side on an expanded window |
| **4.5 Safe parsing and input** (M) | Malformed PDFs can't crash the app; pen and multi-window comfort | FR-SEC-013 · FR-UX-014, 015 | MuPDF parsing in an isolated process for external files; drag and drop across windows; stylus handwriting in text fields (API 34+) | A crashing fuzzed PDF leaves the app running |

---

## 8. Milestone 5: PDF toolkit and conversions

**Outcome.** The full PDF power toolkit, and documents converted out to the formats people work in. **Release:
v1.4.**

| Phase | Feature | Requirements | Key work | Done when |
|---|---|---|---|---|
| **5.1 Page workbench** (L) | Multi-file page editing and page stamps | FR-PDF-006, 009, 010, 011, 013, 014, 015, 016, 017 | One grid across files with range input; interleave/reverse/sort; split halves, grids, at separators or blanks; header/footer and page numbers; watermark; Bates and exhibit stamps; crop, N-up, booklet, overlay; deskew and rasterize; extract images untouched | Duplex fronts and backs combine correctly; JPEG streams pass through unchanged |
| **5.2 Layout and imported-PDF text** (L) | Structure-aware text for every PDF | FR-OCR-008, 011, 015 · FR-AI-017 · FR-PDF-022 | Layout model (reading order, headings, columns, lists, figures); garbled-text detection with OCR fallback; "Make searchable" (skip/force/redo, sidecar TXT, hOCR/ALTO); auto bookmarks; outline and page-label editor | Reading order ≥ 90 % on multi-column eval |
| **5.3 Office and reflow conversions** (L) | PDF/scan → DOCX, PPTX, HTML/Markdown/JSON, EPUB | FR-CNV-006, 008, 009, 010 | `engine:office` writers driven by the layout model or the PDF's own structured text; Markdown with frontmatter for Obsidian | DOCX eval targets met |
| **5.4 Into PDF and archival images** (M) | EPUB/MOBI/FB2/XPS/CBZ/TXT/MD/HTML/URL → PDF; PNG and TIFF out | FR-CNV-011, 013 | MuPDF's document handlers plus an HTML layout path; multi-page TIFF with LZW / G4 | Each input format converts |
| **5.5 Content editing, expert compression and history** (L) | Edit content, tune compression, restore versions, chain tools | FR-PDF-012, 020 · FR-LIB-012 · FR-WFL-003 | Add text and images, limited text edits, replace images; per-image DPI/quality, font subsetting, object streams; version history and restore for every destructive tool; saved tool chains (recipes) with batch runs and JSON import/export | A recipe processes 50 PDFs unattended |

---

## 9. Milestone 6: Smart organization

**Outcome.** Auto-filing you can trust: AI proposes, the user confirms, and the library answers questions about
itself. **Release: v1.5.**

| Phase | Feature | Requirements | Key work | Done when |
|---|---|---|---|---|
| **6.1 Suggestion inbox and learning** (L) | Every low-confidence AI result waits for a tap | FR-AI-002, 005, 006, 007 | Review queue with source crop, confidence and "why"; history of every AI change; personal on-device classifier; correspondents from letterhead, tax IDs, IBAN and logo; custom typed fields with autofill | Correction rate drops ≥ 30 % after 50 filed docs |
| **6.2 Receipts, invoices and money** (L) | Structured data out of financial paper | FR-AI-008, 009, 012, 013 · FR-CNV-015 | Vendor/date/totals/tax/line items with arithmetic validation; embedded QR/XML as ground truth (UPI, EPC, Swiss QR-bill, ZUGFeRD/Factur-X/XRechnung); expense ledger and report builder; warranty tracker and claim pack | ≥ 90 % field accuracy; report totals match the ledger |
| **6.3 Proactive and linked documents** (M) | Due dates, related documents, duplicates, entity actions | FR-AI-011, 015, 016 · FR-OCR-018 | Reminder/calendar/task chips (nothing scheduled without a tap); "See also" and link chains; duplicate and missing/blank page warnings; tap-to-act on phones, emails, addresses, dates, amounts | No side effect without confirmation (NFR-AI-003) |
| **6.4 Semantic search and smart views** (L) | Ask the library in plain words | FR-AI-014 · FR-LIB-010, 011 · spike **S5** (vector part) | On-device embeddings with `sqlite-vec`; natural-language → filters; direct answers with citations; smart folders; timeline | Top-5 recall ≥ 85 %; vector top-k < 100 ms on 100 k chunks |
| **6.5 Rules engine** (L) | Documents file themselves | FR-WFL-001, 002 | Triggers, conditions (incl. extracted fields), actions, dry run, rule log, review-queue integration, scheduled triggers | PRD flow F2: a receipt files and uploads with no taps |
| **6.6 Shelves, people and kits** (L) | IDs & Cards shelf, people and assets, notes, kits, storage, custom Home | FR-LIB-013, 014, 015, 016, 017 · FR-UX-013 | Storage manager; notes and voice notes; people/pets/vehicles/home with views and reminders; cards shelf with re-rendered barcodes and auth for sensitive cards; application kits with size caps; pinnable Home | A card opens in ≤ 2 taps from Home |
| **6.7 Broader text and safe sharing** (L) | 100+ languages, handwriting, PII protection | FR-OCR-009, 010 · FR-AI-018 · FR-SND-018 | Tesseract long-tail packs through the pack system; on-device handwriting recognizer (cloud opt-in waits for M9's gateway); PII detection with validators; share-safe masked copies | PII precision ≥ 95 %; PRD flow F8 |

---

## 10. Milestone 7: Connected

**Outcome.** Every destination, every self-hosted server, backup and migration, and automation hooks. **Release:
v1.6.**

> **Status: built and driven on the emulator (2026-10-20), except 7.2**, which the owner deferred. Phases 7.1, 7.3, 7.4, 7.5 and
> 7.6 are implemented ([M7 plan](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M7-connected.md), [working state §0d](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/STATE.md)). The OAuth
> destinations (OneDrive, SharePoint, OneNote, Dropbox, Box, Google Docs/Sheets) are built against loopback fakes and stay hidden
> until the publisher's client ids are supplied, so their *Done when* needs that owner input and a device check. What M7 left out
> is in [DEFERRALS §9](DEFERRALS.md#9-milestone-7-connected-2026-10-19).

| Phase | Feature | Requirements | Key work | Done when |
|---|---|---|---|---|
| **7.1 Destination profiles and cloud drives** (L) | One-tap destinations; OneDrive, SharePoint, Dropbox, Box | FR-SND-008, 009 | Destination SPI profiles {service, folder, format, naming, compression, password, conflict}; OAuth per provider (verification started early, §19) | Contract tests per destination |
| **7.2 Self-hosted** DEFERED (L) | WebDAV/Nextcloud, SFTP/FTP(S), SMB, S3, Paperless-ngx, webhooks | FR-SND-010, 011, 012 | Login Flow v2, chunked uploads, self-signed cert option; Paperless metadata and task tracking; HTTP template destination | PRD flow F7 against a test Paperless instance |
| **7.3 Backup and migration** (L) | Encrypted backup/restore; import from other scanners; open-format export | FR-SND-013 · FR-LIB-018, 019 | Scheduled encrypted backups to any destination; CamScanner/Adobe Scan/Genius Scan/Lens importers; folder-tree + JSON/CSV export | Restore on a new phone recreates the library; 500 files import without blocking |
| **7.4 Apps and local transfer** (M) | Note apps, Obsidian, Quick Share, Wi-Fi to PC, contacts and calendar | FR-SND-014, 015, 016, 017 | Notion, Evernote, OneNote, Slack, Google Docs/Sheets; Markdown sidecars; LAN-only server with PIN and auto-expiry; vCard/ICS | The LAN server stops when the screen is left |
| **7.5 Automation and system integration** (M) | Tasker API, Files app provider, App Actions | FR-WFL-004 · FR-INT-003, 006 | Permission-guarded intents and events; DocumentsProvider (vault excluded, respects lock); AppFunctions / App Actions and AppSearch | "Scan a document" voice action; documented examples |
| **7.6 Enterprise** (M) | Managed configs, work profile, offline variant | FR-INT-004, 005 · FR-SEC-014 | Managed configurations (allowlist, disable AI/cloud, force lock); KeyChain certificates from MDM; `foss-offline` flavor with no `INTERNET` | Tested with TestDPC; offline manifest has no `INTERNET` |

---

## 10a. Milestone R: One app

**Outcome.** OpenScanner reads as one app again. Every screen speaks the Quiet glass language of the scanning core,
the structure fits on a thumb (four dock stops, tools on the document, five settings rooms), nothing is lost by
accident, and one word means one thing. **Release: v1.7** (Trust and the milestones after it move up one release).

> **Status: planned, not started (2026-10-20).** Source: the [whole-app critique](design/2026-10-redesign-plan.md)
> (20/40), the [redesign board](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/design/explorations/2026-10-redesign-board.html)
> (private artifact https://claude.ai/artifact/Ae2ewGvd6ShjK3F9z5kyrU, picks in `redesign/picks`) and the per-area plans in
> [`design/explorations/2026-10-redesign/plan/`](https://github.com/sayantanroy47/OpenScanner/tree/v1.0.2/docs/design/explorations/2026-10-redesign/plan). The milestone is named R, not
> 8, so that the phase numbers 8.1–16.1 cited across the docs and code keep their meaning.

**The owner's picks (2026-10-20).** N2 four stops · L2 the desk · T2 tools live on the document · A2 one automation
model · D2 the pages are the screen · H2 where to first · C1 five modes · R2 the darkroom · S2 five rooms · X2 the
workbench · O2 onboarding is the first scan · Y1 one rule for deleting · Y2 nothing is deleted at once · P2 one work
chip · W1 the glossary · W2 the Advanced convention. Nothing was marked Maybe or No.

**The owner's answers.** A document's first line of text shows on the Library, except on documents marked
sensitive (they show source app and date). The carousel's five modes are Receipt, ID card, Document, Book, QR and
barcode. Destinations' Inbox mode becomes "Move to a folder after sending". The milestone is planned here first and
built after approval.

**Calls where the picks overlap** (each area plan says which of its lines these override):

| Overlap | Call |
|---|---|
| Camera Discard: C1 (undo), Y1 (confirm), Y2 (to Trash) | Y2: the session goes to Trash at once with Undo; closing the camera with unsaved pages asks first (C1) |
| The QR mode's name: C1 "QR and barcode", W1 "QR code" | "QR and barcode", everywhere (the owner's mode answer) |
| Inbox mode: W1 "Delete after sending" | "Move to a folder after sending" (the owner's answer); nothing goes to Trash after sending |
| Where Expenses, Warranties and IDs live: T2 (Library shelves), N2 (Tools, Find) | N2: Expenses and Warranties under Tools, Money; IDs and cards in Find, "Show a card"; People and Application kits under Tools, Money and records |
| The Tools stop: N2's list and T2's six jobs | T2's six jobs (Images to PDF, Convert a file, Import, Merge documents, Send to a computer, Export library), then Automations, Money and records, Suggestions, and a search over all tools; All tools uses T1's six groups |
| Rules in Settings (S2) and automations (A2) | A2's Automations live under Tools; Settings, Library and naming keeps a link row; the automation key and app permissions belong to A2's "another app asks" trigger |
| "Review inbox" (N2) and "Suggestions" (W1) | "Suggestions" everywhere; the Library's strip reads "3 suggestions to review" |
| "Merge PDFs" (T2) and "Merge documents" (W1) | "Merge documents" |
| X2 for list screens | X2 for every tool that changes a document; list screens (Expenses, Warranties, Sending, Trash) use X2's frame without the page canvas |

| Phase | Feature | Picks | Key work | Done when |
|---|---|---|---|---|
| **R.1 Foundations** (L) | The parts every later phase uses | X2, Y1, P2, W2 | Solid collapsed title bar with subtitle; quiet selected chips; 48 dp chips; `OsMenu`; dock paper fade; `ConfirmSheet`; `UndoHost` with 8 s ring and persisted pending delete; `OsWorkbench` (page canvas, glass options sheet, Advanced row, pinned action) and its list frame; states kit (skeleton, progress with numbers, done with next step, failed with reason and retry); `WorkLedger` over WorkManager tags | Design gallery shows every part in both themes, three glass tiers, RTL and 200 % font; process death during an undo window completes or cancels the delete |
| **R.2 Nothing lost by accident** (L) | One rule for deleting, one Trash for everything | Y1, Y2 | Generic `TrashItem` table with a restore handler per kind (documents, pages, camera sessions, rules and automations, keys, destinations, barcode history); all 22 destructive actions on the rule; overwrite tools get Undo backed by Versions; Inbox mode becomes Move to a folder after sending; Trash as one filtered list | Every row of the board's Y1 table passes a test; "Empty Trash" and "Delete forever" are the only confirms left for things that can come back |
| **R.3 One word for one thing** (M) | The glossary, applied, and the Advanced convention | W1, W2 | About 140 strings in 22 modules renamed; raw ids, tokens, file extensions and scores replaced by labels; British spelling; a unit test that fails on banned words in any `strings.xml`; the W2 table of what each screen hides behind Advanced | The glossary test is green; no banned word, raw id or `{token}` on a primary surface |
| **R.4 Four stops and Find** (L) | The shell | N2, P2 | `DockDestination` gains Find and Tools; the dock slims to 44 dp on scroll and never hides (replaces idea 11's tuck); four-stop rail; Find as a tab: search, recent searches, By month, Show a card, and matches for actions and settings (tool registry, `searchKeywords`); the work chip and its sheet; back control on Suggestions | Every top-level job is one tap from any tab; four stops fit at 320 dp and 200 % font; the work chip lists every running job with a real number |
| **R.5 The desk** (L) | The Library as a contact sheet of real pages | L2 | `firstLine` and `sourceApp` columns with a migration (first line hidden for sensitive documents); two-column stacks grouped by month; Continue on the newest stack; month in the solid bar and a month rail; the Library menu sheet (Import, Trash, From other apps, folders, Select, list view); skeleton stacks; outside files by display name; the same-name rule | Four documents readable on the first screen; 1,000-document library stays fluid; duplicates told apart without opening them |
| **R.6 Tools live on the document** (L) | Do more, ranked by document type | T2 | `DocumentAction.rank`; `DoMoreSheet` (top two as tiles, the rest, All tools, Advanced last); a document action for every tool that is hub-only today; the Tools stop's content (see the calls above); scan modes leave the hub; Organize pages folds into Page workbench; the Signature module wired into Fill and sign; tool labels unified with the document menu | Every one of the 58 tools is reachable in at most two taps from a document or the Tools stop; ranking table tested on the JVM |
| **R.7 One automation model** (L) | When this happens, do these steps | A2 | `Automation(trigger, conditions, steps, options)` with a migration from rules and recipes; triggers: scanned, imported, finished, schedule, I tap Run, another app asks (Tasker, MacroDroid, Automate); the sentence builder; one step list; preview, log with Undone; recipe JSON import and export kept | Every existing rule and recipe converts and still runs; PRD flow F2 passes |
| **R.8 The pages are the screen** (L) | The document view | D2 | Page pager with filmstrip; pull-up sheet with Text, Details (plain words, Advanced) and To do (proactive panels); grid toggle; floating bar Share, Edit, Text, Do more; selection bar with Delete always visible; cover-opens lands on page 1 | Edit, Delete and Rename each have one home; no raw enum id on screen; 300-page document scrolls without jank (device sign-off) |
| **R.9 Where to first** (M) | The share sheet | H2 | Recent apps tracked locally from the app's own shares; saved places from Destinations and profiles; per-place format and size; the personal-numbers check as one line or a step; Save to phone and Print; saved places through Sending | Two taps from a document to a saved place; no format chip row before the primary action |
| **R.10 Five modes** (M) | The camera | C1 | Carousel of Receipt, ID card, Document, Book, QR and barcode, then More modes (grouped, hold to pin); Camera settings sheet in three sections; 48 dp controls; "Now the backs" on the viewfinder; a first-run mode for R.12 | No camera control under 48 dp; every mode reachable in two taps |
| **R.11 The darkroom** (M) | Review, one page at a time | R2 | Swipe stack with the darkroom reveal; five filter chips; Adjust in Light, Paper and Clean-up tabs; "Use on all pages"; the summary page with name, folder, Add a page, Done; Share offered after saving | One Done saves; the page lift hands its pages to the stack |
| **R.12 Onboarding is the first scan** (M) | No slides | O2 | First launch opens the camera in first-run mode with calm guidance; the privacy promise appears with the first saved page; "Look around first" opens the Library; the empty Library explains how to turn the camera on | A new install reaches a saved first page in one permission prompt; a denied camera never strands the user |
| **R.13 Five rooms** (L) | Settings | S2 | The five groups and the row-by-row move table from the Settings plan; tiles with live status lines; group pages; search across every row with synonyms; Sheets and labels, Backup, Storage and the Sending list as their own screens | Search finds every setting by its name or a synonym; status lines never show stale state |
| **R.14 Every tool a workbench** (XL) | Quiet glass on every tool screen | X2 | Every document tool moved onto `OsWorkbench` with a live result on the page (before/after for Make smaller, the composed page for Images to PDF, and so on); list screens on the workbench frame; one header, one back pattern; real progress everywhere | No screen keeps a hand-built header or a "Working on it" line; previews stay smooth on the Lite tier (device sign-off) |
| **R.15 Fidelity and release** (M) | Proof | all | Screenshot goldens re-recorded; TalkBack and 200 % font pass on every changed screen; a fresh `/impeccable critique` | The critique scores at least 30/40 with no P1; every R device sign-off passed |

**Order for agents in their own worktrees.** R.1 → R.2 → R.3 run one after another, because they touch every module.
Then in parallel, one agent per lane: R.4 (shell, navigation, search), R.5 (library), R.9 (send-to), R.10 → R.11 →
R.12 (camera, editor, onboarding), R.7 (rules, recipes, automation). Then R.6 → R.8 (both in `feature/document`),
R.13 (settings sections across features, after R.7), and R.14 (every tool module, last). R.15 closes the milestone.

---

## 11. Milestone 8: Trust

**Outcome.** Legally meaningful signatures, real redaction, archival output and a private vault. **Release: v1.8.**

| Phase | Feature | Requirements | Key work | Done when |
|---|---|---|---|---|
| **8.1 Digital IDs and PAdES signing** (L) | Sign with a certificate in one flow | FR-SIG-006, 007 · spike **S2** | PKCS#12 import, KeyChain, self-signed generation, non-exportable keys; B-B/B-T/B-LT with an appearance builder; BouncyCastle CMS; TSA via the egress log | Corpus valid in Acrobat and EU DSS |
| **8.2 Certify and validate** (L) | Certification, sequential signing, validation panel, trust stores | FR-SIG-008, 009, 010, 012 · FR-REG-EU-002 | DocMDP/FieldMDP; validation with chain, revocation, timestamp, changes since signing; LOTL and system/user anchors; B-LTA | Verdicts match EU DSS on the reference corpus (PRD flow F5) |
| **8.3 In-person signing** (S) | Hand the phone to a signer safely | FR-SIG-011 | Screen pinning, signer-only fields, PIN to exit | The signer sees only their fields |
| **8.4 Redaction and sanitize** (L) | True redaction and metadata control | FR-PDF-018, 019 | Mark → review → apply over text, images and line art; search-and-redact with PII presets; sanitize and metadata editor | Redacted content unrecoverable by any tool in the corpus |
| **8.5 Compare and archival** (L) | Compare versions; PDF/A; court filing | FR-PDF-021, 023 · FR-CNV-012 | Word-level diff with synced scroll; PDF/A-2b and 3b writers; court-filing preset | Output passes veraPDF (PRD flow F6) |
| **8.6 Vault** (M) | A separately keyed private vault | FR-SEC-010, 011 · NFR-PRIV-004 · NFR-SEC-001 (L2) | Vault key, biometric, hidden from search/recents/widgets/provider/AI; crypto-shred | Vault content unreadable without authentication |

---

## 12. Milestone 9: Assistant

**Outcome.** Generative AI that is off by default, on device first, grounded, and behind a privacy firewall.
**Release: v1.9.**

| Phase | Feature | Requirements | Key work | Done when |
|---|---|---|---|---|
| **9.1 Gateway and firewall** (L) | AI settings, device tiers, providers, masking, sanitizer | FR-GEN-001, 002, 003 · NFR-AI-002, 003 · spike **S9** | `LlmGateway`; on-device runtime and model downloads; user-key cloud providers (Anthropic, Google, OpenAI-compatible, LAN); PII mask → call → restore; payload preview; hidden-content and injection sanitizer | Fresh install makes no LLM calls; the injection corpus can't trigger sends |
| **9.2 Summarize and ask** (L) | Summaries and grounded Q&A on a document | FR-GEN-004, 005, 006 | Cited key points; tap-to-source answers; "what do I need to do?" and "explain before you sign" with disclaimers | Every answer cites ≥ 1 location (PRD flow F10) |
| **9.3 Text actions and Spaces** (M) | Define/simplify/translate/proofread selections; ask across a folder | FR-GEN-007, 008 | Selection actions; collection-scoped retrieval | Answers cite documents in the space |
| **9.4 Voice notes** (M) | Searchable on-device transcription | FR-GEN-009 | On-device speech-to-text; transcripts indexed; also feeds 6.6 voice notes and 4.3 voice comments | Transcripts searchable |
| **9.5 Translated PDF** (L) | A translated PDF that keeps the layout | FR-CNV-014 | Bergamot (from 1.15) + re-typeset into original boxes using the layout model | Output is a saved, shareable PDF |

Cloud handwriting recognition (FR-OCR-010's opt-in part) is switched on in 9.1 through the gateway.

---

## 13. Milestone 10: Regional packs

Optional, community-driven packs delivered through the pack system. They can start any time after M6.

| Phase | Feature | Requirements | Done when |
|---|---|---|---|
| **10.1 India: exam photos and masking** (M) | Exam photo/signature tool with SSC, UPSC, IBPS, NEET, JEE, GATE and passport presets; Aadhaar/VID/PAN masking | FR-REG-IN-001, 002 | Outputs match each preset; first 8 digits and the QR are unreadable |
| **10.2 India: attestation, fonts and trust** (S) | Self-attestation preset, Indic typed signatures and stamps, CCA anchors | FR-REG-IN-003, 005 | Indic shaping correct in stamps |
| **10.3 India: GST** (L) | GSTIN/HSN/tax split extraction, signed e-invoice QR verification, Tally XML and Zoho Books export | FR-REG-IN-004 | Tally import succeeds on sample data |
| **10.4 EU: e-invoices and payment QR** (M) | View and validate ZUGFeRD/Factur-X/XRechnung; EPC and Swiss QR-bill | FR-REG-EU-001 | Validation matches the reference validators |

---

## 14. Milestones 11–15: v2 (P2)

Each P2 phase starts with a short design note or ADR. Phases marked **(backend)** need a decision that revisits
[ADR-0005](adr/0005-no-backend-v1.md); they choose a peer-to-peer or self-hosted design or are dropped by ADR.

### Milestone 11: Capture and imaging v2

| Phase | Feature | Requirements |
|---|---|---|
| 11.1 Network scanners | eSCL/AirScan discovery via mDNS, ADF and duplex | FR-CAP-034 |
| 11.2 Phone as a PC scanner | QR session, LAN only, auto-delete after transfer | FR-CAP-035 |
| 11.3 Video sweep and oversize | Flip-through video capture; poster and blueprint tile stitching | FR-CAP-033, 036 |
| 11.4 Smart capture extras | Paper-symbol routing into rules; gallery suggestions (opt-in); object counting | FR-CAP-037, 038, 041 |
| 11.5 Secure and verified capture | Lock-screen capture into a locked inbox; C2PA content credentials | FR-CAP-039, 040 |
| 11.6 Imaging and text extras | Old-photo restoration; edit scanned text with a matched font; math → LaTeX; barcode inventory → CSV | FR-EDT-021, 022 · FR-OCR-019, 020 |

### Milestone 12: Library and insight v2

| Phase | Feature | Requirements |
|---|---|---|
| 12.1 Life timelines and tables | Entity profiles and timelines; recurring bills and anomalies; cross-document tables and charts | FR-AI-019, 020, 021 |
| 12.2 Contracts and integrity | Contract key terms → reminders; tamper/fraud advisories; smart split of combined PDFs | FR-AI-022, 023, 024 |
| 12.3 Retention and offload | Retention schedules and compliance profiles; offload to cloud with on-demand download | FR-LIB-020, 021 · FR-REG-JP-001 · FR-REG-US-001 |
| 12.4 Teachers and wallets | Teacher batch; emergency documents widget, `.pkpass`, loyalty wallet | FR-LIB-022, 023 |
| 12.5 Shared vault and sync (backend) | Family vault and E2EE sync | FR-LIB-024 · FR-SEC-015 |

### Milestone 13: Assistant v2

| Phase | Feature | Requirements |
|---|---|---|
| 13.1 Ask the library | On-device RAG over the whole library | FR-GEN-010 |
| 13.2 Command bar | Natural language → shown plan → confirm → run, undoable | FR-GEN-011 |
| 13.3 Study and notes | Study pack (quizzes, flashcards, mind map, audio); handwritten notes → Markdown | FR-GEN-012, 013 |
| 13.4 AI review and rules | Multi-document comparison; AI reviewer writing real PDF comments; AI conditions in rules | FR-GEN-014, 015, 016 |

### Milestone 14: PDF and viewer v2

| Phase | Feature | Requirements |
|---|---|---|
| 14.1 Viewer extras | Presentation mode; magnifier mode; EPUB/MOBI/FB2/XPS/CBZ viewing; XFA via pdf.js | FR-VWR-019, 020, 021, 022 |
| 14.2 Measure and study markup | Measurement tools with calibration; ruler, LaTeX, note templates, layers, audio-synced ink | FR-ANN-014, 015 |
| 14.3 Advanced PDF tools | Split by text, poster tiling, page boxes, recolor, linearize, repair; certificate encryption | FR-PDF-024, 025 |
| 14.4 Forms v2 | Barcode fields, bulk fill from CSV; form submit with consent and egress logging | FR-FRM-009, 010 |
| 14.5 Conversions v2 | Office → PDF; ODF/RTF/SVG/CBZ/PS out, EML/MSG/DICOM in; PDF/UA with checker; PDF/X, QR stamping, e-invoice creation; archival metadata | FR-CNV-016, 017, 018, 019, 020 · NFR-A11Y-002 · FR-REG-EU-003 (e-invoice part) |
| 14.6 Signing v2 | E-seal, validation report export, audit trail; remote QES, national e-ID, PIV tokens and smart cards | FR-SIG-013, 015 · FR-REG-EU-003 (QES part) · FR-REG-IN-006 |

### Milestone 15: Connected and platform v2

| Phase | Feature | Requirements |
|---|---|---|
| 15.1 More destinations | Fax, Zapier/Make, accounting, LMS, Expensify | FR-SND-019 |
| 15.2 Watched folders and local API | SAF watched-folder automation; LAN REST/MCP endpoint (off by default, authenticated) | FR-WFL-005, 006 |
| 15.3 Autofill and Wear | Android Autofill service from scanned IDs; Wear OS remote shutter | FR-INT-007 · FR-UX-017 |
| 15.4 Remote parties (backend) | Request signatures from others; expiring share links | FR-SIG-014 · FR-SND-020 |

---

## 15. Milestone 16: Pro unlock

| Phase | Feature | Requirements |
|---|---|---|
| 16.1 Pro unlock | One-time purchase on Play only; F-Droid stays fully unlocked; never-gated list enforced by an architecture test; Pro marked before a task starts | PRD §14 |

---

## 16. Deferrals: where each one is closed

Every entry in [DEFERRALS.md](DEFERRALS.md) and every placeholder found in the MVP code.

| Deferral | Item | Closed in | How |
|---|---|---|---|
| §1 | Page detection weights (DocQuadNet on ORT) | **1.3** | ORT from source; licensed model; ML detector as default |
| §1 | Text recognition weights (PaddleOCR det/rec/cls) | **1.8** (Latin), **1.9** (other scripts) | S3 bake-off; bundled Latin; packs with real checksums |
| §1 | Barcode decoding (zxing-cpp native build) | **1.7** | zxing-cpp from source, JNI decoder |
| §1 | Learned enhancement (`ml_enhance`, which exists only in docs) | **1.6** (decision), **1.19** if deferred | Ship it if it beats `AutoEnhance`; otherwise build it as FR-EDT-013 |
| §1 | Page-orientation weights | **1.6** | Orientation classifier on ORT |
| §2 | Hand-written PDF writer instead of MuPDF; no CCITT G4 | **1.11** | MuPDF from source; G4 for bilevel; hand-written writer removed after its tests are ported |
| §2 | Prebuilt `fitz` AAR size | **1.11**, **1.26** | Slim from-source build; S8 size gate |
| §3 | FTS4 instead of FTS5 + trigram; 2,000-page substring bound | **1.10** | FTS5 tables by migration, queries outside Room's verifier |
| §4 | Robolectric fails on the JDK | **1.1** | Stay on JDK 24: upgrade or `--add-opens`; otherwise emulator lane. No JDK 21 |
| §5 | NFR-PERF-002/003/004 | **1.4**, **1.3**, **1.5/1.6** | Emulator traces in CI + device sign-off; gate at 1.26 |
| §5 | Golden-image and OCR eval harnesses | **1.1** (harness), **1.3/1.6/1.8** (gates) | Corpus track (§18) |
| §5 | Interop corpus (qpdf, pdf.js, Acrobat) | **1.11** | qpdf, pdf.js and mutool in CI; Acrobat as owner check |
| §5 | TalkBack sessions, blind tester | **1.4**, **1.26** | ATF in CI; tester session before ship |
| §5 | Camera S12, tap-to-focus, lens, warm handoff, shutter sound, haptics | **1.4** | Emulator smoke + device sign-off |
| §5 | Macrobenchmark baseline profiles | **1.26** | Baseline and Startup Profiles; macrobenchmark gates |
| §6 | Crop loupe | **1.5** | Region decode, 2.5× loupe |
| §6 | Rotate glyph | **1.5** | Own vector drawable |
| §6 | Export preset row in the share sheet | **1.11** | Preset row with predicted size |
| §6 | Language pack download UI | **1.9** | `INTERNET` + egress log + download/sideload UI |
| §6 | Search result page-jump | **1.10** | Scroll to page + word highlights |
| §6 | `scripts/new-module`, CI, Konsist, ktlint, screenshot tests, lint baseline | **1.1** | All built as Gradle tasks with a local `verifyAll` gate; lint runs with no baseline. The CI service itself comes later (input 2) |
| §7 | Build output in the git history | When the repository goes public (not a phase dependency) | Public repository from rewritten or squashed history; private repository unchanged |
| §9 | What M7 left out: 7.2 Self-hosted, the OAuth client ids, Evernote, AppFunctions, Notion's length limit, PDF documents shared as PDF only, and the rest of the list | **7.2**, **13.2**, **15.1**, **15.2**, owner input | As each row of [DEFERRALS §9](DEFERRALS.md#9-milestone-7-connected-2026-10-19) says |
| Code | `sample_placeholder` flag and library card; shell placeholder destination; tray placeholder icon | **1.1** | Removed |
| Design | Mona Sans not bundled; paper texture `null`; motion vocabulary missing; Settings lacks Scanning and Text recognition; gallery shows one glass tier | **1.2** | Quiet glass phase; fidelity check in every later UI phase |
| Code | `pending-` placeholder checksums and their acceptance rule | **1.9** | Real SHA-256s; rule deleted |
| Code | "OCR unavailable" path | **1.8** | Kept only for a script whose pack isn't installed |

---

## 17. P0 requirements: where each one is finished

The MVP built all 60 P0 requirements. Some ran on stand-ins, and some were never verified on real hardware. This
is where each one reaches its acceptance criterion for real.

| Phase | P0 requirements finished |
|---|---|
| 1.1 | FR-LIB-005, FR-LIB-006, FR-SEC-009, FR-UX-005 |
| 1.2 | FR-UX-001, FR-UX-018 |
| 1.3 | FR-CAP-002 |
| 1.4 | FR-CAP-003, 004, 005, 006, 007, 008, 009, 010, 011 · FR-UX-004 |
| 1.5 | FR-EDT-001, 002, 008 · FR-UX-002 |
| 1.6 | FR-EDT-003, 004, 005, 006, 007 |
| 1.7 | FR-CAP-013, 014, 015, 016, 017, 019 · FR-LIB-001 |
| 1.8 | FR-OCR-001, 005, 006 · FR-CNV-004 · FR-LIB-008 |
| 1.9 | FR-OCR-002, 003 · FR-SEC-002, 003, 008 |
| 1.10 | FR-OCR-007 · FR-LIB-007 |
| 1.11 | FR-PDF-005, 008 · FR-SND-001, 002, 004 · FR-CNV-003, 005 · FR-OCR-004 · FR-UX-003 |
| 1.25 | FR-UX-011 |
| 1.26 | FR-SEC-001, 007 · FR-UX-006, 009, 010 |

Total: 60.

---

## 18. Parallel tracks

| Track | Starts | Delivers | Feeds |
|---|---|---|---|
| **Eval corpora** | Phase 1.1 | Photographs of the owner's own documents taken with any phone (no device connection needed), public-domain and synthetic material, and public datasets whose licenses allow evaluation (checked per dataset). Labelled quads per mode, OCR transcriptions per script, orientation, filter "Auto" labels, tables, MRZ, receipts, books | 1.3–1.22, then every AI phase |
| **Model licensing** | Phase 1.1 | A register of every model: source, license, training-data license, `foss` eligibility (NFR-LEGAL-002) | Every model phase |
| **Detector fine-tune** | After 1.3's baseline | In-house fine-tune if the baseline misses 95 % | 1.3 gate, 1.7, 1.18 |
| **Design review** | Every UI phase | The fidelity report from Phase 1.2 compares screenshots with the approved artboards and the DesignSystem board. New screens are not drawn first; they follow the closest approved artboard | All |
| **OAuth verification** | During M1 | Google and Microsoft app verification started early | 2.4, 7.1 |
| **Docs** | Every phase | ARD/ADR updates, DEFERRALS.md kept current, PRD §13 kept in sync with this plan | All |

---

## 19. Inputs needed

| # | Input | Needed by | Recommendation |
|---|---|---|---|
| 1 | ~~Application ID and SPDX identifier~~ | — | **Resolved 2026-10-07:** `AGPL-3.0-or-later`; application ID `app.openscanner` (already in the build) |
| 2 | When to set up CI, and where it runs | When the owner schedules it | **Decided 2026-10-07: CI comes later.** Until then `verifyAll` and the emulator lane run locally before every merge. Recommendation when it comes: a self-hosted runner on the build machine |
| 3 | ~~Public host for model packs~~ | — | **Resolved 2026-10-07:** the repository will be made public later and nothing depends on it now; packs download from upstream URLs with pinned checksums (Phase 1.9) |
| 4 | ~~A physical phone for device sign-off~~ | — | **Resolved 2026-10-07:** the owner's phone. A 3 GB device (or Firebase Test Lab) is still needed only for the Lite-tier sign-off in 1.24 |
| 5 | Translation platform (PRD open question 11) | 1.26 | Hosted Weblate (libre plan) |
| 6 | History rewrite vs squashed import | When the owner makes the repository public | Squashed import into a fresh public repository |
| 7 | Default TSA list and trust anchors (PRD open questions 7–8) | 8.1 | User-configured TSA plus a short list of free public TSAs; EU LOTL + system |
| 8 | `play` accelerators legal opinion (PRD open question 4; NFR-LEGAL-003) | Before any proprietary engine | Keep `play` OSS-only until reviewed |
