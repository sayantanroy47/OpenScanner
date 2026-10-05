# OpenScanner: Architecture Requirements & Design (ARD)

| | |
|---|---|
| **Status** | Draft v0.1 |
| **Date** | 2026-10-05 |
| **Owner** | @sayantanroy47 |
| **License** | AGPL-3.0 |
| **Related** | [PRD](PRD.md) · [ADRs](adr/README.md) · [Research](research/2026-10-market-and-user-research.md) |

---

## 1. Purpose and scope

This document defines the architecture of the OpenScanner Android app: the drivers (quality
attributes and constraints), the structure (modules, layers, data), the runtime behaviour (pipelines,
jobs, flows) and the cross-cutting concerns (security, performance, testing, delivery, licensing).
It satisfies the requirements in the [PRD](PRD.md); requirement IDs (`FR-*`, `NFR-*`) refer to it.
Individual decisions are recorded as [ADRs](adr/README.md).

Out of scope: a server backend (see [ADR-0005](adr/0005-no-backend-v1.md)), iOS, desktop.

---

## 2. Architectural drivers

### 2.1 Key functional drivers
| Driver | PRD refs | Architectural impact |
|---|---|---|
| Real-time capture with live detection and auto-capture | FR-CAP-* | Native imaging + LiteRT on a frame-dropping analysis pipeline |
| Non-destructive editing of scans | FR-EDT-007 | Original + recipe model, render caches, export-time composition ([ADR-0004](adr/0004-non-destructive-scan-model.md)) |
| Full PDF toolkit incl. forms, redaction, PAdES | FR-VWR/PDF/FRM/SIG-* | MuPDF native engine with an engine-actor concurrency model ([ADR-0002](adr/0002-mupdf-pdf-engine.md)) |
| OCR, classification, extraction, semantic search | FR-OCR/AI-* | Pluggable engines, background job graph, FTS5 + vector index ([ADR-0003](adr/0003-oss-first-ml-engines.md)) |
| One-tap Send-To and many destinations | FR-SND-* | Export pipeline + destination plugin SPI + durable upload queue |
| "Fit under X" size presets | FR-PDF-005, FR-REG-IN-001 | Size-predicting export optimizer shared by share, save, upload and scan-for-result |
| Scan-for-result and automation API | FR-INT-002, FR-WFL-004 | Exported, permission-guarded entry points returning content URIs |
| Rules, recipes, automation | FR-WFL-* | Declarative rules engine and recipe runner on the job infrastructure |
| Trust-first AI (review inbox, grounding) | FR-AI-002, NFR-AI-* | Suggestion store + validators between engines and the document model |
| Hybrid generative AI | FR-GEN-* | `LlmGateway` with device tiers, privacy firewall and injection sanitizer |
| Vault, app lock, encrypted secrets | FR-SEC-* | Key hierarchy on Keystore + Tink + SQLCipher ([ADR-0007](adr/0007-tink-keystore-crypto.md)) |

### 2.2 Quality attributes (prioritized)
| # | Attribute | Scenario (stimulus → measurable response) |
|---|---|---|
| Q1 | **Performance** | On a mid-range reference device (Pixel 6a / Galaxy A55 class): cold start → interactive home < 500 ms; widget → camera preview < 700 ms; detection overlay ≥ 24 fps; shutter → cropped preview < 400 ms; filter switch < 100 ms; 500-page PDF first page < 300 ms; ≥ 99 % jank-free frames. |
| Q2 | **Privacy** | Fresh install, core flows exercised → **0** network requests. Every egress afterwards is user-initiated or user-configured and recorded in the egress log. |
| Q3 | **Data safety** | Process killed mid-save or mid-capture → no corrupted documents and no lost captured pages; worst case is a recoverable draft. |
| Q4 | **Security** | Lost device, attacker without the screen lock → vault, signatures, tokens and digital IDs unreadable. Malicious PDF → no code execution outside the parsing sandbox; the app keeps running. |
| Q5 | **Modifiability** | Adding a new destination, OCR engine, filter or capture mode touches one module plus DI wiring, with no changes to feature modules. |
| Q6 | **Portability** | Runs on minSdk 26 → latest, arm64/armv7/x86_64, phones/foldables/tablets/ChromeOS; degrades gracefully without GPU/NPU delegates or AGSL. |
| Q7 | **Licensing compliance** | `foss` build contains only OSI-compatible code and models (CI-enforced). AGPL obligations met. |
| Q8 | **Testability** | Engines run in JVM/instrumented tests with fixtures; imaging has golden-image tests; perf gates run in CI. |

### 2.3 Constraints
- **C1** Android only. Kotlin + Compose ([ADR-0001](adr/0001-kotlin-compose-nav3-udf.md)).
- **C2** AGPL-3.0, MuPDF engine ([ADR-0002](adr/0002-mupdf-pdf-engine.md)).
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
    clouds["User's cloud & servers<br/>Drive · OneDrive · Dropbox · Box<br/>WebDAV/Nextcloud · SFTP · SMB · S3"]
    tsa["Timestamp authorities (RFC 3161)<br/>OCSP / CRL responders"]
    llm["Opt-in LLM provider<br/>(user's own key or LAN endpoint)"]
    models["Model & language-pack hosting<br/>GitHub Releases / Play Asset Delivery"]
    printers["Printers / network scanners<br/>(Android print, eSCL)"]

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
        screens["Feature screens<br/>camera · editor · library · viewer · pdf tools · sign · send-to · settings"]
        widgets["Glance widgets · QS tile · shortcuts"]
    end
    subgraph Domain["Domain"]
        usecases["Use cases / interactors"]
        rules["Rules engine"]
        jobs["Job orchestrator (WorkManager)"]
    end
    subgraph Data["Data"]
        repos["Repositories"]
        db[("Room DB<br/>(bundled SQLite: FTS5, vectors)")]
        vaultdb[("Vault DB<br/>SQLCipher")]
        files[("App-specific files<br/>originals · renders · PDFs · caches")]
        prefs[("Proto DataStore")]
        secrets["Secrets store<br/>(Tink + Keystore)"]
    end
    subgraph Engines["Engines (no UI deps)"]
        imaging["engine:imaging<br/>C++ / OpenCV / LiteRT"]
        pdf["engine:pdf<br/>MuPDF (JNI)"]
        ocr["engine:ocr<br/>PP-OCR / Tesseract"]
        ai["engine:ai<br/>classify · extract · embed · LlmGateway"]
        signing["engine:signing<br/>BouncyCastle PAdES"]
        office["engine:office<br/>OOXML writer"]
    end
    subgraph Out["Outbound adapters"]
        dest["destinations:*<br/>(plugin SPI)"]
        provider["DocumentsProvider<br/>(expose library)"]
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
| App | `app` | Activity, Navigation 3 graph, DI root, flavor wiring, widgets/tile/shortcut entry points |
| Core | `core:model` | Pure Kotlin domain models (Document, Page, Recipe, Tag, Rule…) |
| | `core:common` | Dispatchers, Result types, logging, time, utilities |
| | `core:designsystem` | Theme tokens, Material 3 Expressive components, motion and haptics specs, icons |
| | `core:ui` | Shared composables (page thumbnail, document card, empty states, undo snackbar host) |
| | `core:database` | Room DB, DAOs, FTS/vector tables, migrations |
| | `core:datastore` | Proto DataStore (settings) |
| | `core:data` | Repositories (single source of truth), file store, export cache |
| | `core:domain` | Use cases, rules engine, job definitions |
| | `core:security` | Key hierarchy, Tink wrappers, app lock, vault crypto, egress log |
| | `core:testing` | Fakes, fixtures, test rules, golden-image utils |
| Engines | `engine:imaging` | Native C++ (OpenCV slim, NEON) + LiteRT: detection, warp, filters, dewarp, enhance |
| | `engine:pdf` | MuPDF build + Kotlin façade (render, text, annots, forms, redact, pages, save) |
| | `engine:ocr` | `OcrEngine`/`LayoutEngine`/`TableEngine` + PP-OCR, Tesseract impls |
| | `engine:ai` | Classifier, extractors, embedder, translator, `LlmGateway`, model registry/store |
| | `engine:signing` | Digital-ID store, PKCS7 signer/verifier (BouncyCastle), TSA/OCSP/CRL clients |
| | `engine:office` | DOCX/XLSX/PPTX/HTML/Markdown/EPUB writers from our layout model |
| | `core:presets` | Versioned **data packs** (no app release needed): portal/exam size presets, ID-photo specs, document-type and PII patterns, trust-list sources, naming templates |
| Features | `feature:camera`, `feature:editor`, `feature:library`, `feature:search`, `feature:inbox` (AI suggestions review), `feature:viewer`, `feature:pdftools`, `feature:forms`, `feature:sign`, `feature:sendto`, `feature:automation` (rules, recipes), `feature:assistant` (GEN), `feature:phototools` (exam/ID photo, masking), `feature:vault`, `feature:settings`, `feature:onboarding` | One user-facing area each: screens + ViewModels |
| Entry points | `app` intent handlers: share target, VIEW, scan-for-result (`GET_CONTENT`, `IMAGE_CAPTURE`, `SCAN`), automation API; `contract` library | See §13.6. `contract` is a tiny AAR so any app can call the scanner. Proposed license: Apache-2.0 (it contains no AGPL code) |
| Destinations | `destinations:api` + `destinations:{saf,gdrive,onedrive,dropbox,box,webdav,sftp,smb,s3,email,…}` | Destination SPI and implementations |
| Flavor | `src/foss`, `src/play` source sets (+ `play`-only modules, e.g. `engine:ocr-mlkit`) | Flavor-specific bindings ([ADR-0006](adr/0006-foss-and-play-flavors.md)) |
| Build | `build-logic` | Gradle convention plugins (android-library, feature, engine-native, compose, hilt, test) |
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
   via Hilt multibindings.
5. Flavor-specific implementations are bound in flavor DI modules. Feature code sees interfaces only.

---

## 6. Presentation architecture

- **Single Activity**, Compose UI, **Navigation 3**: the back stack is a `SnapshotStateList` of
  serializable keys, persisted with `rememberSaveable`. Scenes provide list-detail and supporting-pane
  layouts on medium/expanded windows. Predictive back is wired for every destination.
- **UDF per screen:** `ViewModel` exposes `StateFlow<UiState>` (immutable, `@Immutable`/`@Stable`),
  accepts `onAction(Action)`, and emits one-shot `Effect`s via a `Channel`. Long work never runs in
  ViewModels: they call use cases that enqueue jobs or call engines on background dispatchers.
- **Design system** (`core:designsystem`): color, type, shape and elevation tokens; Material 3
  Expressive components; a **motion spec** (spring parameters per interaction class); a **haptics spec**
  (capture, edge snap, page drop, success, error); dynamic color and AMOLED dark theme.
- **Shared-element transitions:** thumbnail → editor → viewer use `SharedTransitionLayout` with stable keys (`page/{id}`).
- **Image loading:** Coil 3 with custom `Fetcher`s for page renders and PDF page thumbnails (backed by
  `engine:pdf`). Hardware bitmaps for display; a memory cache sized by device class.
- **Compose performance rules:** stable UI models only; `key`/`contentType` on every lazy list; no
  allocation-heavy work in composition; `derivedStateOf` for scroll-derived state; Baseline Profiles cover
  the startup, library scroll, camera and viewer journeys.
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

Other tables:
- `folder`
- `signature_asset`: encrypted file ref; kind = signature / initials / stamp
- `digital_id`: alias; source = PKCS12 / KEYCHAIN / SELF; subject; notAfter; keystore alias
- `egress_log`: ts, category, endpoint host, bytes, documentId?
- `rule_log`, `search_history`
- `export_preset`: "Fit under X", portal and court presets; user presets plus ones from `core:presets`
- P1 tables:
  - `correspondent`
  - `custom_field_def` / `custom_field_value`
  - `person` (people and assets) + `document_person`
  - `document_link` (related documents)
  - `recipe` (PDF tool chains)
  - `kit` (application kits)
  - `classifier_example` (on-device personalization)

The vault has its own SQLCipher DB with the same schema subset plus its own FTS index.

**Suggestion lifecycle (FR-AI-002, NFR-AI-001):**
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
  vault/…                            # same layout, StreamingAead-encrypted
cache/
  export/{specHash}.{pdf|zip|docx…}  # disposable export artifacts
  tiles/…                            # PDF tile cache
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
- PDF saves are incremental by default (required for signed documents). Full rewrites (compress, garbage
  collect) write to temp and atomically replace, keeping the previous version as a snapshot.
- A startup recovery task (deferred, low priority) reconciles orphan files and rows.

### 7.6 Search
- **Bundled SQLite** (`androidx.sqlite:sqlite-bundled` driver with Room) gives a consistent SQLite
  version on all API levels: FTS5 with the `unicode61 remove_diacritics 2` tokenizer, plus the `trigram`
  tokenizer for CJK and partial matches.
- FTS rows: `(documentId, pageId, title, tags, text)`. Snippets and highlight offsets map back to word
  boxes for on-image hit highlighting.
- **Vectors** (semantic search, P1): page/paragraph chunks embedded on-device. Preferred: the
  `sqlite-vec` extension loaded into the bundled SQLite. Fallback: a brute-force native (NEON) cosine
  scan over a memory-mapped float16 matrix, which is fast enough for 100 k chunks (spike S5).

---

## 8. Capture and imaging pipeline

```mermaid
sequenceDiagram
    autonumber
    participant Cam as CameraX
    participant An as Analyzer (bg executor)
    participant Det as engine:imaging (native + LiteRT)
    participant VM as CameraViewModel
    participant St as core:data FileStore
    participant Jobs as Job orchestrator

    Cam->>An: YUV frame (≈640 px, KEEP_ONLY_LATEST)
    An->>Det: detectQuad(frame) — zero-copy direct buffer
    Det-->>An: quad + confidence + sharpness + glare
    An->>VM: smoothed quad (EMA/Kalman), stability state
    VM-->>VM: stable ≥ N ms & sharp & focused → auto-capture
    VM->>Cam: takePicture (max quality / ZSL)
    Cam-->>VM: JPEG bytes
    VM->>St: persist original (atomic) + page row (draft)
    VM->>Det: warp + filter at preview res
    Det-->>VM: preview bitmap (≤ 400 ms)
    VM->>Jobs: enqueue render(full-res) → OCR → classify → …
```

- **Detection:** a small LiteRT segmentation/corner model (int8, < 3 MB) on the GPU delegate (CPU
  XNNPACK fallback), with a classic OpenCV contour detector as fallback and verifier. Quads are smoothed
  over time; stability, sharpness (variance of Laplacian), glare (specular blob ratio) and exposure drive
  auto-capture and the "Retake?" nudge.
- **Frame budget:** no per-frame allocation (pooled buffers), direct `ByteBuffer`s through JNI, analysis
  throttled by thermal status (`PowerManager.getCurrentThermalStatus`).
- **Mode plug-ins:** each capture mode (`Document`, `IdCard`, `Book`, `Receipt`, `Whiteboard`,
  `BusinessCard`, `Barcode`, …) implements a `CaptureMode` interface: detector config, guide overlay,
  post-processing (e.g. ID front/back composition at true size, book spine split), default filter and
  default tags. New modes don't touch the camera core.
- **Lens selection (FR-CAP-006):** at camera open, enumerate back cameras (including physical cameras
  behind a logical multi-camera, via Camera2 interop) and score them by
  `LENS_INFO_MINIMUM_FOCUS_DISTANCE`, resolution and field of view. Prefer the lens that can focus at
  about 15 cm. Learned choices are cached per device model. Focus lock and refocus-before-capture use
  `FocusMeteringAction`. A device-quirks table (in `core:presets`) fixes known bad defaults.
- **Guidance engine (FR-CAP-004/005):** one state machine turns detector signals (distance from quad
  area, exposure, motion, glare, edge cut-off) into hints. The same hints drive on-screen chips, TalkBack
  announcements and optional TTS/haptic patterns.
- **Shutter sound:** off only when the user chooses it *and* the platform allows it (on API 33+ check
  `MediaActionSound.mustPlayShutterSound()`; otherwise use regional defaults from the device).
- **Scan continuation and drafts:** the capture session is a draft document from the first frame
  (§7.5). Reopening within the continuation window offers to append to the last document.
- **Filters:** implemented once in C++ (export path). The live preview uses AGSL `RuntimeShader`
  equivalents on API 33+ and downscaled native renders below 33. The **Auto** filter classifies each
  page (color / gray / B&W) from its saturation histogram and text-to-image ratio.
- **Models (initial):** doc detector, orientation classifier, doc-type image classifier (P0); dewarp,
  enhance/super-resolution, handwriting removal, inpainting, moiré removal (P1). See §12.4 for delivery.

---

## 9. Background processing: the job graph

```mermaid
flowchart LR
    capture["Page captured / imported"] --> render["Render<br/>(full-res, recipe)"]
    render --> ocr["OCR<br/>(words + boxes)"]
    ocr --> classify["Classify<br/>(image + text)"]
    classify --> extract["Extract fields<br/>(receipt, card, ID, dates)"]
    extract --> embed["Embed chunks<br/>(P1)"]
    ocr --> index["Index FTS"]
    embed --> index
    index --> rules["Evaluate rules"]
    rules --> name["Auto-name / tag / move"]
    rules --> reminders["Reminders"]
    rules --> upload["Enqueue uploads"]
```

- Built on **WorkManager**, one unique work chain per document (`doc-pipeline-{docId}`), with
  `APPEND_OR_REPLACE` so re-edits supersede stale work.
- Every worker is **idempotent**, keyed by `(pageId, inputHash, engineVersion)`. Outputs are written
  atomically, so re-running is always safe.
- **Priorities:** work the user is waiting on (an export or share in progress) runs **expedited**;
  everything else runs with normal priority. Heavy steps (embedding, enhancement) require
  `batteryNotLow`.
- **Foreground services:** uploads and backups use the `dataSync` type with a progress notification.
  Local processing normally runs without a foreground service; long user-initiated batches (e.g. OCR of
  a 300-page PDF) are promoted with `setForeground`.
- **State to UI:** workers update `processingState` in Room. The UI observes Room (single source of
  truth), so no event bus is needed.
- **Background AI uses LiteRT models only.** Gemini Nano (ML Kit GenAI) runs only while the app is the
  foreground app, and it has quotas, so it is reserved for interactive `GEN` features. Classification,
  extraction and embedding in the job graph always use LiteRT models, which work in both flavors.
- **Outputs become suggestions:** classify and extract write `SUGGESTION` rows (§7.2), and rules act only
  on applied values.

---

## 10. PDF engine (MuPDF integration)

- **Build:** MuPDF is a pinned git submodule (`third_party/mupdf`) built with the NDK for arm64-v8a,
  armeabi-v7a and x86_64. Configuration: JS (mujs) enabled for form calculations; font set slimmed
  (Base-14 + Noto Sans subset). CJK and other large fonts are downloaded on demand or taken from system
  fonts. Native builds are cached in CI.
- **Concurrency model:**
  - Each open document gets a **document actor**: a single-threaded coroutine dispatcher
    (`limitedParallelism(1)`) for all mutations and object access.
  - **Rendering** uses per-page `DisplayList`s created on the actor and rendered **in parallel** on a
    render pool (display lists are safe to render concurrently with cloned contexts).
- **Viewer:** viewport-driven tiles (256/512 px) with a low-res placeholder → hi-res refinement, an LRU
  tile cache with a `Bitmap` reuse pool, prefetch of the next pages in the scroll direction, and
  cancellation of off-screen work.
- **Memory:** a bounded MuPDF store (`fz_store` limit by device class); `onTrimMemory` drops display
  lists and tiles; large images are decoded subsampled.
- **Saving:** incremental save by default (mandatory once signed); "Optimize/Compress" does a full
  rewrite with garbage collection and image recompression into a temp file, then atomic replace. The
  previous version is kept as a snapshot.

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
| Scan → PDF composition | New document; image XObjects (JPEG passthrough, 1-bit Flate for B&W); invisible text layer (text render mode 3) positioned from OCR word boxes |

**Version pin.** Pin a recent MuPDF release. Features we plan to use arrived across releases (verify at
pin time):
- journal-based undo/redo, `bake` (flatten), font subsetting, page labels, layers (OCG), embedded files
- FDF, ZUGFeRD reading and skew detection (≈ 1.25)
- barcode detection and generation, CSV table extraction and structured-text JSON (≈ 1.26)
- cross-page regex search and Markdown input (≈ 1.28)

**Known gaps and how we fill them**
| Gap | Plan |
|---|---|
| No XFA rendering (upstream won't-fix) | P2: render/fill via pdf.js (Apache-2.0) in a sandboxed WebView, only for XFA documents |
| No PDF/A writer | Our own post-processor: output intent (sRGB ICC), XMP metadata, full font embedding, transparency checks; validated with veraPDF in CI |
| No tagged-PDF (PDF/UA) writer | P2: emit the StructTree + marked content from our layout model (`engine:office` shares the model) |
| No TIFF / JBIG2 encoder | TIFF via libtiff (permissive license) in `engine:imaging`; skip JBIG2 encoding (use 1-bit Flate/CCITT G4) |
| Linearization uncertain in current tools | Verify in spike S1; drop "linearize" if unsupported (P2 anyway) |
| Default signature SubFilter is `adbe.pkcs7.detached` | In-tree patch (§11.3) |

**"Fit under X" optimizer (FR-PDF-005)**
1. A per-page size model predicts output bytes from DPI, color mode and JPEG quality, using fast
   downscaled trial encodes.
2. A search picks the highest-quality combination that fits the budget (bisect on quality per DPI/color
   step, with B&W for text-only pages first).
3. If even the floor setting exceeds the cap, the optimizer proposes an automatic split into N parts.
4. The same optimizer serves images (exam photos and signatures), share, save, upload and scan-for-result.
   The predicted size is shown before export (target accuracy ± 15 %).

**Untrusted-input hardening (P1):** parsing documents from external sources (VIEW intents, imports) can
run in an `isolatedProcess` service that returns rendered tiles and extracted text, so a MuPDF crash or
exploit can't touch app data. MuPDF updates are tracked against CVEs (NFR-SEC).

---

## 11. Digital signatures (PAdES)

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

### 12.2 Implementations and selection
| Capability | `foss` default (OSI-licensed code **and** weights) | `play` optional accelerator |
|---|---|---|
| OCR | PP-OCRv5 mobile (det/cls/rec) on LiteRT; Tesseract 5 for long-tail scripts; script ID for auto-selection | ML Kit Text Recognition v2 (after license review) |
| Layout / tables | PP-StructureV3 / PP-DocLayout; Granite-Docling-258M (page → structured markup) on capable devices; heuristics on OCR boxes as fallback | — |
| Barcodes | ZXing-C++ (or MuPDF's built-in barcode support) | — |
| Classification | Small image CNN + text features → calibrated ensemble; on-device personalization (logistic head / kNN over embeddings) | — |
| Extraction | Rules + layout-aware templates + validators (Luhn, Verhoeff, PAN, MRZ check digits, arithmetic); embedded structured data (GST QR, ZUGFeRD) first; small-LLM fallback with constrained JSON | Gemini Nano (interactive only) |
| PII detection | Regex + checksums; GLiNER multi-PII (Apache-2.0) | — |
| Embeddings | multilingual-e5-small (MIT, 384-d) or granite-embedding-107m-multilingual (Apache-2.0) | EmbeddingGemma (Gemma Terms) |
| Translation | Bergamot models (MPL-2.0) | — |
| Speech | Moonshine (MIT) STT; Android TTS, Kokoro-82M (Apache-2.0) TTS | ML Kit GenAI speech (if adopted) |
| Captions / alt text | Florence-2 (MIT) / SmolVLM2 (Apache-2.0) | ML Kit image description |
| LLM runtime | **LiteRT-LM** (alt: llama.cpp) | AICore / ML Kit GenAI |
| LLM models | Qwen3-0.6B/1.7B (mid tier); **Gemma 4 E2B** (flagship tier; Apache-2.0 reported, verify in S9) | Gemini Nano |

**Do not ship:** LayoutLMv3, Nougat or Surya weights (non-commercial), Llama (community license), Gemma
3/3n, EmbeddingGemma or FunctionGemma in `foss` (Gemma Terms).

**Device tiers** (decided at runtime from RAM, SoC and delegate availability; the user can override):
| Tier | Typical device | Generative capability |
|---|---|---|
| T0 Lite | 2–3 GB | None on device (cloud only if enabled); smaller detection and OCR models; lower analysis fps |
| T1 Standard | 4–6 GB | Small LLM (Qwen3-0.6B class) for extraction, NL → filters and short answers |
| T2 Flagship | ≥ 8 GB | Gemma 4 E2B-class multimodal for summaries, Q&A, explain, command bar |
| T+ Nano | Supported `play` devices | Gemini Nano for interactive features while in foreground |

A selection policy picks the engine per script, tier and user preference. Phase-0 spikes S3 (OCR) and
S9 (LLM tiers) benchmark quality, latency, memory and battery to set the defaults.

### 12.3 `LlmGateway` (hybrid AI)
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
- `foss`: downloads from GitHub Releases. `play`: Play Asset Delivery on-demand packs. Small P0 models
  (detector, orientation, classifier, Latin OCR) are **bundled** so the app works offline from first launch.
- Install is atomic: download → verify sha256 → move into `files/models/{id}/{version}`. The old version
  is kept until the new one loads successfully.
- **Offline and sideloaded packs (FR-SEC-008):** packs can be imported from a local file via SAF, or
  fetched from user-configured mirror URLs. Downloads are resumable. The same hash and manifest checks
  apply to every source.
- Large models (LLMs, VLMs) are offered only to tiers that can run them, and download only on unmetered
  networks by default.

---

## 13. Export, Send-To and destinations

### 13.1 Export pipeline
`ExportSpec(format, pageRange, quality, pageSize, password, filenameTemplate, includeOcrLayer, …)` →
`Exporter` (PDF composer, image exporter, ZIP, TXT, `engine:office` writers) → artifact cached in
`cache/export/{specHash}`. Share, print, upload and backup all reuse the same artifacts. Filename
templates resolve tokens (`{title}`, `{type}`, `{date:yyyy-MM-dd}`, `{vendor}`, `{counter}`, …).

### 13.2 Destination SPI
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
- **Auto-export / inbox mode** (FR-SND-003): a v1.0 setting (and later also a rule action) that writes
  to a persisted SAF tree on every save. **Delete after verified export** removes the local copy only after the remote copy is confirmed:
  size/hash via the API where available (Drive `md5Checksum`, S3 ETag, WebDAV `PROPFIND` size), otherwise
  a successful re-read of the SAF document.

### 13.3 Upload queue
- An `UPLOAD_JOB` row plus a WorkManager `UploadWorker` per job: network constraint (optional
  unmetered-only), exponential backoff, resumable uploads where the API supports them, and progress
  notifications. Status is shown in document details. Each upload is written to the egress log.

### 13.4 Authentication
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
A ZIP containing `manifest.json` (schema version, documents, pages, recipes, tags, rules) plus originals,
optionally encrypted with Argon2id + Tink `StreamingAead`. It can be written to any destination or SAF
location, on demand or on a schedule. Restore merges by document ID.

### 13.6 Scan-for-result and automation entry points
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
- **Triggers:** `DocumentProcessed`, `DocumentImported`, `Captured(mode)`, `Scheduled`.
- **Conditions** (typed and composable with AND/OR): doc type (with min confidence), text contains/regex,
  tag, source mode, folder, extracted field predicate (e.g. `total > 1000`), date ranges.
- **Actions:** rename (template), move, add/remove tags, set color, set reminder from an extracted date,
  run a destination profile, lock to vault (P1).
- **Matchers (P0):** any word, all words, exact, regex, fuzzy (Paperless-style), applied to title,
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

### 15.1 Assets and key hierarchy
| Asset | Protection |
|---|---|
| Regular documents | App-specific storage (file-based encryption by the OS); never in shared storage |
| Cloud tokens, LLM API keys, profile data | Tink `Aead` with the `secrets` keyset, wrapped by a Keystore master key |
| Signature and initials images | Tink `Aead` (`secrets`); optional re-authentication before use |
| Digital-ID private keys | AndroidKeyStore (non-exportable, StrongBox if available) or KeyChain |
| Vault documents and index | Tink `StreamingAead` + SQLCipher; `vault` key requires user authentication |
| Backups | Argon2id(password) → AES-256-GCM streaming |

### 15.2 Threat model (summary)
| Threat | Mitigation |
|---|---|
| Lost or stolen device | App lock (biometric/PIN), vault key bound to authentication, FLAG_SECURE option, no secrets in plaintext |
| Other apps reading our data | Internal storage only; `FileProvider` with per-URI temporary grants; minimal exported components with input validation |
| Cloud/device-transfer backup leaking secrets | `dataExtractionRules` exclude secrets, vault and tokens |
| Malicious PDFs/images (parser exploits) | Pinned and promptly updated MuPDF; fuzzing; isolated-process parsing for external files (P1); JS limited to the form-calculation subset with no I/O |
| Malicious intents / deep links | Explicit intent filters, validation of URIs/MIME, no implicit sensitive actions |
| Token theft / over-broad scopes | Least-privilege scopes (`drive.file`), encrypted tokens, revoke on sign-out |
| Supply chain | Gradle dependency verification, Renovate with review, CycloneDX SBOM, reproducible `foss` builds |
| Model tampering | Signed manifest + sha256 verification before load |
| Prompt injection via document content | Output never auto-acts; citations; user confirmation for side effects |
| Screenshots/recents exposing documents | FLAG_SECURE on vault screens always, optional app-wide |
| Scans leaking via photo backup | Scans never go into DCIM/MediaStore; gallery export is opt-in (FR-SEC-009) |
| Oversharing IDs | Share-safe check offers masked copies before the share sheet (FR-SND-018) |
| Abuse of the automation API by other apps | `dangerous`-level permission the user must grant; no vault access; actions logged |
| AI-routed exfiltration (crafted document → rule → external send) | Rules act only on applied values; untrusted documents need confirmation for external sends; sanitizer (§12.3) |

### 15.4 Managed configurations (FR-INT-004)
An `app_restrictions.xml` schema covers:
- destination allowlist, disable cloud AI / all AI, disable Wi-Fi transfer
- force app lock and FLAG_SECURE
- preset WebDAV/SMB/SFTP/Paperless servers (credentials via managed config or KeyChain)
- default email recipient, TSA URL and trust anchors
- audit-log export

Restrictions are read at startup and on `ACTION_APPLICATION_RESTRICTIONS_CHANGED`, and they override
user settings. The UI shows "Managed by your organization".

### 15.3 Permissions
`CAMERA`, `INTERNET`, `ACCESS_NETWORK_STATE`, `POST_NOTIFICATIONS`, `USE_BIOMETRIC`,
`FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_DATA_SYNC`, `RECEIVE_BOOT_COMPLETED` (re-arm reminders).
No storage or media permissions (Photo Picker + SAF). No location by default: evidence mode
(FR-CAP-031) and `{location}` naming tokens request `ACCESS_FINE_LOCATION` only when the user turns them
on. Gallery suggestions (FR-CAP-038, P2) would request media access only when enabled. The automation
API defines `app.openscanner.permission.AUTOMATION` (dangerous level).

---

## 16. Performance engineering
- **Startup:** nothing heavy in `Application.onCreate`; lazy Hilt components; App Startup for ordered
  lazy init; SplashScreen API; Baseline + Startup Profiles with dex layout optimization; R8 full mode.
- **Camera path:** pre-warm `ProcessCameraProvider` on the widget/tile entry path; load the detector
  model asynchronously while the preview starts.
- **Imaging:** C++ with NEON; LiteRT GPU delegate; zero-copy YUV → model input; pooled buffers;
  one full-res page in memory at a time in batch processing.
- **UI:** Compose stability, lazy keys, hardware bitmaps, thumbnail sizes matched to cells, no
  main-thread I/O (StrictMode in debug).
- **Memory budget:** peak PSS < 300 MB during 100-page batch processing on a 3 GB device; tile and
  display-list caches sized by `ActivityManager.memoryClass`.
- **Measurement:** Macrobenchmark suites (cold/warm start, widget → camera, library scroll, PDF scroll,
  editor filter switching), Microbenchmarks for native filters and detection, Perfetto traces for
  regressions. **CI perf gates** on reference devices (self-hosted device or Firebase Test Lab for
  `play`) fail builds that regress budgets by > 10 %.

---

## 17. Build, flavors and delivery
- **Gradle:** Kotlin DSL, version catalog, `build-logic` convention plugins, KSP, configuration cache,
  remote build cache in CI.
- **Flavors** ([ADR-0006](adr/0006-foss-and-play-flavors.md)): `foss` / `play`. A CI check fails the
  `foss` build if non-free artifacts (code **or** model weights) appear on its runtime classpath or in
  its model manifest.
- **`foss-offline` variant (FR-SEC-014):** a second flavor dimension `network` = `online` | `offline`,
  built only for `foss`. `offline` removes the `INTERNET` permission through manifest merging
  (`tools:node="remove"`), excludes network destinations, cloud LLM providers and the downloaders from
  the build, and keeps SAF export, share, print and sideloaded model packs.
- **SDK levels:** `minSdk 26`, `targetSdk`/`compileSdk` = latest stable (36 at time of writing).
  Features needing newer APIs degrade gracefully (AGSL ≥ 33, Photo Picker backport via Play
  Services/`ActivityResultContracts.PickVisualMedia` fallback, stylus handwriting ≥ 34).
- **ABIs:** arm64-v8a, armeabi-v7a, x86_64; per-ABI APK splits for `foss`, AAB for `play`.
- **Native:** CMake for `engine:imaging`; MuPDF via its build system wrapped in a Gradle task;
  pinned NDK; deterministic flags (no timestamps, `-ffile-prefix-map`) for reproducible builds.
- **Release channels:** GitHub Releases (signed APKs) → F-Droid → Play (internal → open testing →
  staged production rollout).
- **Versioning:** SemVer; `versionCode = major*1_000_000 + minor*10_000 + patch*100 + abiOffset`.

---

## 18. Testing strategy
| Layer | Tooling | Focus |
|---|---|---|
| Unit | JUnit, MockK, Turbine, kotlinx-coroutines-test | Use cases, rules engine, recipe math, parsers (MRZ, receipts, vCard), filename templates |
| JVM Android | Robolectric | Repositories, DataStore, WorkManager test driver |
| Instrumented | AndroidX Test | Room migrations, MuPDF JNI façade, Keystore/Tink, CameraX smoke |
| UI | Compose UI tests | Key flows (scan→share, fill & sign, merge) |
| Screenshot | Roborazzi | Design system and key screens × light/dark/AMOLED × RTL × 200 % font |
| Imaging golden | Custom harness | Filters, warp, dewarp: perceptual diff thresholds; preview/export parity |
| OCR quality | Eval harness (nightly) | CER/WER per script on curated sets; regression alarms |
| PDF interop corpus | qpdf `--check`, pdf.js, Acrobat (manual), veraPDF (PDF/A), EU DSS (PAdES) | Annotations, forms, redaction, signatures, compression round-trips |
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
  BSD, MPL-2.0, AGPL/GPL-3.0-compatible, ISC, Zlib) for each flavor's classpath. Models carry license
  metadata in the manifest and are checked too.

| Component | License | Notes |
|---|---|---|
| MuPDF | AGPL-3.0 | Engine; drives app license |
| OpenCV | Apache-2.0 | Slim custom build |
| LiteRT | Apache-2.0 | Runtime |
| PaddleOCR models | Apache-2.0 | Confirm per model |
| Tesseract + tessdata | Apache-2.0 | |
| ZXing-C++ | Apache-2.0 | |
| BouncyCastle | MIT-style | |
| Tink | Apache-2.0 | |
| SQLCipher (community) | BSD-style | |
| sqlite-vec | MIT / Apache-2.0 | If adopted |
| Bergamot models | MPL-2.0 (verify per model) | |
| AndroidX, Kotlin, Ktor, Coil, AppAuth | Apache-2.0 | |
| MSAL | MIT | |
| LiteRT-LM | Apache-2.0 | LLM runtime |
| Qwen3 0.6B/1.7B | Apache-2.0 | Mid-tier LLM |
| Gemma 4 (E2B/E4B) | Apache-2.0 (reported; **verify in S9**) | Flagship-tier LLM |
| multilingual-e5-small / granite-embedding-107m | MIT / Apache-2.0 | Embeddings (`foss`) |
| PP-StructureV3, Granite-Docling-258M | Apache-2.0 | Layout |
| GLiNER multi-PII | Apache-2.0 | PII detection |
| Moonshine; Kokoro-82M; Piper | MIT; Apache-2.0; GPL-3.0 (AGPL-compatible) | Speech |
| Florence-2; SmolVLM2 | MIT; Apache-2.0 | Captions / alt text |
| libtiff | libtiff license (permissive) | TIFF export |
| pdf.js | Apache-2.0 | XFA fallback (P2) |
| c2pa-rs | MIT / Apache-2.0 | Content credentials (P2) |
| ML Kit, Gemini Nano | **Proprietary** | `play` only, **after legal review** |
| EmbeddingGemma, Gemma 3/3n, FunctionGemma | Gemma Terms (not OSI) | `play` only, optional |
| LayoutLMv3, Nougat/Surya weights, Llama | Non-commercial / community licenses | **Not used** |

**Risk:** shipping proprietary ML Kit inside an AGPL binary that includes Artifex's MuPDF is legally
grey. We cannot grant ourselves a linking exception for MuPDF's code. Until a review clears it, `play`
ships the same OSS engines as `foss`.

---

## 21. ADR index
See [docs/adr](adr/README.md): 0001 Compose/Nav3/UDF · 0002 MuPDF · 0003 OSS-first ML ·
0004 Non-destructive scans · 0005 No backend v1 · 0006 Flavors · 0007 Tink + Keystore.

Planned ADRs:
- minSdk choice
- vector search (sqlite-vec vs native scan)
- `foss` Google Drive auth path
- isolated-process PDF parsing
- cache image format (WebP vs AVIF)
- embedding model choice
- on-device LLM device tiers and default models (after S9)
- `contract` AAR license (Apache-2.0 proposal)
- presets as updatable data packs
- `foss-offline` variant

---

## 22. Risks and Phase-0 technical spikes
| ID | Spike | Question to answer | Exit criterion |
|---|---|---|---|
| S1 | MuPDF on Android | Build pipeline, JNI façade, tile rendering performance, memory | 500-page PDF first page < 300 ms; smooth 120 Hz scroll on reference device |
| S2 | PAdES via MuPDF | SubFilter patch, CMS via BouncyCastle + Keystore, TSA, DSS/LTV | Signature reported valid by EU DSS validator and Acrobat (B-B, B-T, B-LT) |
| S3 | OCR bake-off | PP-OCR vs Tesseract (vs ML Kit for reference): CER/WER, latency, size | Default engine per script chosen with data |
| S4 | Document detection | Train/fine-tune vs reuse a model; datasets and their licenses | ≥ 95 % detection on test set at ≥ 24 fps |
| S5 | Search stack | Bundled SQLite + FTS5 trigram + sqlite-vec loading | Queries < 150 ms on 10 k pages; vector top-k < 100 ms on 100 k chunks |
| S6 | Google Drive | `drive.file` folder UX; `foss` auth path without Play Services | A working upload in both flavors |
| S7 | Filter parity | AGSL preview vs native export | Perceptual diff under threshold for all filters |
| S8 | Size budget | APK/AAB size with MuPDF + OpenCV + LiteRT + bundled models | `play` base download < 30 MB; `foss` per-ABI APK < 45 MB |
| S9 | On-device LLM tiers | LiteRT-LM with Qwen3-0.6B / Gemma 4 E2B: license confirmation, memory, tokens/s, battery on T1/T2 devices; extraction accuracy with constrained JSON | Tier thresholds and default models chosen; Gemma 4 license confirmed |
| S10 | Scan-for-result interop | `GET_CONTENT` from Chrome file inputs, `IMAGE_CAPTURE` callers, ODK Collect external-app flow, WhatsApp/Gmail attach | Result accepted by each caller; size cap honored |
| S11 | "Fit under X" optimizer | Size-prediction accuracy and quality for 50 KB – 25 MB targets across doc types | Prediction within ± 15 %; legible output at 200 KB for a 2-page certificate |

| Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|
| OSS OCR/detection quality below incumbents | M | H | Spikes S3/S4, model fine-tuning, eval harness, engine plug-ins |
| MuPDF JNI memory/threading bugs | M | H | Actor model, display lists, stress tests, isolated process |
| PAdES interoperability issues | M | M | Spike S2, validator corpus, upstream patches |
| Scope creep (very large catalog) | H | H | Strict phase gates, P0 discipline, ADRs for additions |
| Play/AGPL/ML Kit licensing | M | M | `foss`-first engines; legal review before proprietary accelerators |
| Device/camera fragmentation | H | M | CameraX quirks, device lab, Test Lab matrix, user-reported device profiles |
| App size growth | M | M | On-demand models/fonts, per-ABI splits, size gate in CI |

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
