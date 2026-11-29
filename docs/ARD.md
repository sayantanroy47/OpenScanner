# OpenScanner: Architecture Requirements & Design (ARD)

| | |
|---|---|
| **Status** | Draft v0.2: tech-stack decisions of 2026-10-06 recorded (ADR-0008 to ADR-0013, pinned versions in §17.1) |
| **Date** | 2026-10-06 |
| **Owner** | @sayantanroy47 |
| **License** | AGPL-3.0 |
| **Related** | [PRD](PRD.md) · [ADRs](adr/README.md) · [Research](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/research/2026-10-market-and-user-research.md) · [Tech-stack research](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/research/reports/Android%20scanner%20MVP%20tech%20stack.md) |

---

## 1. Purpose and scope

This document defines the architecture of the OpenScanner Android app: the drivers (quality
attributes and constraints), the structure (modules, layers, data), the runtime behaviour (pipelines,
jobs, flows) and the cross-cutting concerns (security, performance, testing, delivery, licensing).
It satisfies the requirements in the [PRD](PRD.md); requirement IDs (`FR-*`, `NFR-*`) refer to it.
Individual decisions are recorded as [ADRs](adr/README.md).

**Release scope.** v1.0 is the scanner-only MVP (PRD §13): capture, one review screen for crop and
enhance, OCR with full-text search, and save/share with "Fit under X" size presets. This document also
describes the architecture for later releases, so that v1.0 leaves the right seams. Content that applies
only from v1.1 onwards is marked **(v1.1+)**.

Out of scope: a server backend (see [ADR-0005](adr/0005-no-backend-v1.md)), iOS, desktop.

---

## 2. Architectural drivers

### 2.1 Key functional drivers
| Driver | PRD refs | Architectural impact |
|---|---|---|
| Real-time capture with live detection and auto-capture | FR-CAP-* | Native imaging + ONNX Runtime on the CPU on a frame-dropping analysis pipeline; detector at 10–15 Hz with tracking between passes ([ADR-0009](adr/0009-onnx-runtime-ml.md), [ADR-0012](adr/0012-camera-capture-pipeline.md)) |
| Non-destructive editing of scans | FR-EDT-007 | Original + recipe model, render caches, export-time composition ([ADR-0004](adr/0004-non-destructive-scan-model.md)) |
| Searchable scan PDFs | FR-OCR-004, FR-CNV-005 | MuPDF writes scan PDFs from v1.0: JPEG passthrough, CCITT G4, invisible text layer ([ADR-0002](adr/0002-mupdf-pdf-engine.md)) |
| Full PDF toolkit incl. forms, redaction, PAdES (v1.1+) | FR-VWR/PDF/FRM/SIG-* | MuPDF native engine with an engine-actor concurrency model ([ADR-0002](adr/0002-mupdf-pdf-engine.md)) |
| OCR and full-text search; classification, extraction, semantic search (v1.1+) | FR-OCR/AI-* | Pluggable engines, background job graph, Room 3 FTS5 index; vector index (v1.1+) ([ADR-0003](adr/0003-oss-first-ml-engines.md), [ADR-0010](adr/0010-room3-fts5-search.md)) |
| Share and save; one-tap Send-To and many destinations (v1.1+) | FR-SND-* | Export pipeline; destination plugin SPI + durable upload queue (v1.1+) |
| "Fit under X" size presets | FR-PDF-005, FR-REG-IN-001 | Size-predicting export optimizer shared by share and save; upload and scan-for-result reuse it (v1.1+) |
| Scan-for-result and automation API (v1.1+) | FR-INT-002, FR-WFL-004 | Exported, permission-guarded entry points returning content URIs |
| Rules, recipes, automation (v1.1+) | FR-WFL-* | Declarative rules engine and recipe runner on the job infrastructure |
| Trust-first AI (review inbox, grounding) (v1.1+) | FR-AI-002, NFR-AI-* | Suggestion store + validators between engines and the document model |
| Hybrid generative AI (v1.1+) | FR-GEN-* | `LlmGateway` with device tiers, privacy firewall and injection sanitizer |
| Vault, app lock, encrypted secrets (v1.1+) | FR-SEC-* | Key hierarchy on Keystore + Tink + SQLCipher, deferred from v1.0 ([ADR-0007](adr/0007-tink-keystore-crypto.md)) |

### 2.2 Quality attributes (prioritized)
| # | Attribute | Scenario (stimulus → measurable response) |
|---|---|---|
| Q1 | **Performance** | On a mid-range reference device (Pixel 6a / Galaxy A55 class): cold start → interactive home < 500 ms; Scan orb → camera preview < 700 ms from a warm process (widget and tile from v1.1); detection overlay ≥ 24 fps (detector at 10–15 Hz with tracking); shutter → cropped preview < 400 ms; filter switch < 100 ms; 500-page PDF first page < 300 ms (v1.1+); ≥ 99 % jank-free frames. |
| Q2 | **Privacy** | Fresh install, core flows exercised → **0** network requests. Every egress afterwards is user-initiated or user-configured and recorded in the egress log. |
| Q3 | **Data safety** | Process killed mid-save or mid-capture → no corrupted documents and no lost captured pages; worst case is a recoverable draft. |
| Q4 | **Security** | (v1.1+, when these assets exist) Lost device, attacker without the screen lock → vault, signatures, tokens and digital IDs unreadable. Malicious PDF → no code execution outside the parsing sandbox; the app keeps running. |
| Q5 | **Modifiability** | Adding a new destination, OCR engine, filter or capture mode touches one module plus DI wiring, with no changes to feature modules. |
| Q6 | **Portability** | Runs on minSdk 26 → latest, arm64/armv7/x86_64, phones/foldables/tablets/ChromeOS. ML runs on the CPU, so no GPU/NPU delegate is needed; degrades gracefully without AGSL (API 33) or backdrop blur (API 31). |
| Q7 | **Licensing compliance** | `foss` build contains only OSI-compatible code and models (CI-enforced). AGPL obligations met. |
| Q8 | **Testability** | Engines run in JVM/instrumented tests with fixtures; imaging has golden-image tests; perf gates run in CI. |

### 2.3 Constraints
- **C1** Android only. Kotlin + Compose ([ADR-0001](adr/0001-kotlin-compose-nav3-udf.md)).
- **C2** AGPL-3.0, MuPDF engine, which writes scan PDFs from v1.0 ([ADR-0002](adr/0002-mupdf-pdf-engine.md)).
- **C3** No backend in v1 ([ADR-0005](adr/0005-no-backend-v1.md)).
- **C4** `foss` flavor has no proprietary dependencies ([ADR-0006](adr/0006-foss-and-play-flavors.md)).
- **C5** Google Play policy: no broad storage permission (Photo Picker + SAF only), typed foreground
  services, `drive.file` scope (no restricted-scope security assessment).
- **C6** Small team: prefer boring, well-supported libraries; build only what differentiates the product.

### 2.4 Assumptions
- Reference devices have ≥ 4 GB RAM; the minimum supported device has 3 GB.
- Users accept on-demand downloads for large models and language packs.
- Cloud providers' public APIs (Drive v3, Microsoft Graph, Dropbox v2, Box v2, WebDAV, S3) stay stable.

---

## 3. System context (C4 level 1)

```mermaid
flowchart LR
    user(("User"))
    app["OpenScanner<br/>Android app"]
    otherApps["Other Android apps<br/>(share, open-with, file pickers)"]
    clouds["User's cloud & servers (v1.1+)<br/>Drive · OneDrive · Dropbox · Box<br/>WebDAV/Nextcloud · SFTP · SMB · S3"]
    tsa["Timestamp authorities (RFC 3161)<br/>OCSP / CRL responders (v1.1+)"]
    llm["Opt-in LLM provider (v1.1+)<br/>(user's own key or LAN endpoint)"]
    models["Model & language-pack hosting<br/>GitHub Releases (both flavors)<br/>Play Asset Delivery optional"]
    printers["Printers (Android print)<br/>network scanners, eSCL (v1.1+)"]

    user -- "scans, edits, signs, shares" --> app
    otherApps -- "share-to / VIEW intents" --> app
    app -- "SAF / DocumentsProvider / share sheet" --> otherApps
    app -- "uploads, backups (user-configured)" --> clouds
    app -- "timestamp & revocation (when signing / validating)" --> tsa
    app -- "prompts (opt-in, logged)" --> llm
    app -- "on-demand downloads (logged)" --> models
    app -- "print / scan" --> printers
```

There is no OpenScanner server. Every outbound edge is user-initiated or user-configured, and each one
is written to the **egress log** (FR-SEC-003).

---

## 4. Container view (C4 level 2): inside the app process

```mermaid
flowchart TB
    subgraph UI["Presentation (Compose, single Activity)"]
        screens["Feature screens<br/>camera · review · library · search · share · settings<br/>viewer · pdf tools · sign (v1.1+)"]
        widgets["Launcher shortcut<br/>Glance widgets · QS tile (v1.1+)"]
    end
    subgraph Domain["Domain"]
        usecases["Use cases / interactors"]
        rules["Rules engine (v1.1+)"]
        jobs["Job orchestrator (WorkManager)"]
    end
    subgraph Data["Data"]
        repos["Repositories"]
        db[("Room 3 DB<br/>(bundled SQLite: FTS5, vectors v1.1+)")]
        vaultdb[("Vault DB<br/>SQLCipher (v1.1+)")]
        files[("App-specific files<br/>originals · renders · PDFs · caches")]
        prefs[("Typed DataStore")]
        secrets["Secrets store<br/>(Tink + Keystore, v1.1+)"]
    end
    subgraph Engines["Engines (no UI deps)"]
        imaging["engine:imaging<br/>C++ / OpenCV + KleidiCV / ONNX Runtime"]
        pdf["engine:pdf<br/>MuPDF (JNI): scan-PDF writer in v1.0"]
        ocr["engine:ocr<br/>PP-OCR on ONNX Runtime / Tesseract"]
        ai["engine:ai (v1.1+)<br/>classify · extract · embed · LlmGateway"]
        signing["engine:signing (v1.1+)<br/>BouncyCastle PAdES"]
        office["engine:office (v1.1+)<br/>OOXML writer"]
    end
    subgraph Out["Outbound adapters"]
        dest["destinations:* (v1.1+)<br/>(plugin SPI)"]
        provider["DocumentsProvider (v1.1+)<br/>(expose library)"]
    end

    screens --> usecases
    widgets --> usecases
    usecases --> repos
    usecases --> Engines
    jobs --> Engines
    jobs --> repos
    rules --> usecases
    repos --> db
    repos --> vaultdb
    repos --> files
    repos --> prefs
    repos --> secrets
    jobs --> dest
    provider --> repos
```

---

## 5. Module structure and layering

### 5.1 Modules

| Group | Module | Responsibility |
|---|---|---|
| App | `app` | Activity, Navigation 3 graph, DI root (Metro dependency graph, [ADR-0008](adr/0008-metro-di.md)), flavor wiring, launcher-shortcut entry point; widgets and tile (v1.1+) |
| Core | `core:model` | Pure Kotlin domain models (Document, Page, Recipe, Tag, Rule…) |
| | `core:common` | Dispatchers, Result types, logging, time, utilities |
| | `core:designsystem` | "Quiet glass" tokens (Saffron accent, bundled Mona Sans, paper texture), Material 3 1.4 components, `GlassSurface` (Haze, three tiers, [ADR-0011](adr/0011-haze-glass-tiers.md)), motion and haptics specs, icons |
| | `core:ui` | Shared composables (page thumbnail, document card, empty states, undo snackbar host) |
| | `core:database` | Room 3 DB (`androidx.room3`) on `BundledSQLiteDriver`, DAOs, `@Fts5` tables, migrations; vector tables (v1.1+) ([ADR-0010](adr/0010-room3-fts5-search.md)) |
| | `core:datastore` | Typed DataStore with kotlinx.serialization (settings) |
| | `core:data` | Repositories (single source of truth), file store, export cache |
| | `core:domain` | Use cases, job definitions; rules engine (v1.1+) |
| | `core:security` | Egress log (v1.0); key hierarchy, Tink wrappers, app lock, vault crypto (v1.1+, deferred from v1.0 by [ADR-0007](adr/0007-tink-keystore-crypto.md)) |
| | `core:testing` | Fakes, fixtures, test rules, golden-image utils |
| Engines | `engine:imaging` | Native C++ (OpenCV 4.14 slim with the KleidiCV HAL, NEON) + ONNX Runtime ([ADR-0009](adr/0009-onnx-runtime-ml.md)): detection, tracking, warp, filters, page orientation, zxing-cpp codes; dewarp and enhance (v1.1+) |
| | `engine:pdf` | MuPDF build + Kotlin façade. v1.0: scan-PDF writer behind `PdfExporter`. v1.1+: render, text, annots, forms, redact, pages, save |
| | `engine:ocr` | `OcrEngine` + PP-OCR (on ONNX Runtime) and Tesseract impls, reading order; `LayoutEngine`/`TableEngine` (v1.1+) |
| | `engine:ai` | (v1.1+) Classifier, extractors, embedder, translator, `LlmGateway`, model registry/store |
| | `engine:signing` | (v1.1+) Digital-ID store, PKCS7 signer/verifier (BouncyCastle), TSA/OCSP/CRL clients |
| | `engine:office` | (v1.1+) DOCX/XLSX/PPTX/HTML/Markdown/EPUB writers from our layout model |
| | `core:presets` | Versioned **data packs** (no app release needed): portal/exam size presets, ID-photo specs, document-type and PII patterns, trust-list sources, naming templates |
| Features | v1.0: `feature:camera`, `feature:editor` (the single review screen: crop, filters, rotate), `feature:library`, `feature:search`, `feature:sendto` (share and save; destinations v1.1+), `feature:settings`, `feature:onboarding`. v1.1+: `feature:inbox` (AI suggestions review), `feature:viewer`, `feature:pdftools`, `feature:forms`, `feature:sign`, `feature:automation` (rules, recipes), `feature:assistant` (GEN), `feature:phototools` (exam/ID photo, masking), `feature:vault` | One user-facing area each: screens + ViewModels |
| Entry points | (v1.1+) `app` intent handlers: share target, VIEW, scan-for-result (`GET_CONTENT`, `IMAGE_CAPTURE`, `SCAN`), automation API; `contract` library | See §13.6. `contract` is a tiny AAR so any app can call the scanner. Proposed license: Apache-2.0 (it contains no AGPL code) |
| Destinations | (v1.1+) `destinations:api` + `destinations:{saf,gdrive,onedrive,dropbox,box,webdav,sftp,smb,s3,email,…}` | Destination SPI and implementations |
| Flavor | `src/foss`, `src/play` source sets | Flavor-specific bindings ([ADR-0006](adr/0006-foss-and-play-flavors.md)). In v1.0 `play` adds only Play integrations; both flavors ship the same engines ([ADR-0009](adr/0009-onnx-runtime-ml.md)) |
| Build | `build-logic` | Gradle convention plugins (android-library, feature, engine-native, compose, metro, room, test) on AGP 9 built-in Kotlin; KSP only in `core:database` ([ADR-0013](adr/0013-toolchain-sdk-native-builds.md)) |
| Perf | `benchmarks`, `baselineprofile` | Macrobenchmark + Baseline/Startup profile generation |

### 5.2 Dependency rules (enforced by a module-graph check in CI)

```mermaid
flowchart TD
    app --> feature
    app --> destinations
    feature --> coreDomain["core:domain"]
    feature --> coreUi["core:ui / designsystem"]
    coreDomain --> coreData["core:data"]
    coreDomain --> engines["engine:*"]
    coreData --> coreDb["core:database / datastore / security"]
    destinations --> destApi["destinations:api"]
    coreDomain --> destApi
    engines --> coreModel["core:model / common"]
    coreData --> coreModel
```

1. `feature:*` modules never depend on each other. Cross-feature navigation goes through `app` (Nav 3 keys in `core:model`).
2. `engine:*` modules have **no Android UI dependencies** and no dependency on `core:data`. They are pure
   capabilities (input → output) so they can be tested in isolation.
3. Only `core:data` touches storage. Only `core:security` touches keys.
4. Destination implementations depend only on `destinations:api` (+ `core:common`). They are discovered
   via Metro multibindings (as are capture modes, filters and OCR engines).
5. Flavor-specific implementations are bound in flavor DI modules. Feature code sees interfaces only.

---

## 6. Presentation architecture

- **Single Activity**, Compose UI, **Navigation 3** (1.2): the back stack is a `SnapshotStateList` of
  serializable keys, persisted with `rememberSaveable`. Per-entry ViewModels come from
  `lifecycle-viewmodel-navigation3`. The Scan orb and the launcher shortcut start with a back stack of
  `[Camera]`, so nothing else composes on the way to the viewfinder. Scenes provide list-detail and
  supporting-pane layouts on medium/expanded windows (`material3-adaptive`, M2 phase 2.5). Predictive back is
  wired for every destination.
- **UDF per screen:** `ViewModel` exposes `StateFlow<UiState>` (immutable, `@Immutable`/`@Stable`),
  accepts `onAction(Action)`, and emits one-shot `Effect`s via a `Channel`. Long work never runs in
  ViewModels: they call use cases that enqueue jobs or call engines on background dispatchers.
- **Design system** (`core:designsystem`), "Quiet glass" (PRD §12): color, type, shape and elevation
  tokens (Saffron accent; warm graphite dark and warm off-white light themes that follow the system
  setting; Mona Sans bundled as a variable font in both flavors, with no Play services font provider);
  Material 3 1.4.0 components, with Expressive used only through a narrow `@OptIn` for `MotionScheme`; a
  **motion spec** (spring parameters per interaction class, in a small `MotionTokens` object); a
  **haptics spec** (capture, edge snap, page drop, success, error) through Compose `HapticFeedbackType`.
- **Glass** ([ADR-0011](adr/0011-haze-glass-tiers.md)): Haze 2.0.1 (`haze-blur`) behind an in-house
  `GlassSurface`, on at most 3–4 floating surfaces (dock, Scan orb, resume card, camera controls). Three
  tiers: **full** (API 33+), **reduced** (API 31–32, or the user's Glass setting) and **frosted** (tint + baked grain + rim, no
  blur) for older devices, battery saver, reduced transparency and 3 GB devices. The camera controls
  always use the frosted tier over the live viewfinder. No refraction.
- **Paper:** one static, pre-baked tileable texture per theme, drawn once in `drawWithCache` on its own
  layer. It never animates.
- **Shared-element transitions:** thumbnail → editor → viewer use `SharedTransitionLayout` with stable keys (`page/{id}`).
- **Image loading:** Coil 3 (`coil-compose`, no network artifacts) with a custom `Fetcher` keyed on page
  ID and recipe revision; PDF page thumbnails backed by `engine:pdf` (v1.1+). Coil bitmaps are
  display-only (hardware bitmaps); the imaging pipeline decodes its own. A memory cache sized by device
  class.
- **Compose performance rules:** stable UI models only; `key`/`contentType` on every lazy list; no
  allocation-heavy work in composition; `derivedStateOf` for scroll-derived state; continuous animations
  run in the draw phase only; animate glass tint alpha, never `graphicsLayer` alpha on a glass subtree,
  and never the blur radius. Baseline Profiles cover the startup, library scroll, camera and review
  journeys (viewer from v1.1).
- **Accessibility:** semantics on every custom control (crop handles, canvas tools), traversal order,
  ≥ 48 dp targets, support for 200 % font scale, and screenshot tests at a large font scale and in RTL.

---

## 7. Domain model and data

### 7.1 Two document kinds ([ADR-0004](adr/0004-non-destructive-scan-model.md))
- **Scan document:** ordered pages; each page = immutable original + edit recipe + disposable caches.
  PDF and other formats are composed at export time.
- **PDF document:** a PDF file edited through MuPDF with incremental saves and version snapshots.

### 7.2 Entity–relationship model

```mermaid
erDiagram
    FOLDER ||--o{ FOLDER : contains
    FOLDER ||--o{ DOCUMENT : contains
    DOCUMENT ||--o{ PAGE : has
    DOCUMENT ||--o{ DOCUMENT_TAG : tagged
    TAG ||--o{ DOCUMENT_TAG : applies
    DOCUMENT ||--o{ EXTRACTED_FIELD : has
    DOCUMENT ||--o{ SUGGESTION : proposes
    DOCUMENT ||--o{ REMINDER : has
    DOCUMENT ||--o{ VERSION : snapshots
    DOCUMENT ||--o{ UPLOAD_JOB : uploads
    DESTINATION ||--o{ UPLOAD_JOB : targets
    PAGE ||--o| OCR_RESULT : has
    PAGE ||--o{ TEXT_CHUNK : indexed_as
    RULE }o--o{ DESTINATION : may_use

    DOCUMENT {
        string id PK
        string kind "SCAN or PDF"
        string title
        string folderId FK
        string docType
        float typeConfidence
        int pageCount
        long sizeBytes
        bool pinned
        string color
        string sourceMode
        string processingState
        long createdAt
        long updatedAt
        long trashedAt
    }
    PAGE {
        string id PK
        string documentId FK
        int index
        string originalPath
        string recipeJson
        int recipeVersion
        string engineVersion
        string renderPath
        string thumbPath
        int width
        int height
    }
    OCR_RESULT {
        string pageId PK
        string engine
        string lang
        string resultPath "words + boxes JSON"
        float meanConfidence
        bool userEdited
    }
    TAG {
        string id PK
        string name
        string color
    }
    DOCUMENT_TAG {
        string documentId FK
        string tagId FK
        string source "USER, AI or RULE"
    }
    EXTRACTED_FIELD {
        string id PK
        string documentId FK
        string key
        string value
        float confidence
        string pageId
        string bbox
    }
    RULE {
        string id PK
        string name
        bool enabled
        int ord
        string conditionsJson
        string actionsJson
    }
    DESTINATION {
        string id PK
        string type
        string name
        string configJson
        string credentialRef
    }
    UPLOAD_JOB {
        string id PK
        string documentId FK
        string destinationId FK
        string exportSpecHash
        string status
        int attempts
        string remoteRef
        string lastError
    }
    VERSION {
        string id PK
        string documentId FK
        string path
        string reason
        long createdAt
    }
    REMINDER {
        string id PK
        string documentId FK
        long dueAt
        string kind
    }
    SUGGESTION {
        string id PK
        string documentId FK
        string target "type, tag, folder, name, field, reminder"
        string proposedValue
        float confidence
        string source "engine + version"
        string evidencePageId
        string evidenceBbox
        string validator "checksum / arithmetic / none"
        string status "PENDING, ACCEPTED, REJECTED, AUTO_APPLIED"
    }
    TEXT_CHUNK {
        string id PK
        string pageId FK
        string text
        blob embedding
    }
```

The diagram shows the full model. v1.0 uses `DOCUMENT`, `PAGE`, `OCR_RESULT`, `VERSION` (snapshots
before destructive operations, FR-PDF-008) and the FTS tables (§7.6). Folders, tags, extracted fields,
suggestions, reminders, uploads, rules and text chunks arrive with their features (v1.1+).

Other tables:
- `folder` (v1.1+)
- `signature_asset` (v1.1+): encrypted file ref; kind = signature / initials / stamp
- `digital_id` (v1.1+): alias; source = PKCS12 / KEYCHAIN / SELF; subject; notAfter; keystore alias
- `egress_log`: ts, category, endpoint host, bytes, documentId?
- `search_history`; `rule_log` (v1.1+)
- `export_preset`: "Fit under X", portal and court presets; user presets plus ones from `core:presets`
- P1 tables:
  - `correspondent`
  - `custom_field_def` / `custom_field_value`
  - `person` (people and assets) + `document_person`
  - `document_link` (related documents)
  - `recipe` (PDF tool chains)
  - `kit` (application kits)
  - `classifier_example` (on-device personalization)

The vault (v1.1+) has its own SQLCipher DB with the same schema subset plus its own FTS index.

**Suggestion lifecycle (FR-AI-002, NFR-AI-001) (v1.1+):**
1. Every AI output is first written as a `SUGGESTION` with its evidence (page + bbox) and its validator
   result.
2. It is applied automatically only if confidence ≥ the per-target threshold **and** it passed its
   validator (where one exists). It is then marked `AUTO_APPLIED`, and that is undoable.
3. Everything else waits in the review inbox.
4. Accepting or rejecting a suggestion feeds `classifier_example` for on-device learning.

### 7.3 Storage layout (app-specific internal storage)
```
files/
  docs/{docId}/
    pages/{pageId}/original.jpg      # immutable capture (or imported image)
    pages/{pageId}/render_v{n}.webp  # cache, keyed by recipe hash + engineVersion
    pages/{pageId}/thumb.webp        # cache
    pages/{pageId}/ocr.json          # words, lines, blocks, boxes, confidences
    document.pdf                     # PDF-kind documents only
    versions/{versionId}.pdf|json    # snapshots
  vault/…                            # (v1.1+) same layout, StreamingAead-encrypted
cache/
  export/{specHash}.{pdf|zip|docx…}  # disposable export artifacts
  tiles/…                            # (v1.1+) PDF tile cache
```
Documents never live in shared storage. Sharing uses `FileProvider` content URIs with temporary grants;
saving outside uses SAF.

### 7.4 Edit recipe (non-destructive)
```json
{
  "recipeVersion": 1,
  "quad": [[0.031,0.044],[0.962,0.038],[0.975,0.951],[0.022,0.960]],
  "rotation": 90,
  "pageSize": {"preset": "A4", "fit": "contain", "marginMm": 0},
  "filter": {"id": "magic_color", "strength": 0.8},
  "adjust": {"brightness": 0.05, "contrast": 0.1, "detail": 0.2},
  "cleanup": [{"op": "shadow_removal"}, {"op": "erase", "mask": "masks/m1.png"}],
  "annotations": "annots.json"
}
```
- Render cache key = `sha256(recipe ‖ originalHash ‖ engineVersion)`. Bumping a filter algorithm bumps
  `engineVersion`, which invalidates caches lazily.
- Preview rendering (GPU/AGSL, downscaled) and export rendering (native, full-res) must match within a
  perceptual threshold; golden tests enforce it (spike S7).

### 7.5 Persistence safety
- All file writes are atomic: write `*.tmp` → `fsync` → `rename`. DB rows reference files only after the rename.
- Capture persists the original **before** any processing. Unfinished capture sessions are saved as draft
  documents and offered for recovery on next launch.
- (v1.1+) Saves of PDF-kind documents are incremental by default (required for signed documents). Full
  rewrites (compress, garbage collect) write to temp and atomically replace, keeping the previous version
  as a snapshot. v1.0 only writes new scan PDFs, through the same temp → `fsync` → `rename` path.
- A startup recovery task (deferred, low priority) reconciles orphan files and rows.

### 7.6 Search
Decided in [ADR-0010](adr/0010-room3-fts5-search.md).
- **Room 3.0.3** (`androidx.room3`: KSP-only, coroutine-only) on **`BundledSQLiteDriver`** from
  `androidx.sqlite:sqlite-bundled` 2.7.1. The bundled SQLite gives one SQLite version, with FTS5 compiled
  in, on all API levels. A test asserts `sqlite_version()` and `pragma compile_options`, because the
  released artifact's SQLite version isn't documented (spike S5).
- **Built as** (M1 1.10): `page_text` is a Room entity; the two FTS5 tables are external-content tables over it, created
  by `SearchSchema` (raw SQL, because Room cannot verify the tokenizers at build time) and fed by triggers. Queries that
  name them carry `@SkipQueryVerification` and are run against the shipped SQLite by `SearchDaoDeviceTest`. Index size:
  26.8 MB for 9.7 MB of text on 10,000 pages ([database.md section 6](database.md)).
- **Two FTS5 tables:**
  - **Words:** `unicode61 remove_diacritics 2` (the only mode that removes all Latin diacritics) with
    prefix indexes, ranked with `bm25()`, for word and prefix search.
  - **Substrings:** the `trigram` tokenizer (`TOKENIZER_TRIGRAM`) for partial-word and CJK matching.
    Trigram can't match fewer than three characters, and with `remove_diacritics=1` it loses
    index-accelerated `LIKE`/`GLOB`.
- One- and two-character CJK queries fall back to a `LIKE` scan. If that misses the 150 ms budget, a
  tokenizer is loaded through `BundledSQLiteDriver.addExtension` (Signal's AGPL FTS5 tokenizer is
  license-compatible).
- FTS rows: `(documentId, pageId, title, tags, text)`; tags from v1.1. Snippets and highlight offsets map
  back to word boxes for on-image hit highlighting. Edited OCR text updates the index (FR-OCR-006).
- **Vectors** (semantic search, v1.1+): page/paragraph chunks embedded on-device. Preferred: the
  `sqlite-vec` extension (0.1.9, pre-1.0) loaded through the same `addExtension` hook. Fallback: a
  brute-force native (NEON) cosine scan over a memory-mapped float16 matrix, which is fast enough for
  100 k chunks.

### 7.7 Settings
- **Typed DataStore 1.2.1** with a kotlinx.serialization serializer in `core:datastore`. Proto DataStore
  is not used, which avoids the protobuf plugin and runtime ([ADR-0010](adr/0010-room3-fts5-search.md)).

---

## 8. Capture and imaging pipeline

Decided in [ADR-0012](adr/0012-camera-capture-pipeline.md) (camera and detection) and
[ADR-0009](adr/0009-onnx-runtime-ml.md) (ML runtime).

```mermaid
sequenceDiagram
    autonumber
    participant Cam as CameraX 1.6 (Camera2 facade)
    participant An as Analyzer (bg executor)
    participant Det as engine:imaging (native + ONNX Runtime)
    participant VM as CameraViewModel
    participant St as core:data FileStore
    participant Jobs as Job orchestrator

    Cam->>An: YUV frame (640x480–960x720, KEEP_ONLY_LATEST, sensor orientation)
    An->>Det: track(frame) on every frame (LK optical flow), Y plane by direct buffer
    An->>Det: detectQuad(frame) at 10–15 Hz (ORT, CPU)
    Det-->>An: quad (8 floats, rotated) + confidence + sharpness + glare
    An->>VM: One-Euro-smoothed quad, stability state
    VM-->>VM: overlay at display rate, stable ≥ N ms & sharp & focused → auto-capture
    VM->>Cam: takePicture (MINIMIZE_LATENCY, ZSL only if supported)
    VM->>Det: warp last analysis frame with last stable quad
    Det-->>VM: cropped preview (under 400 ms)
    Cam-->>VM: full-res JPEG
    VM->>St: persist original (atomic) + page row (draft)
    VM->>Det: re-fit quad on the full-res still (shared ViewPort)
    Det-->>VM: crop from the full-res still replaces the preview
    VM->>Jobs: enqueue render(full-res) → OCR → index (classify v1.1+)
```

- **Camera:** CameraX 1.6.2 behind one internal Camera2 facade (CameraX 1.7 deprecates today's
  `Camera2Interop`). Exactly three use cases in a `UseCaseGroup` with a shared `ViewPort`: Preview (PRIV,
  up to 1080p), ImageAnalysis (YUV_420_888, 640x480–960x720, `KEEP_ONLY_LATEST`) and ImageCapture (JPEG,
  maximum size). This combination is guaranteed even on LEGACY hardware, and the shared `ViewPort` lets a
  quad found in the analysis frame be re-fitted on the full-resolution still. No VideoCapture, no
  Extensions. `CameraXViewfinder`, with a `PreviewView` fallback behind a flag (spike S12 decides).
  Tap-to-focus and pinch-to-zoom are hand-written until CameraX 1.7 is stable.
- **Detection:** a corner-heatmap + document-mask model (DocQuadNet-256 baseline, Apache-2.0 weights,
  fine-tuned in-house) on ONNX Runtime on the CPU. The nearest measured model takes about 54 ms per pass,
  above the 41.7 ms frame budget at 24 fps, so the detector runs at **10–15 Hz**. Between passes,
  KleidiCV-accelerated **Lucas-Kanade optical flow** tracks the quad, a **One-Euro filter** smooths it,
  and the overlay is drawn in a Compose `Canvas` at display rate (FR-CAP-002). A classic Hough-lines
  plus perimeter-scoring detector is the fallback and verifier (Canny contours amplify text inside the
  page and weaken real edges). Stability, sharpness (variance of Laplacian), glare (specular blob ratio)
  and exposure drive auto-capture and the "Retake?" nudge.
- **Frame budget:** detect in sensor orientation on the Y plane: pass the direct `ByteBuffer` and row
  stride through JNI, and rotate the eight output floats, not the pixels (CameraX's output rotation costs
  10–15 ms per 640x480 frame). No per-frame allocation (pooled buffers). `KEEP_ONLY_LATEST` drops frames
  for analysis only, so a slow detector never stutters the preview. Detection rate is throttled by
  thermal status (`PowerManager.getCurrentThermalStatus`); the target is to stay at or above 10 Hz under
  sustained load (spike S4).
- **Mode plug-ins:** each capture mode (`Document`, `IdCard`, `Book`, `Receipt`, `Whiteboard`,
  `BusinessCard`, `Barcode`, …) implements a `CaptureMode` interface: detector config, guide overlay,
  post-processing (e.g. ID front/back composition at true size, book spine split), default filter and
  default tags. Modes are configurations of one detection pipeline: ID cards get an ID-1 aspect prior,
  receipts a tall-aspect prior, whiteboards mask saturated glare pixels before edge scoring, and books use
  a spine-split heuristic. New modes don't touch the camera core.
- **QR / barcode mode (FR-CAP-019):** the **zxing-cpp 3.1.1** Android wrapper reads the CameraX
  `ImageProxy` directly, in both flavors. Only in this mode, analysis is rebound at 1280x720, formats are
  restricted, and `tryRotate`, `tryDownscale` and `tryInvert` are off on live frames. ID cards use the same
  library for their PDF417.
- **Lens selection (FR-CAP-006):** bind the **default logical back camera first**, so camera
  enumeration never delays the first frame. After the first frame, read
  `LENS_INFO_MINIMUM_FOCUS_DISTANCE` and the zoom range in the background. Prefer a **zoom ratio below
  1.0** over physical camera IDs, and respect CameraX's `ExcludePhysicalCameraIdQuirk` (physical IDs
  crash the HAL on Samsung Galaxy S/Z, OPPO Find, Xiaomi 14/15 and Sony Xperia). Rebind only when the gain
  is clear. Learned choices are cached per device model. Focus lock and refocus-before-capture use
  `FocusMeteringAction`. A device-quirks table (in `core:presets`) fixes known bad defaults.
- **Capture and preview:** `CAPTURE_MODE_MINIMIZE_LATENCY` by default; ZSL only when
  `isZslSupported()` is true and flash is off. JPEG capture can take 900–1000 ms on Media Performance
  Class devices, so on shutter the **cropped preview is warped from the last analysis frame** with the
  last stable quad, and swapped for the full-resolution result when `OnImageCapturedCallback` returns.
- **Guidance engine (FR-CAP-004/005):** one state machine turns detector signals (distance from quad
  area, exposure, motion, glare, edge cut-off) into hints. The same hints drive on-screen chips, TalkBack
  announcements and optional TTS/haptic patterns. TalkBack hears a single polite live region that
  changes only on state transitions (`View.announceForAccessibility` is deprecated in API 36).
- **Shutter sound:** off only when the user chooses it *and* the platform allows it (on API 33+ check
  `MediaActionSound.mustPlayShutterSound()`; otherwise use regional defaults from the device).
- **Scan continuation and drafts:** the capture session is a draft document from the first frame
  (§7.5). Reopening within the continuation window offers to append to the last document.
- **Filters:** implemented once in C++ on OpenCV 4.14 + KleidiCV (export path, full resolution). On API
  33+ the live preview draws each filter as an AGSL `RuntimeShader` through a `ShaderBrush`, compiled
  once; a filter switch is a uniform swap. The CPU-computed 1/8-scale background map is passed in as a
  child shader. Below API 33 the preview is a downscaled native render (~1–2 MP). An OpenGL ES 3 path is
  added only if spike S7 shows the native path above 100 ms on an API 30–32 device. Golden tests hold
  preview and export within a perceptual threshold.
- **Enhancement algorithms (classical in v1.0):** perspective correction is a full-resolution
  `warpPerspective`. Deskew uses the dominant text-line angle (Hough or LSD). Shadow removal, paper
  whitening and "Auto" share one operation: estimate the paper background at 1/8 scale (dilate + median
  blur), upsample it and divide it out of the L channel in Lab, which keeps colors stable. B&W and
  receipt modes add Sauvola/Wolf thresholding (our own code on integral images). Whiteboard adds a
  saturation boost and flattens glare to white. The **Auto** filter classifies each page (color / gray /
  B&W) from its saturation histogram and text-to-image ratio.
- **Page orientation (FR-EDT-003):** PP-LCNet_x1_0_doc_ori (Apache-2.0, about 7 MB) on ONNX Runtime
  detects 0/90/180/270. It is the only learned step in the review screen.
- **Memory:** a 12 MP RGBA bitmap is about 48 MB, so captures stream to disk as JPEG and a bounded worker
  pool of one or two processes them (spike S15).
- **Models (initial):** doc detector and page-orientation classifier (v1.0); doc-type image classifier
  (v1.1+); dewarp (UVDoc, MIT code, Apache-2.0 port), enhance/super-resolution, handwriting removal,
  inpainting, moiré removal (v1.1+). See §12.4 for delivery.

---

## 9. Background processing: the job graph

```mermaid
flowchart LR
    capture["Page captured<br/>(imported: v1.1+)"] --> render["Render<br/>(full-res, recipe)"]
    render --> ocr["OCR<br/>(words + boxes)"]
    ocr --> classify["Classify<br/>(image + text, v1.1+)"]
    classify --> extract["Extract fields<br/>(receipt, card, ID, dates, v1.1+)"]
    extract --> embed["Embed chunks<br/>(v1.1+)"]
    ocr --> index["Index FTS"]
    embed --> index
    index --> rules["Evaluate rules (v1.1+)"]
    rules --> name["Auto-name / tag / move"]
    rules --> reminders["Reminders"]
    rules --> upload["Enqueue uploads"]
```

v1.0 runs render → OCR → index FTS. The other steps arrive with their features (v1.1+).

- Built on **WorkManager 2.12** (`work-runtime` only, never `work-gcm`), initialized on demand rather
  than by a startup content provider. One unique work chain per document (`doc-pipeline-{docId}`), with
  `APPEND_OR_REPLACE` so re-edits supersede stale work.
- Every worker is **idempotent**, keyed by `(pageId, inputHash, engineVersion)`. Outputs are written
  atomically, so re-running is always safe.
- **Priorities:** work the user is waiting on (an export or share in progress) runs **expedited**;
  everything else runs with normal priority. Heavy steps (embedding, enhancement) require
  `batteryNotLow`.
- **Foreground services:** (v1.1+) uploads and backups use the `dataSync` type with a progress
  notification. Local processing normally runs without a foreground service; long user-initiated
  batches (e.g. OCR of a 300-page PDF) are promoted with `setForeground`.
- **State to UI:** workers update `processingState` in Room. The UI observes Room (single source of
  truth), so no event bus is needed.
- **OCR worker:** two to four ONNX Runtime threads; at most one OCR detection and one recognition session
  resident, released in `onTrimMemory`. Results are stored with engine and model versions, so pages are
  re-OCRed only when a model changes (§12.5).
- **Background ML uses ONNX Runtime models only** ([ADR-0009](adr/0009-onnx-runtime-ml.md)), in both
  flavors. (v1.1+) Gemini Nano (ML Kit GenAI) runs only while the app is the foreground app and has
  quotas, so if it is ever adopted in `play` it is reserved for interactive `GEN` features.
  Classification, extraction and embedding in the job graph always use open models on ORT.
- **Outputs become suggestions (v1.1+):** classify and extract write `SUGGESTION` rows (§7.2), and rules
  act only on applied values.

---

## 10. PDF engine (MuPDF integration)

MuPDF is the single PDF engine ([ADR-0002](adr/0002-mupdf-pdf-engine.md), amended 2026-10-06). In v1.0
it only **writes scan PDFs**. Reading, viewing and editing PDFs arrive in v1.1+ on the same build.

**Build (v1.0)**
- **MuPDF 1.28.5** (25 Sep 2026) is a pinned git submodule (`third_party/mupdf`), built from source with
  NDK 28.2 for arm64-v8a, armeabi-v7a and x86_64. The Kotlin façade uses `mupdf-android-fitz` (Java
  bindings) or the C API behind our own thin JNI; spike S1 picks one.
- **Slimmed:** the `TOFU` and `TOFU_CJK` build flags leave out the bundled Noto and CJK fonts (Base-14
  fonts stay). JS (mujs) is needed only for form calculations (v1.1+). Other optional parts are measured
  in spike S8 and switched off where v1.0 doesn't need them. For viewing (v1.1+), CJK and other large
  fonts are downloaded on demand or taken from system fonts.
- Native builds are cached in CI.

**Scan-PDF writer (v1.0)**
- The export pipeline (§13.1) calls the **`PdfExporter`** interface; the MuPDF implementation sits
  behind it, so the writer can change without touching callers.
- Each export job builds a new document on its own single-threaded dispatcher and adds pages one at a
  time, so at most one decoded page is in memory. The compressed page streams are held until the file
  is written; spike S1 measures memory for a 300-page export.
- Per page:
  - **Color and gray pages:** the encoder's JPEG bytes (libjpeg-turbo, or jpegli if spike S11 picks it)
    are embedded unchanged as a `DCTDecode` image XObject. No recompression, no generation loss.
  - **Black-and-white pages:** 1-bit images encoded as **CCITT G4** by MuPDF's fax encoder. A 300 DPI
    text page is tens of KB as G4 against hundreds of KB as JPEG.
  - **Invisible OCR text layer:** text render mode 3, positioned from OCR word boxes, with per-word
    horizontal scaling (`Tz`) so selection boxes match words (FR-OCR-004). It uses an embedded glyphless
    CID font (Identity-H with a ToUnicode map), so every script works without bundling script fonts. We
    write this content stream ourselves; MuPDF's Tesseract-oriented `pdfocr` writer is not used.
- MuPDF's **reproducible-PDF** option (since 1.28.1) makes the same inputs produce the same bytes, which
  keeps export caching (§13.1) and golden-file size tests stable.
- Output is checked with qpdf `--check`, pdf.js, Acrobat and MuPDF round-trips, plus text selection and
  search on the invisible layer (spike S11). Known limitation: Poppler-based viewers paint white boxes
  when render-mode-3 text is selected.

**Reader and editor (v1.1+)**
- **Concurrency model:**
  - Each open document gets a **document actor**: a single-threaded coroutine dispatcher
    (`limitedParallelism(1)`) for all mutations and object access.
  - **Rendering** uses per-page `DisplayList`s created on the actor and rendered **in parallel** on a
    render pool (display lists are safe to render concurrently with cloned contexts).
    *Amended in phase 3.1:* the first viewer build renders on the document actor itself, in order, with no
    render pool. Tiles are cancelled through a MuPDF cookie, so a scrolled-away tile stops without a second
    thread. The render pool stays the next step if the 120 Hz criterion fails on the reference device; see
    [the phase note](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/phases/3.1-pdf-viewer.md).
- **Viewer:** viewport-driven tiles (256/512 px) with a low-res placeholder → hi-res refinement, an LRU
  tile cache with a `Bitmap` reuse pool, prefetch of the next pages in the scroll direction, and
  cancellation of off-screen work.
- **Memory:** a bounded MuPDF store (`fz_store` limit by device class); `onTrimMemory` drops display
  lists and tiles; large images are decoded subsampled.
- **Saving:** incremental save by default (mandatory once signed); "Optimize/Compress" does a full
  rewrite with garbage collection and image recompression into a temp file, then atomic replace. The
  previous version is kept as a snapshot.

Every row below except "Scan → PDF composition" arrives in v1.1+.

| Capability | MuPDF facility (indicative) |
|---|---|
| Render, thumbnails | `Page`/`DisplayList` → `Pixmap`/`Bitmap` |
| Text extraction, search, selection | Structured text (`StructuredText`, `search`, highlight quads) |
| Annotations | `PDFAnnotation` (markup, ink, shapes, FreeText, stamps), appearance synthesis |
| Forms | `PDFWidget` (fill, JS calculations via mujs), appearance regeneration, flatten |
| Redaction | Redact annotations + `applyRedactions` (removes text/images/vector content) |
| Page ops, merge, split | `PDFDocument` graft/insert/delete pages, page tree editing |
| Compress | Image recompression/downsampling on rewrite, garbage collection, object streams |
| Encryption | Save options (AES-256 and permissions) |
| Signatures | `PDFWidget.sign(PKCS7Signer…)`, `PKCS7Verifier`, incremental-change checks |
| Conversions | Structured text → our layout model → `engine:office`; MuPDF writers where suitable |
| Scan → PDF composition (v1.0) | New document; image XObjects (JPEG passthrough as DCT, CCITT G4 for B&W); invisible text layer (text render mode 3, glyphless font) positioned from OCR word boxes |

**Version pin.** MuPDF **1.28.5** for v1.0. Re-check the pin before v1.1, and upgrade within one release
cycle of a CVE fix. Features we plan to use arrived across releases (verify at each re-pin):
- journal-based undo/redo, `bake` (flatten), font subsetting, page labels, layers (OCG), embedded files
- FDF, ZUGFeRD reading and skew detection (≈ 1.25)
- barcode detection and generation, CSV table extraction and structured-text JSON (≈ 1.26)
- cross-page regex search and Markdown input (≈ 1.28)

**Known gaps and how we fill them**
| Gap | Plan |
|---|---|
| No XFA rendering (upstream won't-fix) | P2: render/fill via pdf.js (Apache-2.0) in a sandboxed WebView, only for XFA documents |
| No PDF/A writer | (v1.1+) Our own post-processor: output intent (sRGB ICC), XMP metadata, full font embedding, transparency checks; validated with veraPDF in CI. The v1.0 writer's choices (glyphless embedded font, no transparency) keep PDF/A-2b reachable |
| No tagged-PDF (PDF/UA) writer | P2: emit the StructTree + marked content from our layout model (`engine:office` shares the model) |
| No TIFF encoder | (v1.1+) TIFF export via libtiff (permissive license) in `engine:imaging` |
| JBIG2 | B&W pages use CCITT G4 in v1.0. JBIG2 encoding may come later, in lossless generic-region mode only (symbol matching can substitute digits, as in the Xerox case) |
| No linearization (removed in MuPDF 1.26) | Drop "linearize" (P2 anyway) |
| Default signature SubFilter is `adbe.pkcs7.detached` | In-tree patch (§11.3) |

**"Fit under X" optimizer (FR-PDF-005, v1.0)**
1. **Sample encoding:** for each page, encode a stratified set of tiles (or a quarter-scale proxy) at two
   or three qualities with the real encoder, and fit bytes per pixel against quality. B&W pages are
   encoded as G4 for real, because it is fast and exact. Table-based JPEG size prediction is not used
   (a patent family claims it; status unverified).
2. Add per-page overhead for PDF objects and the text layer, and a one-time cost for the glyphless font.
3. A search walks the PRD's chain (DPI → gray → B&W → quality), bisecting within each step, and picks
   the highest-quality setting that fits the budget with a small margin. Text-only pages go to B&W
   first. At 150 DPI an A4 page is about 2.2 MP, so a one-page color "fit under 200 KB" is a 150 DPI JPEG
   job.
4. **JPEG passthrough makes the result exact:** once the chosen setting is encoded for the preview,
   those bytes go into the PDF unchanged, so the size the user sees is the size they get.
5. If even the floor setting exceeds the cap, the optimizer proposes an automatic split into N parts.
6. The same optimizer serves images (exam photos and signatures), share and save in v1.0, and upload and
   scan-for-result in v1.1+. The predicted size is shown before export (target accuracy ± 15 %).

**Untrusted-input hardening (P1):** parsing documents from external sources (VIEW intents, imports) can
run in an `isolatedProcess` service that returns rendered tiles and extracted text, so a MuPDF crash or
exploit can't touch app data. MuPDF updates are tracked against CVEs (NFR-SEC).

*Realised in phase 4.5 (FR-SEC-013), with these decisions:* the worker is `isolatedProcess` in process `:pdfparse`
(the name lets the app skip its startup in that process). The app passes a read-only `ParcelFileDescriptor` and nothing
else; the worker reads it as a `PdfSource.Descriptor`, so it never takes a path, and the password travels in the same open request. Calls travel over a Messenger, and rendered
tiles and page text travel in `SharedMemory` because a Binder transaction is capped near 1 MB. The client is
`engine:pdf:isolated`, which holds the connection, the watchdogs (open 15 s, render 10 s, query 5 s) and the restart rule;
a dead worker makes the file `UNSAFE`, and the next open starts a new one. Imports rasterize PDFs through the worker. Module
layout and the open questions for the device are in `docs/implementation/phases/4.5.md` at tag v1.0.2.

---

## 11. Digital signatures (PAdES)

(v1.1+) No v1.0 feature signs PDFs. Visual signatures arrive in v1.1 and certificate signing later
(PRD §13).

### 11.1 Components
- **Digital-ID store** (`engine:signing`):
  - PKCS#12 import: the private key goes into **AndroidKeyStore** (non-exportable); the certificate
    chain is stored alongside it.
  - KeyChain: `KeyChain.choosePrivateKeyAlias` for device or MDM certificates; keys are never copied.
  - Self-signed: an RSA-3072 or ECDSA P-256 key generated in Keystore (StrongBox when available).
- **Signer:** implements MuPDF's `PKCS7Signer`. A BouncyCastle `ContentSigner` delegates to
  `java.security.Signature` backed by the Keystore or KeyChain key, so the key never leaves secure
  hardware. It produces CAdES-detached CMS with `signing-certificate-v2` and, optionally, an RFC 3161
  timestamp token as an unsigned attribute.
- **Verifier:** implements `PKCS7Verifier`: CMS integrity, PKIX chain building (system trust store +
  user-imported anchors), revocation (embedded DSS first, then online OCSP/CRL if the user allows it,
  logged), timestamp validation, and MuPDF's "changed since signing" analysis of incremental updates.

### 11.2 Sign flow

```mermaid
sequenceDiagram
    autonumber
    participant U as User
    participant UI as feature:sign
    participant PDF as engine:pdf (MuPDF actor)
    participant S as engine:signing
    participant KS as Keystore / KeyChain
    participant TSA as TSA (optional)

    U->>UI: Choose digital ID, field, appearance, reason
    UI->>KS: Biometric / credential auth (if key requires)
    UI->>PDF: widget.sign(signer, appearance, …)
    PDF->>PDF: reserve /Contents, compute /ByteRange
    PDF->>S: signer.sign(byteRangeStream)
    S->>S: SHA-256 digest, build signed attrs
    S->>KS: sign(signedAttrs)
    KS-->>S: signature value
    opt Timestamp (PAdES-B-T)
        S->>TSA: TimeStampReq(hash(signature))
        TSA-->>S: TimeStampToken
    end
    S-->>PDF: DER CMS (fits reserved size)
    PDF->>PDF: incremental save
    opt LTV (PAdES-B-LT)
        S->>S: collect chain + OCSP/CRL
        PDF->>PDF: add /DSS (Certs, OCSPs, CRLs, VRI) — incremental save
    end
    PDF-->>UI: signed document + validation result
```

### 11.3 Open technical points (spike S2)
- MuPDF writes `/SubFilter /adbe.pkcs7.detached` by default; PAdES baseline needs `ETSI.CAdES.detached`.
  Plan: a small in-tree patch making SubFilter configurable, offered upstream.
- `maxDigest` sizing must reserve enough `/Contents` space for the chain + timestamp (+ margin).
- Validate output with the EU DSS demo validator, Adobe Acrobat and pdf.js; build a regression corpus.
- PAdES-B-LTA (document timestamp + "add verification info") is P1 (FR-SIG-012). CSC remote signing and
  hardware tokens are P2.

### 11.4 Trust and validation details
- **Trust stores**, each one switchable on or off:
  - Android system CAs
  - user-imported anchors
  - **EU LOTL** (signed XML, fetched on demand and cached; the fetch is logged)
  - national roots (e.g. India CCA) shipped as optional regional `core:presets` data packs
  - AATL, only if its redistribution terms allow
- **"View signed version"** extracts the revision covered by each signature's `/ByteRange`. "Compare
  signed vs current" feeds both revisions to the compare engine (FR-PDF-021).
- **FieldMDP / DocMDP:** the `/Lock` and `/TransformParams` dictionaries are written through MuPDF's
  object API. Field locking is enforced in the forms UI.
- **In-person signing mode** uses `startLockTask` (screen pinning) and a scoped UI that exposes only the
  assigned fields. Exiting requires the owner's PIN or biometric.

---

## 12. OCR, ML and AI

### 12.1 Engine interfaces (`engine:ocr`, `engine:ai`)
```kotlin
interface OcrEngine {
    val id: String
    fun supports(script: Script): Boolean
    suspend fun recognize(image: PageImage, hints: OcrHints): OcrResult // blocks/lines/words + boxes + confidence
}
interface LayoutEngine { suspend fun analyze(image: PageImage, ocr: OcrResult): Layout }   // reading order, headings, columns, tables, figures
interface Classifier  { suspend fun classify(doc: DocFeatures): List<Scored<DocType>> }
interface Extractor   { val docTypes: Set<DocType>; suspend fun extract(doc: DocContent): List<Field> }
interface Embedder    { val dim: Int; suspend fun embed(chunks: List<String>): List<FloatArray> }
interface Translator  { suspend fun translate(text: String, from: Lang?, to: Lang): String }
interface LlmGateway  { suspend fun complete(req: LlmRequest): Flow<LlmChunk> }           // see 12.3
```

v1.0 implements `OcrEngine` plus a heuristic reading-order pass (XY-cut or column clustering over line
boxes) for the text layer and TXT export. The other interfaces arrive with their features (v1.1+).

### 12.2 Implementations and selection
In v1.0 both flavors ship the same engines, all on ONNX Runtime ([ADR-0009](adr/0009-onnx-runtime-ml.md)).
The `play` column applies only to later releases, and each entry still needs the license review in §20.

| Capability | `foss` default (OSI-licensed code **and** weights) | `play` optional accelerator |
|---|---|---|
| Document detection (v1.0) | Corner-heatmap + mask model (DocQuadNet-256 baseline, fine-tuned in-house) on ORT, at 10–15 Hz with tracking; classic Hough fallback (§8) | None (same as `foss`) |
| Page orientation (v1.0) | PP-LCNet_x1_0_doc_ori on ORT | None (same as `foss`) |
| OCR (v1.0) | PaddleOCR on ORT. Bundled Latin: PP-OCRv5_mobile_det or PP-OCRv6 tiny/small det, latin_PP-OCRv5_mobile_rec or PP-OCRv6 small/tiny rec, PP-LCNet_x0_25_textline_ori (winners chosen in S3). Other scripts: PP-OCRv5 mobile recognizers as hash-verified packs. Tesseract 5 (Tesseract4Android, tessdata_fast) as an optional download for scripts PaddleOCR lacks | None in v1.0 (ML Kit Text Recognition v2 lacks Cyrillic, Greek and Arabic) |
| Layout / tables (v1.1+) | PP-StructureV3 / PP-DocLayout; Granite-Docling-258M (page → structured markup) on capable devices; heuristics on OCR boxes as fallback | — |
| Barcodes (v1.0) | zxing-cpp 3.1.1 Android wrapper on the analysis stream (§8) | None (ML Kit barcode not used) |
| Classification (v1.1+) | Small image CNN + text features → calibrated ensemble on ORT; on-device personalization (logistic head / kNN over embeddings) | — |
| Extraction (v1.1+) | Rules + layout-aware templates + validators (Luhn, Verhoeff, PAN, MRZ check digits, arithmetic); embedded structured data (GST QR, ZUGFeRD) first; small-LLM fallback with constrained JSON | Gemini Nano (interactive only) |
| PII detection (v1.1+) | Regex + checksums; GLiNER multi-PII (Apache-2.0) | — |
| Embeddings (v1.1+) | multilingual-e5-small (MIT, 384-d) or granite-embedding-107m-multilingual (Apache-2.0) | EmbeddingGemma (Gemma Terms) |
| Translation (v1.1+) | Bergamot models (MPL-2.0) | — |
| Speech (v1.1+) | Moonshine (MIT) STT; Android TTS, Kokoro-82M (Apache-2.0) TTS | ML Kit GenAI speech (if adopted) |
| Captions / alt text (v1.1+) | Florence-2 (MIT) / SmolVLM2 (Apache-2.0) | ML Kit image description |
| LLM runtime (v1.1+) | Decided in S9: **LiteRT-LM** only if it builds without LiteRT's closed GPU accelerator; otherwise llama.cpp | AICore / ML Kit GenAI |
| LLM models (v1.1+) | Qwen3-0.6B/1.7B (mid tier); **Gemma 4 E2B** (flagship tier; Apache-2.0 reported, verify in S9) | Gemini Nano |

**Script and language selection (FR-OCR-002, revised 2026-10-06).** No open, mobile-sized image
script-ID model with permissive weights was found, so v1.0 takes the phone's languages first: they pick
the engine and packs, and when recognition confidence is low a one-tap suggestion offers a better pack.
Image-based script detection is deferred to FR-OCR-021 (v1.1). S3 also evaluates a text-based
language-ID pass after a first recognition to drive the suggestion; fastText `lid.176.ftz` is
CC-BY-SA-3.0 and needs a license check before it ships. The 1.5 s/page OCR goal (NFR-PERF-005) stands
until S3 measures real numbers; the PRD target is then re-set from the data.

**Do not ship:** LayoutLMv3, Nougat or Surya weights (non-commercial), Llama (community license), Gemma
3/3n, EmbeddingGemma or FunctionGemma in `foss` (Gemma Terms).

**Device tiers** (decided at runtime from RAM and SoC; the user can override). The generative column is
v1.1+; in v1.0 the tier only picks model sizes, detection rate and the glass tier:
| Tier | Typical device | Generative capability |
|---|---|---|
| T0 Lite | 2–3 GB | None on device (cloud only if enabled); smaller detection and OCR models; lower detection rate; frosted glass tier |
| T1 Standard | 4–6 GB | Small LLM (Qwen3-0.6B class) for extraction, NL → filters and short answers |
| T2 Flagship | ≥ 8 GB | Gemma 4 E2B-class multimodal for summaries, Q&A, explain, command bar |
| T+ Nano | Supported `play` devices | Gemini Nano for interactive features while in foreground |

A selection policy picks the engine per script, tier and user preference. Phase-0 spikes S3 (OCR) and
S9 (LLM tiers) benchmark quality, latency, memory and battery to set the defaults.

### 12.3 `LlmGateway` (hybrid AI)
(v1.1+) Generative features arrive with the assistant release (PRD §13).
- Providers: `OnDeviceProvider` (Gemini Nano in `play`; optional small local model),
  `AnthropicProvider`, `GeminiProvider`, `OpenAiCompatibleProvider` (covers OpenRouter and self-hosted
  Ollama/LM Studio/vLLM on the LAN).
- **Off by default.** Enabled per feature (summarize, Q&A, extraction fallback, etc.) in Settings → AI.
  API keys are stored with Tink `Aead`.
- **Privacy firewall (FR-GEN-002):** before any cloud call, detected PII is replaced with typed
  placeholders (`⟨AADHAAR_1⟩`, `⟨NAME_2⟩`). The mapping stays on device and the placeholders in the
  response are restored locally. Before the first send to each provider, the user sees the exact masked
  payload. Every call is recorded in the egress log (provider, host, bytes, feature).
- **Injection sanitizer (FR-GEN-003):** before AI reads a document, a sanitizer compares what *renders*
  with what *extracts*:
  - It strips or flags invisible, white, tiny or off-page text, hidden OCG layers, annotation and
    metadata payloads.
  - Document text is wrapped as delimited data in prompts. Prompts never include keys or other documents.
  - Document chat gets **read-only tools** only.
  - LLM output can never trigger side effects (rules, uploads, deletions) without explicit confirmation.
  - **Imported or untrusted documents can't cause external sends** without confirmation, even through rules.
- **Grounding (NFR-AI-001):** answers and extracted values cite page/region anchors. Values that are
  not found in the OCR text and fail their validators are marked unverified. Decoding uses temperature 0
  with constrained JSON for extraction.
- Prompt templates are versioned resources with regression tests; responses stream into the UI.

### 12.4 Model registry and delivery
- A signed **model manifest** (`id`, `version`, `sha256`, `sizeBytes`, `license`, `minAppVersion`,
  `urls`) is bundled and refreshable.
- Both flavors download packs from the same manifest and GitHub Releases URLs. Play Asset Delivery is
  optional for `play`: a convenience, not a requirement, so the flavors stay identical. Small v1.0 models
  (detector, page orientation, Latin OCR: detector, recognizer and text-line orientation) are **bundled**
  so the app works offline from first launch. Bundling only Latin keeps the `foss` per-ABI APK under
  45 MB (a scanner that bundles eight recognizers ships about 133 MiB per ABI). The doc-type classifier
  (v1.1+) is bundled when it ships.
- Install is atomic: download → verify sha256 → move into `files/models/{id}/{version}`. The old version
  is kept until the new one loads successfully.
- **Offline and sideloaded packs (FR-SEC-008):** packs can be imported from a local file via SAF, or
  fetched from user-configured mirror URLs. Downloads are resumable. The same hash and manifest checks
  apply to every source.
- Large models (LLMs, VLMs) are offered only to tiers that can run them, and download only on unmetered
  networks by default.

### 12.5 ML runtime (ADR-0009)
- **ONNX Runtime 1.30.0** (MIT) is the only ML runtime in v1.0, in both flavors. It runs the detector,
  page orientation and OCR, and later models (classifier, embedder, UVDoc dewarp) target it too. LiteRT
  and ML Kit are not used in either flavor for v1.0.
- **Built from source** in-tree with NDK 28.2: a reduced-operator build generated from the models we
  ship, the **CPU execution provider** only, **telemetry off** (a build option since 1.29) and 16 KB page
  alignment (since 1.25). The stock AAR, with its 33 MB arm64 library, is not used. One ORT library is
  shared by `engine:imaging` and `engine:ocr`. CI fails if a shipped model needs an operator the build
  lacks.
- **No GPU, NPU or NNAPI delegates.** LiteRT's GPU accelerator is closed source, NNAPI is deprecated and
  measured about 12x slower than the CPU, small networks run slower on mid-range GPUs than on the CPU,
  and the Pixel 6a's Tensor G1 has no supported NPU path. The XNNPACK execution provider is compared with
  the default CPU EP in spike S4 and adopted only if it is faster.
- **Sessions:** two to four threads. The detector session is created while the camera preview starts and
  released when the camera closes. At most one OCR detection and one recognition session are resident.
  Sessions are released in `onTrimMemory`.
- **Fallback** if ORT fails a spike: ncnn (BSD-3), or an all-source LiteRT 1.4.1 build.

---

## 13. Export, Send-To and destinations

### 13.1 Export pipeline
`ExportSpec(format, pageRange, quality, pageSize, password, filenameTemplate, includeOcrLayer, …)` →
`Exporter` (PDF composer through `PdfExporter` on MuPDF (§10), image exporter, ZIP, TXT, long image;
`engine:office` writers v1.1+) → artifact cached in `cache/export/{specHash}`. Share, save and print
reuse the same artifacts in v1.0; upload and backup reuse them from v1.1. Filename templates resolve
tokens (`{title}`, `{type}`, `{date:yyyy-MM-dd}`, `{vendor}`, `{counter}`, …).

### 13.2 Destination SPI
(v1.1+) v1.0 shares through the share sheet (`FileProvider` URIs) and saves through SAF. The SPI and every
destination below arrive with Drive upload and the upload queue.
```kotlin
interface Destination {
    val type: DestinationType
    suspend fun authorize(context: AuthContext): AuthResult              // OAuth / credentials / SAF grant
    suspend fun browse(path: RemotePath?): List<RemoteEntry>             // folder picker
    suspend fun upload(
        artifact: ExportArtifact,
        target: RemotePath,
        conflict: ConflictPolicy,                                        // rename / overwrite / skip
        progress: (Long, Long) -> Unit,
    ): RemoteRef
    suspend fun testConnection(): Result<Unit>
}
```
- Implementations: `saf`, `gdrive` (REST v3, resumable uploads), `onedrive` (Graph upload sessions),
  `dropbox` (upload sessions), `box`, `webdav`, `sftp` (sshj), `smb` (smbj), `s3` (SigV4, multipart),
  `email` (intent). P1 adds note apps and paperless-style endpoints.
- A **Destination profile** (FR-SND-008) = destination + folder + ExportSpec + conflict policy. Profiles
  appear as one-tap chips and are callable from rules.
- More P1 implementations: `paperless` (REST `post_document` with tags, correspondent, type, storage
  path, custom fields and ASN; polls the consume task), `http` (generic multipart/webhook with URL and
  header templates, token or basic auth, response-code check), and `markdown-sidecar` (Obsidian/Logseq
  frontmatter next to exported PDFs).
- **Auto-export / inbox mode** (FR-SND-003, v1.1): a setting (and later also a rule action) that writes
  to a persisted SAF tree on every save. **Delete after verified export** removes the local copy only after the remote copy is confirmed:
  size/hash via the API where available (Drive `md5Checksum`, S3 ETag, WebDAV `PROPFIND` size), otherwise
  a successful re-read of the SAF document.

### 13.3 Upload queue
(v1.1+)
- An `UPLOAD_JOB` row plus a WorkManager `UploadWorker` per job: network constraint (optional
  unmetered-only), exponential backoff, resumable uploads where the API supports them, and progress
  notifications. Status is shown in document details. Each upload is written to the egress log.

### 13.4 Authentication
(v1.1+)

| Provider | `play` | `foss` |
|---|---|---|
| Google Drive | Google Identity `AuthorizationClient`, scope `drive.file` | AppAuth browser OAuth (PKCE), or SAF via the Drive app if installed. **Open question (spike S6).** |
| OneDrive / SharePoint | MSAL | MSAL (if license/deps permit) or AppAuth |
| Dropbox / Box / others | AppAuth (PKCE, custom tabs) | Same |
| WebDAV / SFTP / SMB / S3 | Credentials or keys stored via Tink | Same |

`drive.file` limits the app to files and folders it created or that the user opened with it. The UX
therefore uses an app-managed folder tree (`/OpenScanner/…`, with user-created subfolders), and existing
folders are reachable via SAF. Requesting a restricted scope (which needs a CASA assessment) is not
planned.

### 13.5 Library backup and restore
(v1.1+) A ZIP containing `manifest.json` (schema version, documents, pages, recipes, tags, rules) plus originals,
optionally encrypted with Argon2id + Tink `StreamingAead`. It can be written to any destination or SAF
location, on demand or on a schedule. Restore merges by document ID.

### 13.6 Scan-for-result and automation entry points
(v1.1+) Scan-for-result and the share target arrive in v1.1; the automation API later.

| Entry point | Mechanism | Returns / behaviour |
|---|---|---|
| `ACTION_GET_CONTENT` (`image/*`, `application/pdf`, `*/*`) | Exported `ScanForResultActivity` | Capture → optional "Fit under X" (from the caller's hint or the user's choice) → `content://` URI via `FileProvider` with a read grant; temp files cleaned up after the grant expires |
| `MediaStore.ACTION_IMAGE_CAPTURE` | Same activity in single-image mode | Writes a JPEG to the caller's `EXTRA_OUTPUT`, or returns a thumbnail per the platform contract |
| `app.openscanner.action.SCAN` | Documented intent + `contract` AAR (`ActivityResultContract`) | Extras: `mode`, `mimeType`, `maxBytes`, `maxPages`, `ocr`. Returns URIs plus page count and size |
| ODK Collect / form apps | External-app intents per ODK conventions | Result attached to the calling field (verified in spike S10) |
| Automation API (Tasker etc.) | Exported activity + broadcasts guarded by a `dangerous`-level custom permission `app.openscanner.permission.AUTOMATION` | Start scan (mode), export, upload, query; emits "scan finished" / "OCR done" with extras. Never exposes vault content |
| VIEW / SEND / SEND_MULTIPLE | Viewer and import activities | Opens without importing; import is optional |

All exported components validate MIME types and URIs, never trust caller-supplied file paths, and run
the capture UI in its own task, so returning to the caller is a single back press.

---

## 14. Rules engine
(v1.1+)
- **Triggers:** `DocumentProcessed`, `DocumentImported`, `Captured(mode)`, `Scheduled`.
- **Conditions** (typed and composable with AND/OR): doc type (with min confidence), text contains/regex,
  tag, source mode, folder, extracted field predicate (e.g. `total > 1000`), date ranges.
- **Actions:** rename (template), move, add/remove tags, set color, set reminder from an extracted date,
  run a destination profile, lock to vault (P1).
- **Matchers:** any word, all words, exact, regex, fuzzy (Paperless-style), applied to title,
  OCR text, issuer and extracted fields.
- Rules run in user-defined order after the pipeline; each run is recorded in `rule_log`. Rules have a
  dry-run preview and loop protection (a rule cannot re-trigger itself).
- Rules act only on **applied** values (§7.2), never on pending suggestions. Rules that send documents
  externally ask for confirmation when the document came from an untrusted source (§12.3).
- **Recipes (P1, FR-WFL-003):** ordered PDF tool chains (e.g. OCR → compress → PDF/A → watermark →
  destination). They run on the same WorkManager infrastructure and are serialized as versioned JSON
  for import and export. Batches run one document at a time to keep memory flat.

---

## 15. Security architecture

**v1.0 holds no secrets.** App lock, cloud tokens, saved signatures, profile data, digital IDs and the
vault all arrive in v1.1 or later. So **Tink, Keystore key wrapping and SQLCipher are deferred from v1.0**
([ADR-0007](adr/0007-tink-keystore-crypto.md), amended 2026-10-06) and ship with the first feature that
needs them. That keeps native code and startup work out of the MVP. v1.0 security rests on app-specific
storage (the OS's file-based encryption), `FileProvider` grants, minimal exported components, the signed
model manifest with sha256 checks, the egress log and supply-chain controls. The key hierarchy below is
the design for v1.1+.

### 15.1 Assets and key hierarchy
| Asset | Protection |
|---|---|
| Regular documents | App-specific storage (file-based encryption by the OS); never in shared storage |
| Cloud tokens, LLM API keys, profile data (v1.1+) | Tink `Aead` with the `secrets` keyset, wrapped by a Keystore master key |
| Signature and initials images (v1.1+) | Tink `Aead` (`secrets`); optional re-authentication before use |
| Digital-ID private keys (v1.1+) | AndroidKeyStore (non-exportable, StrongBox if available) or KeyChain |
| Vault documents and index (v1.1+) | Tink `StreamingAead` + SQLCipher; `vault` key requires user authentication |
| Backups (v1.1+) | Argon2id(password) → AES-256-GCM streaming |

### 15.2 Threat model (summary)
| Threat | Mitigation |
|---|---|
| Lost or stolen device | (v1.1+) App lock (biometric/PIN), vault key bound to authentication, FLAG_SECURE option, no secrets in plaintext. v1.0 relies on the device screen lock and file-based encryption |
| Other apps reading our data | Internal storage only; `FileProvider` with per-URI temporary grants; minimal exported components with input validation |
| Cloud/device-transfer backup leaking secrets | `dataExtractionRules` exclude secrets, vault and tokens |
| Malicious PDFs/images (parser exploits) | Pinned and promptly updated MuPDF; fuzzing; isolated-process parsing for external files (P1); JS limited to the form-calculation subset with no I/O. v1.0 has no import, so MuPDF only writes files the app created |
| Malicious intents / deep links | Explicit intent filters, validation of URIs/MIME, no implicit sensitive actions |
| Token theft / over-broad scopes | Least-privilege scopes (`drive.file`), encrypted tokens, revoke on sign-out |
| Supply chain | Gradle dependency verification, Renovate with review, CycloneDX SBOM, reproducible `foss` builds; native libraries (MuPDF, ONNX Runtime, OpenCV, zxing-cpp, libjpeg-turbo) built from pinned sources |
| Model tampering | Signed manifest + sha256 verification before load |
| Prompt injection via document content | Output never auto-acts; citations; user confirmation for side effects |
| Screenshots/recents exposing documents | FLAG_SECURE on vault screens always, optional app-wide |
| Scans leaking via photo backup | Scans never go into DCIM/MediaStore; gallery export is opt-in (FR-SEC-009) |
| Oversharing IDs | Share-safe check offers masked copies before the share sheet (FR-SND-018) |
| Abuse of the automation API by other apps | `dangerous`-level permission the user must grant; no vault access; actions logged |
| AI-routed exfiltration (crafted document → rule → external send) | Rules act only on applied values; untrusted documents need confirmation for external sends; sanitizer (§12.3) |

### 15.4 Managed configurations (FR-INT-004)
(v1.1+) An `app_restrictions.xml` schema covers:
- destination allowlist, disable cloud AI / all AI, disable Wi-Fi transfer
- force app lock and FLAG_SECURE
- preset WebDAV/SMB/SFTP/Paperless servers (credentials via managed config or KeyChain)
- default email recipient, TSA URL and trust anchors
- audit-log export

Restrictions are read at startup and on `ACTION_APPLICATION_RESTRICTIONS_CHANGED`, and they override
user settings. The UI shows "Managed by your organization".

### 15.3 Permissions
`CAMERA`, `INTERNET`, `ACCESS_NETWORK_STATE`, `POST_NOTIFICATIONS`; from v1.1+, `USE_BIOMETRIC` (app
lock), `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_DATA_SYNC` (uploads) and `RECEIVE_BOOT_COMPLETED`
(re-arm reminders), each added with the feature that needs it.
No storage or media permissions (Photo Picker + SAF). No location by default: evidence mode
(FR-CAP-031) and `{location}` naming tokens request `ACCESS_FINE_LOCATION` only when the user turns them
on. Gallery suggestions (FR-CAP-038, P2) would request media access only when enabled. The automation
API defines `app.openscanner.permission.AUTOMATION` (dangerous level).

---

## 16. Performance engineering
- **Startup:** nothing heavy in `Application.onCreate`. **No content-provider initializers except
  `profileinstaller`**: no App Startup chain, and WorkManager is initialized on demand. The Metro graph is
  created lazily (about 0.1 ms). SplashScreen API. Baseline + Startup Profiles (benchmark 1.5.0 Gradle
  plugin, `profileinstaller` 1.4.1) with dex layout optimization. R8 full mode with AGP's
  `optimization { enable = true }`. Play cloud profiles never reach F-Droid installs, so the bundled
  profile is the `foss` flavor's only ahead-of-time boost, and it must rebuild reproducibly (spike S16).
- **Home:** renders a small cached first page of recent documents before the FTS-backed list loads, and
  calls `reportFullyDrawn()` when the real data is shown. This protects the 500 ms budget on the slower
  Galaxy A55.
- **Camera path:** the Scan orb and the launcher shortcut start with a back stack of `[Camera]`.
  `ProcessCameraProvider.getInstance()` runs on a background thread in `Application.onCreate` with
  `setAvailableCamerasLimiter(DEFAULT_BACK_CAMERA)`. The camera itself can't be pre-opened (background
  camera access has been forbidden since Android 9). The detector's ORT session loads asynchronously
  while the preview starts. Lens probing waits until after the first frame (§8). The 700 ms budget is
  judged on warm starts; cold starts are reported separately. (v1.1+) The widget and tile reuse this path;
  on Android 14+ the tile uses `startActivityAndCollapse(PendingIntent)`.
- **Imaging:** C++ with NEON and the KleidiCV HAL; ONNX Runtime on the CPU (no GPU delegate); the
  detector at 10–15 Hz with optical-flow tracking between passes; zero-copy Y-plane hand-off; rotate
  output coordinates, not pixels; pooled buffers; one full-res page in memory at a time in batch
  processing, with one or two workers.
- **Filters:** a filter switch is a shader-uniform swap on API 33+ (§8).
- **UI:** Compose stability, lazy keys, hardware bitmaps, thumbnail sizes matched to cells, no
  main-thread I/O (StrictMode in debug). Continuous animations run in the draw phase only. Glass on at
  most 3–4 surfaces, frosted over the camera, static paper texture (§6). Opt-in Compose runtime flags
  (the rewritten SlotTable, the lazy-list cache window, `OptimizeNonSkippingGroups`) are enabled only
  after spike S13 measures them; pausable composition in lazy prefetch is not forced on.
- **Memory budget:** peak PSS < 300 MB during 100-page batch processing on a 3 GB device; at most one OCR
  detection and one recognition session resident; tile and display-list caches (v1.1+) sized by
  `ActivityManager.memoryClass`.
- **Measurement:** Macrobenchmark suites (cold/warm start, Scan orb → camera, library scroll, review-screen
  filter switching; PDF scroll from v1.1), `FrameTimingMetric` P50/P90/P99 per journey, Microbenchmarks for
  native filters and detection, Perfetto traces for regressions. **JankStats 1.0.0** watches frames in
  production builds (no per-frame allocation, nothing leaves the device). **CI perf gates** on reference
  devices (self-hosted device or Firebase Test Lab for `play`) fail builds that regress budgets by > 10 %.

---

## 17. Build, flavors and delivery
Decided in [ADR-0013](adr/0013-toolchain-sdk-native-builds.md).
- **Gradle:** Kotlin DSL, version catalog, `build-logic` convention plugins, remote build cache in CI.
  **AGP 9 built-in Kotlin:** the convention plugins don't apply `org.jetbrains.kotlin.android` and use
  the new variant DSL only. **KSP only in `core:database`** (Room 3); Metro is a compiler plugin and needs
  no KSP. Configuration cache on; Isolated Projects off (still incubating).
- **Flavors** ([ADR-0006](adr/0006-foss-and-play-flavors.md)): `foss` / `play`. A CI check fails the
  `foss` build if non-free artifacts (code **or** model weights) appear on its runtime classpath or in
  its model manifest. In v1.0 both flavors ship the same engines.
- **`foss-offline` variant (FR-SEC-014, v1.1+):** a second flavor dimension `network` = `online` |
  `offline`, built only for `foss`. `offline` removes the `INTERNET` permission through manifest merging
  (`tools:node="remove"`), excludes network destinations, cloud LLM providers and the downloaders from
  the build, and keeps SAF export, share, print and sideloaded model packs.
- **SDK levels:** **compileSdk 37, targetSdk 36, minSdk 26.** Compose 1.12 needs compileSdk 37; Google
  Play has required targetSdk 36 since 31 Aug 2026. targetSdk moves to 37 only after the portrait-locked
  camera and review screens are tested under API 37's orientation and resizability rules. Raising minSdk
  to 28 would drop only about 3 points of active devices and to 31 about 29, so it stays at 26. Features
  needing newer APIs degrade gracefully (backdrop blur ≥ 31, AGSL ≥ 33, Photo Picker backport via Play
  Services/`ActivityResultContracts.PickVisualMedia` fallback, stylus handwriting ≥ 34). Room 3's and the
  zxing-cpp wrapper's minSdk are verified in spike S5.
- **ABIs:** arm64-v8a, armeabi-v7a, x86_64; per-ABI APK splits for `foss`, AAB for `play`.
- **Native:** built from source in-tree with CMake and **NDK 28.2** (16 KB page alignment): OpenCV 4.14
  (`core`, `imgproc`, `photo`, no Java bindings, KleidiCV HAL), ONNX Runtime 1.30 (reduced operators),
  zxing-cpp, libjpeg-turbo, and MuPDF 1.28.5 via its build system wrapped in a Gradle task. F-Droid
  requires from-source builds, and the official OpenCV AAR alone is 153 MB. Deterministic flags (no
  timestamps, `-ffile-prefix-map`) for reproducible builds.
- **Reproducibility:** AGP and R8 are pinned, and `foss` release builds run in a container with a fixed
  CPU core count, because R8 output can depend on it and `baseline.prof` is sometimes not reproducible
  (spike S16).
- **Release channels:** GitHub Releases (signed APKs) → F-Droid → Play (internal → open testing →
  staged production rollout).
- **Versioning:** SemVer; `versionCode = major*1_000_000 + minor*10_000 + patch*100 + abiOffset`.

### 17.1 Pinned versions (October 2026)
Pinned on 2026-10-06 from the [tech-stack research](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/research/reports/Android%20scanner%20MVP%20tech%20stack.md),
with MuPDF in place of the research's in-house PDF writer. "Both" means the identical artifact ships in
`foss` and `play`. "From source" means built in-tree with CMake and NDK 28.2. Renovate proposes updates;
each re-pin is a reviewed change.

| Layer | Component | Pinned version (release date) | Flavor | Role and notes |
|---|---|---|---|---|
| Language | Kotlin (K2) | 2.4.20 (7 Sep 2026) | Both | Via AGP 9 built-in Kotlin; no `kotlin-android` plugin |
| Codegen | KSP2 | 2.3.12 (9 Sep 2026) | Both | Room 3 only |
| Build | Android Gradle Plugin | 9.4.0 (Sep 2026) | Both | Gradle 9.6+, JDK 17 minimum, max API 37; `optimization { enable = true }` |
| Build | Gradle | 9.8.0 (late Sep 2026); fallback 9.7.1 | Both | Configuration cache on; Isolated Projects off |
| Build | JDK toolchain / NDK | **24** / 28.2.13676358 (AGP default) | Both | One JDK for Gradle, the build logic and every test ([D1](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md)). Modules still emit Java 17 bytecode for Android. NDK r28+ for 16 KB pages |
| Platform | compileSdk / targetSdk / minSdk | 37 / 36 / 26 | Both | targetSdk 37 after orientation/resizability testing |
| UI | Compose BOM | 2026.09.00 (ui, foundation, runtime, animation 1.12.1, 9 Sep 2026) | Both | Benchmark the SlotTable and lazy cache-window flags before enabling them |
| UI | Material 3 | 1.4.0 (stable) | Both | `@OptIn` Expressive for `MotionScheme` only; revisit at 1.5.0 stable |
| UI | androidx.graphics:graphics-shapes | 1.1.0 (22 Oct 2025) | Both | Orb morph |
| UI | Navigation 3 | 1.2.0 (23 Sep 2026) | Both | `[Camera]` initial back stack for fast entry |
| UI | `material3-adaptive` (`adaptive`, `adaptive-layout`, `adaptive-navigation3`) | 1.3.0 (stable; release date not checked) | Both | Window size and posture (FR-UX-008); list-detail scenes in the Navigation 3 host; adopted in M2 phase 2.5 |
| UI | Lifecycle (+ `lifecycle-viewmodel-navigation3`) | 2.11.0 (17 Jun 2026) | Both | Per-entry ViewModels |
| UI | Activity / Core | 1.13.0 (11 Mar 2026) / 1.19.1 (23 Sep 2026) | Both | Drop `core-ktx` (merged into `core`) |
| UI | Haze (`haze-blur`) | 2.0.1 (29 Sep 2026) | Both | Behind in-house `GlassSurface`; no `haze-glass` ([ADR-0011](adr/0011-haze-glass-tiers.md)) |
| UI | Font: Mona Sans (variable, OFL) | Bundled TTF | Both | No GMS downloadable fonts |
| Images | Coil 3 (`coil-compose`, no network) | 3.6.3 (18 Sep 2026) | Both | Custom `Fetcher` for page thumbnails |
| Kotlin libs | kotlinx.coroutines / serialization / collections-immutable | 1.11.0 (May 2026) / 1.11.0 (Apr 2026) / 0.5.2 (Aug 2026) | Both | Serialization 1.12.0 when final |
| DI | Metro (`metrox-android`, `metrox-viewmodel`) | 1.4.5 (24 Sep 2026) | Both | Fallback: Hilt 2.60.1 + androidx.hilt 1.4.0 ([ADR-0008](adr/0008-metro-di.md)) |
| Data | Room 3 (`androidx.room3`) | 3.0.3 (9 Sep 2026) | Both | `@Fts5` unicode61 (`remove_diacritics 2`) + trigram tables; verify minSdk ([ADR-0010](adr/0010-room3-fts5-search.md)) |
| Data | androidx.sqlite `sqlite-bundled` | 2.7.1 (9 Sep 2026) | Both | FTS5 compiled in; verify SQLite version at runtime |
| Data | DataStore (typed + kotlinx.serialization) | 1.2.1 (11 Mar 2026) | Both | Replaces Proto DataStore |
| Jobs | WorkManager `work-runtime` | 2.12.0 (23 Sep 2026) | Both | On-demand init; never `work-gcm` |
| Camera | CameraX core, camera2, lifecycle, compose (+ view fallback) | 1.6.2 (26 Aug 2026) | Both | Re-evaluate 1.7 at beta ([ADR-0012](adr/0012-camera-capture-pipeline.md)) |
| Codes | zxing-cpp Android wrapper | 3.1.1 (29 Jul 2026) | Both | Replaces ML Kit barcode in both flavors |
| Imaging | OpenCV core + imgproc + photo, from source, KleidiCV HAL | 4.14.0 (19 Jul 2026); KleidiCV upstream 26.09 | Both | No Java bindings; 5.x later |
| Codecs | libjpeg-turbo, from source | 3.2.0 (30 Jun 2026) | Both | jpegli as a size-preset candidate (spike S11) |
| ML runtime | ONNX Runtime, from source, reduced-ops, CPU EP, telemetry off | 1.30.0 (10 Sep 2026) | Both | Detector, orientation, OCR; later UVDoc ([ADR-0009](adr/0009-onnx-runtime-ml.md)) |
| Model | Document corner detector (DocQuadNet-256 baseline, Apache-2.0) → in-house fine-tune | Baseline from MakeACopy | Both | 10–15 Hz + LK tracking + One-Euro filter |
| Model | PP-LCNet_x1_0_doc_ori (Apache-2.0) | PaddleX release | Both | Page orientation |
| Model | PP-OCRv5_mobile_det or PP-OCRv6 tiny/small det; latin_PP-OCRv5_mobile_rec or PP-OCRv6 small/tiny rec; PP-LCNet_x0_25_textline_ori | PaddleOCR 3.7.0 (11 Jun 2026) | Both | Bundled Latin; winner chosen in S3 |
| Model packs | PP-OCRv5 multilingual recognizers | PaddleOCR 3.x | Both (download) | GitHub Releases (both flavors); Play Asset Delivery optional (`play`) |
| OCR fallback | Tesseract4Android (Tesseract 5.5.1) + tessdata_fast | 4.9.0 (11 Jun 2025) | Both (optional download) | Scripts PaddleOCR lacks |
| PDF | MuPDF, from source (`mupdf-android-fitz` or C API; `TOFU`, `TOFU_CJK`) | 1.28.5 (25 Sep 2026) | Both | Writes scan PDFs behind `PdfExporter` (DCT passthrough, CCITT G4, render mode 3 text layer, reproducible output); viewer and PDF tools v1.1+ ([ADR-0002](adr/0002-mupdf-pdf-engine.md)) |
| Perf | Macrobenchmark + Baseline Profile plugin / profileinstaller | 1.5.0 (9 Sep 2026) / 1.4.1 | Both | Startup Profiles too |
| Perf | JankStats (`metrics-performance`) | 1.0.0 (8 Oct 2025) | Both | Production frame monitoring |
| Test | Roborazzi / ktlint / Dependency Analysis plugin | 1.76.0 / 1.8.0 / 3.19.2 | Build only | detekt 2.0.0-alpha.6 optional |
| `play` extras | None required | n/a | `play` | ML Kit Document Scanner, ML Kit barcode/text and the LiteRT GPU accelerator are not used in v1.0 |
| Deferred | sqlite-vec; UVDoc dewarp; Tink, Keystore, SQLCipher; libtiff | 0.1.9; n/a; pinned at adoption; 4.7.2 | Both, later | Semantic search, book dewarp, app lock / cloud tokens / vault, TIFF export (also the fallback G4 encoder if S11 rejects MuPDF's) |

---

## 18. Testing strategy
| Layer | Tooling | Focus |
|---|---|---|
| Unit | JUnit, MockK, Turbine, kotlinx-coroutines-test | Use cases, recipe math, "Fit under X" size predictor, parsers (MRZ, receipts, vCard), filename templates; rules engine (v1.1+) |
| JVM Android | Robolectric | Repositories, DataStore, WorkManager test driver |
| Instrumented | AndroidX Test | Room 3 migrations and FTS5 queries (incl. `sqlite_version()` and `compile_options`), MuPDF JNI façade, CameraX smoke; Keystore/Tink (v1.1+) |
| UI | Compose UI tests | Key flows (scan → review → share, search; fill & sign and merge from v1.1) |
| Screenshot | Roborazzi 1.76.0 | Design system and key screens × light/dark × glass tier (full, reduced, frosted) × RTL × 200 % font |
| Imaging golden | Custom harness | Filters, warp; dewarp (v1.1+): perceptual diff thresholds; preview/export parity |
| OCR quality | Eval harness (nightly) | CER/WER per script on curated sets; regression alarms |
| PDF interop corpus | qpdf `--check`, pdf.js, Acrobat (manual), MuPDF round-trips; veraPDF (PDF/A) and EU DSS (PAdES) from v1.1+ | v1.0: scan-PDF output (JPEG passthrough, G4, invisible text layer selection and search). v1.1+: annotations, forms, redaction, signatures, compression round-trips |
| Build gates | CI checks | `foss` classpath free of `com.google.android.gms`, ML Kit and Firebase; license allowlist (code and models); every shipped model runs on the reduced-operator ORT build; ORT telemetry compiled out |
| Fuzzing | libFuzzer (nightly) | Our JNI boundary, recipe/manifest parsers, importers |
| Performance | Macrobenchmark, Microbenchmark | Budgets in §16 as CI gates |
| Privacy | Egress test | Fresh install + core flows → zero network calls (NFR-PRIV) |
| Accessibility | Compose a11y checks / ATF | Labels, touch targets, contrast |
| Architecture | Module-graph assertions (+ Konsist) | Layering rules in §5.2 |

---

## 19. Observability
- **No analytics SDKs.** Opt-in crash reporting via **ACRA** (both flavors; endpoint = email or a
  self-hosted Acrarium), with PII scrubbing and a preview before sending.
- Play Console vitals (ANR/crash rates) need no SDK.
- An in-app **diagnostics** screen: engine versions, model inventory, job queue state, the last N log
  lines (ring buffer), and "export diagnostics" (user-initiated, reviewable).

---

## 20. Licensing and AGPL compliance
- The app is licensed **AGPL-3.0** (SPDX expression to be confirmed as `AGPL-3.0-or-later`, matching MuPDF).
  Source is public; Settings has a "Source code" link and a third-party licenses screen generated at build
  time.
- **License gate in CI** (e.g. `app.cash.licensee`): an allowlist of compatible licenses (Apache-2.0, MIT,
  BSD, MPL-2.0, AGPL/GPL-3.0-compatible, ISC, Zlib, IJG, and OFL-1.1 for fonts) for each flavor's
  classpath and native libraries. Models carry license metadata in the manifest and are checked too.

| Component | License | Notes |
|---|---|---|
| MuPDF | AGPL-3.0 | Engine; drives app license. Writes scan PDFs from v1.0 |
| OpenCV + KleidiCV | Apache-2.0 | Slim from-source build (4.14: `core`, `imgproc`, `photo`) with the KleidiCV HAL |
| ONNX Runtime | MIT | The only ML runtime in v1.0 ([ADR-0009](adr/0009-onnx-runtime-ml.md)); from source, telemetry compiled out |
| LiteRT | Apache-2.0 code, but the 2.x Maven package bundles a closed-source GPU accelerator | **Not used in v1.0.** Only an all-source build could ship in `foss` (ORT fallback option) |
| Document corner detector (DocQuadNet-256 baseline) | Apache-2.0 (weights) | Fine-tuned in-house; training-data licenses checked before release |
| PP-LCNet_x1_0_doc_ori, PP-LCNet_x0_25_textline_ori | Apache-2.0 | Page and text-line orientation |
| PaddleOCR models (PP-OCRv5 / PP-OCRv6) | Apache-2.0 | Confirm per model |
| Tesseract + tessdata, Tesseract4Android | Apache-2.0 | Optional download for scripts PaddleOCR lacks |
| zxing-cpp | Apache-2.0 | Barcodes, both flavors |
| libjpeg-turbo | IJG + BSD-3-Clause + Zlib | JPEG encoding |
| jpegli | BSD-3-Clause | If spike S11 adopts it |
| Mona Sans | OFL-1.1 | Bundled font |
| Haze, Metro, Coil | Apache-2.0 | |
| BouncyCastle | MIT-style | (v1.1+) |
| Tink | Apache-2.0 | (v1.1+), deferred from v1.0 |
| SQLCipher (community) | BSD-style | (v1.1+), deferred from v1.0 |
| sqlite-vec | MIT / Apache-2.0 | (v1.1+) If adopted |
| Signal FTS5 tokenizer | AGPL-3.0 | Only if 1–2-character CJK search needs it (§7.6) |
| fastText `lid.176.ftz` | CC-BY-SA-3.0 | **Not shipped** until a license check clears it (§12.2) |
| Bergamot models | MPL-2.0 (verify per model) | |
| AndroidX, Kotlin, Ktor, AppAuth | Apache-2.0 | |
| MSAL | MIT | |
| LiteRT-LM | Apache-2.0 | (v1.1+) LLM runtime candidate; S9 checks that it builds without closed parts |
| Qwen3 0.6B/1.7B | Apache-2.0 | Mid-tier LLM |
| Gemma 4 (E2B/E4B) | Apache-2.0 (reported; **verify in S9**) | Flagship-tier LLM |
| multilingual-e5-small / granite-embedding-107m | MIT / Apache-2.0 | Embeddings (`foss`) |
| PP-StructureV3, Granite-Docling-258M | Apache-2.0 | Layout |
| GLiNER multi-PII | Apache-2.0 | PII detection |
| Moonshine; Kokoro-82M; Piper | MIT; Apache-2.0; GPL-3.0 (AGPL-compatible) | Speech |
| Florence-2; SmolVLM2 | MIT; Apache-2.0 | Captions / alt text |
| libtiff | libtiff license (permissive) | (v1.1+) TIFF export |
| pdf.js | Apache-2.0 | XFA fallback (P2) |
| c2pa-rs | MIT / Apache-2.0 | Content credentials (P2) |
| ML Kit, Gemini Nano | **Proprietary** | **Not used in either flavor in v1.0.** Later, `play` only, **after legal review** |
| EmbeddingGemma, Gemma 3/3n, FunctionGemma | Gemma Terms (not OSI) | `play` only, optional |
| DocAligner LC050 (DocsaidLab) | Weight license not stated | **Not used** unless the license is clarified |
| DocTr / DocTr++ | "All Rights Reserved", non-commercial | **Not used** |
| LayoutLMv3, Nougat/Surya weights, Llama | Non-commercial / community licenses | **Not used** |

**Risk:** shipping proprietary ML Kit inside an AGPL binary that includes Artifex's MuPDF is legally
grey. We cannot grant ourselves a linking exception for MuPDF's code. v1.0 avoids the question: `play`
ships the same open engines as `foss`, and nothing in v1.0 needs ML Kit
([ADR-0009](adr/0009-onnx-runtime-ml.md)). It returns only if a later `play` feature proposes a
proprietary accelerator, and that needs a review first.

---

## 21. ADR index
See [docs/adr](adr/README.md): 0001 Compose/Nav3/UDF (DI part superseded by 0008) · 0002 MuPDF
(amended: writes scan PDFs from v1.0) · 0003 OSS-first ML (runtime superseded by 0009) ·
0004 Non-destructive scans · 0005 No backend v1 · 0006 Flavors (amended) · 0007 Tink + Keystore (amended:
deferred from v1.0) · 0008 Metro DI · 0009 ONNX Runtime as the single ML runtime · 0010 Room 3 + FTS5
search and typed DataStore · 0011 Quiet glass on Haze in three tiers · 0012 CameraX capture with
decoupled detection · 0013 Toolchain, SDK levels and from-source native builds.

Planned ADRs:
- vector search (sqlite-vec vs native scan)
- `foss` Google Drive auth path
- isolated-process PDF parsing
- cache image format (WebP vs AVIF)
- embedding model choice
- on-device LLM runtime, device tiers and default models (after S9)
- `contract` AAR license (Apache-2.0 proposal)
- presets as updatable data packs
- `foss-offline` variant

---

## 22. Risks and Phase-0 technical spikes
Run every spike on a Pixel 6a and a Galaxy A55 in release builds, plus a 3 GB device for memory and
fallback tiers, and an API 30–32 device where marked. No public measurement exists on either reference
device for detector frame time, OCR seconds per page, glass cost, camera open time or the size of a
reduced-operator ORT build, so the v1.0 spikes are the critical path: S1 (v1.0 part), S3, S4, S5, S7,
S8, S11 and S12–S16. S2, S6, S9 and S10 run before the release that needs them (v1.1+). Revised and new
spikes come from the [tech-stack research](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/research/reports/Android%20scanner%20MVP%20tech%20stack.md),
with S1 and S11 adapted to MuPDF as the v1.0 writer.

| ID | Spike | Question to answer | Exit criterion |
|---|---|---|---|
| S1 (revised) | MuPDF on Android | v1.0: from-source build with `TOFU`/`TOFU_CJK`; `mupdf-android-fitz` vs the C API behind our own JNI; writer throughput and memory for a 300-page export. v1.1+: JNI façade for reading, tile rendering performance, memory | v1.0: writer path chosen; 20-page searchable PDF export < 3 s with renders cached (NFR-PERF-008). v1.1+: 500-page PDF first page < 300 ms; smooth 120 Hz scroll on reference device |
| S2 (v1.1+) | PAdES via MuPDF | SubFilter patch, CMS via BouncyCastle + Keystore, TSA, DSS/LTV | Signature reported valid by EU DSS validator and Acrobat (B-B, B-T, B-LT) |
| S3 (revised) | OCR bake-off on ORT | CER/WER and word-box IoU on photographed A4 pages per target script, for PP-OCRv5 mobile vs PP-OCRv6 tiny/small vs Tesseract 5.5 fast; seconds per page; peak RSS on the 3 GB device; thread count; reading-order accuracy of the XY-cut pass; script/language detection approach for FR-OCR-002 | Default det/rec chosen per script; Latin page < 1.5 s (NFR-PERF-005; the research estimates 2–5 s, so a miss goes back to the PRD); peak RSS within the 300 MB batch budget; FR-OCR-002 approach chosen |
| S4 (revised) | Detector and tracking | ORT inference time per pass for the DocQuadNet baseline and an LC050-class model at 192 and 256 px, 2 vs 4 threads, default CPU EP vs XNNPACK; end-to-end analysis time per frame (Y-plane hand-off, inference, LK tracking); overlay frame rate; detection Hz under sustained thermal load over 10 minutes; corner error and detection rate per mode (document, ID card, book, whiteboard, receipt) on an in-house set with low-contrast and small-document cases | Overlay ≥ 24 fps with ≤ 41.7 ms analysis frames; ≥ 95 % detection; no thermal throttling to below 10 Hz |
| S5 (revised) | Search on Room 3 | `BundledSQLiteDriver` wired into Room 3 via `setDriver()` (inferred from the docs; no Room 3 example found); `sqlite_version()` and `compile_options` in released `sqlite-bundled` 2.7.1; trigram `remove_diacritics` support; index size per 1,000 OCR pages for both FTS5 tables; query latency for word, prefix, substring and 1–2-character CJK fallback; Room 3's and the zxing-cpp wrapper's minSdk. (v1.1+) `sqlite-vec` loading via `addExtension` | Queries < 150 ms on 10 k pages; index size recorded for a 10 k-page library and accepted. (v1.1+) Vector top-k < 100 ms on 100 k chunks |
| S6 (v1.1+) | Google Drive | `drive.file` folder UX; `foss` auth path without Play Services | A working upload in both flavors |
| S7 (revised) | Filter speed and parity | Filter switch time with AGSL on API 33+ and the native downscaled path on an API 30–32 device; perceptual diff preview vs full-res export for each filter; full-res export time per page; shadow normalization quality against ML Kit "Full" mode on a shadowed-page set | Switch < 100 ms on all tiers (else add GLES 3); parity under threshold |
| S8 (revised) | Size budget | Per-ABI `.so` sizes for slim MuPDF (`TOFU`, `TOFU_CJK`, unneeded parts off), reduced-ops ORT, slim OpenCV + KleidiCV, zxing-cpp, `sqlite-bundled` and libjpeg-turbo; whether MuPDF can use our libjpeg-turbo instead of its bundled libjpeg; bundled model bytes; total `foss` per-ABI APK and `play` base download | `foss` per-ABI APK < 45 MB; `play` base < 30 MB |
| S9 (v1.1+) | On-device LLM tiers | LLM runtime (LiteRT-LM only if it builds without the closed GPU accelerator, else llama.cpp) with Qwen3-0.6B / Gemma 4 E2B: license confirmation, memory, tokens/s, battery on T1/T2 devices; extraction accuracy with constrained JSON | Runtime, tier thresholds and default models chosen; Gemma 4 license confirmed |
| S10 (v1.1+) | Scan-for-result interop | `GET_CONTENT` from Chrome file inputs, `IMAGE_CAPTURE` callers, ODK Collect external-app flow, WhatsApp/Gmail attach | Result accepted by each caller; size cap honored |
| S11 (revised) | "Fit under X" and the MuPDF writer | Prediction error of the sample-encode estimator across 50 KB–25 MB targets and document types; libjpeg-turbo vs jpegli bytes at equal quality; MuPDF output (JPEG bytes passed through unchanged, G4 pages, render-mode-3 layer with the glyphless font) against qpdf `--check`, pdf.js, Acrobat and MuPDF round-trips (veraPDF PDF/A-2b is informational until PDF/A ships); text selection and search on the invisible layer; identical bytes from the reproducible option | Prediction within ± 15 %; all validators pass; 2-page certificate legible at 200 KB; embedded JPEG bytes identical to the encoder output |
| S12 (new) | Camera open and capture latency | Shortcut/orb → first preview frame, warm and cold; `ProcessCameraProvider` init with and without the camera limiter; hardware level and `isZslSupported()` on both devices; shutter → cropped preview from the analysis frame; shutter → full-res JPEG; `CameraXViewfinder` vs `PreviewView`; EXTERNAL vs EMBEDDED cost; minimum focus distance and zoom range below 1.0 on the A55 | Warm entry < 700 ms; shutter → cropped preview < 400 ms; viewfinder choice made |
| S13 (new) | Cold start and jank | TTID and TTFD cold and warm with Baseline and Startup Profiles; Metro graph init; Home cached-first-page strategy; `FrameTimingMetric` P50/P90/P99 for library scroll, review screen and camera with overlay; effect of the SlotTable, cache-window and `OptimizeNonSkippingGroups` flags | Cold start < 500 ms on both devices; ≥ 99 % jank-free frames per journey |
| S14 (new) | Quiet glass cost | P90/P99 frame overrun with dock + resume card blurred over a scrolling grid at 60 and 120 Hz; Xclipse 530 GPU time; Haze Performance vs Balanced; real blur vs frosted tint over the live viewfinder; flicker in shared-element and sheet transitions; tier selection under battery saver and reduced transparency | Glass adds ≤ 2 ms P90 per frame; zero transition artifacts; frosted tier on 3 GB devices verified |
| S15 (new) | Batch memory on 3 GB | Peak PSS during a 50-page capture with background warp, filter and OCR; worker concurrency 1 vs 2; ORT session residency and `onTrimMemory` release; low-memory-killer events | Peak PSS < 300 MB; no lost pages after process kill |
| S16 (new) | F-Droid reproducibility | Reproducibility of `baseline.prof`/`.profm` and R8 output across machines; from-source builds of ORT, OpenCV, zxing-cpp, libjpeg-turbo and MuPDF inside an F-Droid recipe; ORT telemetry absent; `foss` runtime classpath free of `com.google.android.gms`, ML Kit and Firebase | Bit-identical rebuild; CI license and classpath gates green |

| Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|
| OSS OCR/detection quality below incumbents | M | H | Spikes S3/S4, model fine-tuning, eval harness, engine plug-ins |
| No public on-device numbers for the reference devices (detector, OCR, glass, camera open, ORT size) | H | H | v1.0 spikes S3, S4, S8 and S12–S15 run first, on both reference devices |
| OCR slower than the PRD budget on CPU (estimate 2–5 s/page vs 1.5 s) | M | M | S3 bake-off (PP-OCRv6 tiny, threads); background OCR never blocks the UI; revisit NFR-PERF-005 with data |
| CPU-only ML has no accelerator headroom | M | M | Detector at 10–15 Hz with tracking (ADR-0012); XNNPACK EP measured in S4; ncnn fallback |
| MuPDF JNI memory/threading bugs | M | H | Actor model, display lists, stress tests, isolated process |
| MuPDF adds size to the v1.0 APK | M | M | `TOFU`/`TOFU_CJK` and other optional parts off; S8 size gate |
| Young dependencies (Metro single maintainer, Haze 2.0, Room 3) | M | M | Documented fallbacks: Hilt 2.60.1, `GlassSurface` wrapper over Haze 1.7.3 or tint, Room 2.x with raw FTS5 |
| PAdES interoperability issues | M | M | Spike S2, validator corpus, upstream patches |
| Scope creep (very large catalog) | H | H | Strict phase gates, P0 discipline, ADRs for additions |
| Play/AGPL/ML Kit licensing | L | M | No ML Kit or LiteRT in v1.0; legal review before any later proprietary accelerator |
| Device/camera fragmentation | H | M | CameraX quirks, Camera2 facade, default logical camera first, device lab, Test Lab matrix, user-reported device profiles |
| App size growth | M | M | On-demand models/fonts, Latin-only bundled OCR, per-ABI splits, size gate in CI |

---

## 23. Traceability (PRD area → architecture)
| PRD area | Modules | ARD sections |
|---|---|---|
| Capture (FR-CAP) | `feature:camera`, `engine:imaging` | §8 |
| Enhance & edit (FR-EDT) | `feature:editor`, `engine:imaging` | §7.4, §8 |
| OCR (FR-OCR) | `engine:ocr`, `core:database` | §9, §12, §7.6 |
| Smart organization (FR-AI) | `engine:ai`, `feature:inbox`, `core:domain` | §7.2 (suggestions), §9, §12 |
| Generative assistant (FR-GEN) | `engine:ai` (`LlmGateway`), `feature:assistant` | §12.2–12.3 |
| Automation (FR-WFL) | `core:domain` (rules, recipes), `feature:automation`, `app` (automation API) | §13.6, §14 |
| Regional packs (FR-REG) | `core:presets`, `feature:phototools`, `engine:ai` | §5.1, §10 (optimizer), §11.4 |
| Viewer (FR-VWR) | `feature:viewer`, `engine:pdf` | §10 |
| Annotation & review (FR-ANN) | `feature:viewer`, `engine:pdf` (annotations), androidx.ink | §6, §10 |
| PDF tools (FR-PDF) | `feature:pdftools`, `engine:pdf` | §10 (incl. "Fit under X" optimizer) |
| Forms (FR-FRM) | `feature:forms`, `engine:pdf` | §10 |
| Signatures (FR-SIG) | `feature:sign`, `engine:signing`, `engine:pdf` | §11 |
| Conversions (FR-CNV) | `engine:office`, `engine:pdf`, `core:data` export | §10, §13.1 |
| Library (FR-LIB) | `feature:library`, `feature:search`, `feature:vault` | §7 |
| Send-To (FR-SND) | `feature:sendto`, `destinations:*` | §13 |
| Security (FR-SEC) | `core:security` | §15 |
| UX (FR-UX) | `core:designsystem`, `core:ui`, `app` | §6, §16 |
| Integrations (FR-INT) | `app` (intents, provider, shortcuts), `contract` | §13.6, §15.2, §15.4 |
