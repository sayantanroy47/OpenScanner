# OpenScanner PRD — v1.0 MVP Condensed Engineering Reference

Source: [`docs/PRD.md`](PRD.md) (Draft v0.2, 2026-10-06, owner @sayantanroy47, AGPL-3.0, 933 lines) · Read in full.
Scope of this file: **everything the v1.0 (P0) MVP covers** — requirement IDs, acceptance criteria, NFRs, §12 design language, screen/string inventory, exit criteria.
Non-PRD design values are marked **[DS]** and come from [`docs/design/prototype/generator/ds.js`](design/prototype/generator/ds.js) (design-system board), not from the PRD.

**v1.0 definition (verbatim intent).** "v1.0 is a scanner-only MVP (decided 2026-10-06): capture, one review step (crop and enhance), OCR with search, and save/share." Release theme: "Scanner only: capture → review (crop and enhance on one screen) → OCR → search → share. Every v1.0 capture mode, on-device OCR and search, save, print and share."
**Priority legend.** P0 = required for v1.0 · P1 = v1.x waves · P2 = later. Priorities map to releases: **P0 = v1.0, P1 = v1.1–v1.7, P2 = v2+.**
**P0 gate.** All **P0 (60: 44 features + 16 cross-cutting UX/security rules)**.
**Assumptions in force.** A1 global, no single-country focus (regional features = optional packs, P1+) · A2 minSdk 26, reference device Pixel 6a / Galaxy A55 class, minimum supported 3 GB RAM (2 GB "Lite" = best-effort, FR-UX-016) · A3 two flavors `foss` (F-Droid, OSS-only) and `play`; **every P0 requirement must work in `foss`** (ADR-0006) · A4 no backend in v1 (server-needing requirements are P2) · A5 generative AI is P1 and must degrade gracefully.
**Requirement format.** `ID | P | Requirement | Acceptance criteria`. IDs are stable; retired IDs are never reused.

---

## 1. v1.0 functional requirements (60 P0 IDs)

### 1.1 Feature requirements (44)

#### Capture — CAP (16 P0 of 41)

| ID | Requirement (one line) | Acceptance criterion |
|---|---|---|
| FR-CAP-002 | Live document detection overlay (ML model + classic fallback) | Overlay ≥ 24 fps on ref device (detector itself may run 10–15 Hz with tracking between passes); ≥ 95 % detection on eval set; falls back to full frame when nothing is found |
| FR-CAP-003 | Auto-capture when the quad is stable, sharp and in focus, with countdown ring, haptic and sound; can be toggled | ≥ 90 % of pages captured without the manual shutter in lab sessions; false triggers < 5 % |
| FR-CAP-004 | Live guidance hints: "Move closer", "Too dark", "Hold still", "Glare", "Edge cut off" | Hint appears ≤ 300 ms after the condition; localized; the same hint engine drives FR-CAP-005 |
| FR-CAP-005 | Accessible capture: with TalkBack on, hints are spoken, detection and capture are announced, and a TalkBack custom action captures | A blind tester completes a 3-page scan unaided |
| FR-CAP-006 | Lens and focus control: on multi-camera phones auto-select the camera with the best close focus (main / ultra-wide / macro); manual lens switch; tap-to-focus/exposure; focus lock; refocus at capture | On a multi-camera ref device, an A4 page at 15 cm is captured sharp with no manual action |
| FR-CAP-007 | Camera controls: torch (can persist across scans), grid, level/tilt indicator, shutter-sound toggle | Settings persist; shutter sound stays on in regions where it's legally required |
| FR-CAP-008 | Quality gate: blur, glare and cut-off detection shows a non-blocking "Retake?" chip | Never blocks saving; once dismissed it isn't shown again for that page |
| FR-CAP-009 | Batch and single modes; page tray with thumbnails, retake, delete and reorder before finishing; page counter | A 50-page batch shows no UI slowdown; memory stays within NFR-MEM-001 |
| FR-CAP-010 | Scan continuation: reopening the camera within a configurable window offers "Add pages to ‹last document›?" | Prompt shown within the window; accepting appends pages to that document |
| FR-CAP-011 | Draft persistence: an in-progress capture session survives process death and is offered on next launch | Killing the app after 30 captured pages → all 30 recovered |
| FR-CAP-013 | Mode: **Document** (default), with an automatic filter | Mode switch ≤ 1 swipe |
| FR-CAP-014 | Mode: **ID card**: guided front/back capture composed on one page at true size (ISO/IEC 7810 ID-1) on A4/Letter | Printed at 100 %, the card measures 85.6 × 54 mm ± 1 mm |
| FR-CAP-015 | Mode: **Book**: spread detection, spine split, page counter ("pp. 34–35"), LTR/RTL reading direction | Pages come out in the right order for LTR and RTL books |
| FR-CAP-016 | Mode: **Whiteboard / Slides**: glare-tolerant detection, keystone correction, whiteboard filter | Readable output on the glossy-whiteboard eval set |
| FR-CAP-017 | Mode: **Receipt**: tall/narrow detection, receipt filter, stores the *receipt* document type (auto-tagging from v1.1) | Long thermal receipts detected end to end |
| FR-CAP-019 | Mode: **QR / Barcode**: scan and act (URL, Wi-Fi, vCard, text, payment URIs shown, never paid); history | Common symbologies (QR, DataMatrix, PDF417, EAN/UPC, Code128) decoded offline |

#### Enhance / image editing — EDT (8 P0 of 22)

| ID | Requirement (one line) | Acceptance criterion |
|---|---|---|
| FR-EDT-001 | Crop editor: drag corners *and whole edges*, magnifier loupe, snap to detected edges, Auto / Full / Reset; any page can be re-cropped later | Drag latency ≤ 1 frame; loupe at ≥ 2.5× |
| FR-EDT-002 | Perspective correction with aspect-ratio estimation; paper-size override | Rectangular output for documents up to 45° tilt |
| FR-EDT-003 | Deskew and auto-orientation (0/90/180/270 from text) | ≥ 98 % correct orientation on eval set |
| FR-EDT-004 | Filters with live preview: Auto (picks color / gray / B&W per page), Original, Magic Color, Grayscale, B&W (adaptive; true 1-bit option), Lighten, Eco/ink-saver, Whiteboard; white-balance correction; pages with a little color are never forced to gray | Filter switch preview ≤ 100 ms; Auto choice matches expert labels ≥ 90 % |
| FR-EDT-005 | Adjustments: brightness, contrast, detail; shadow removal; paper whitening | Slider preview at ≥ 30 fps |
| FR-EDT-006 | Apply to all or selected pages | One action applies to N pages |
| FR-EDT-007 | Non-destructive editing: original kept, edits stored as a recipe, "Reset to original" (ADR-0004) | Re-editing after restart shows no generational loss (pixel-identical to a fresh render) |
| FR-EDT-008 | Page operations: drag reorder, rotate, delete (undo), duplicate, insert (camera; import from v1.1), retake; multi-select page ops; page scrubber "go to page N" | All operations undoable; scrubber works on 300-page docs |

#### OCR and text — OCR (7 P0 of 21)

| ID | Requirement (one line) | Acceptance criterion |
|---|---|---|
| FR-OCR-001 | Automatic background OCR for every page, on device | ≤ 1.5 s/page on ref device (goal; re-set from spike S3 measurements, decided 2026-10-06); never blocks the UI |
| FR-OCR-002 | Language from the phone first (revised 2026-10-06): the phone's languages pick the engine and packs; low recognition confidence → one-tap suggestion of a better pack (download or sideloaded, FR-SEC-008). Image-based script detection is FR-OCR-021 | Users whose phone language matches the page never pick a language; low-confidence pages show the suggestion |
| FR-OCR-003 | Script packs: Latin bundled; downloadable Cyrillic, Greek, Arabic, Devanagari, Chinese, Japanese, Korean | CER ≤ 2 % printed Latin, ≤ 5 % other scripts on eval set |
| FR-OCR-004 | Searchable PDF with an invisible text layer aligned to words | Text selectable in Acrobat/Chrome; selection boxes match words (IoU ≥ 0.8) |
| FR-OCR-005 | Select and copy text on the page image; "copy all" | Long-press selects word, then line, then block |
| FR-OCR-006 | View and edit OCR text; corrections update the text layer and the search index | An edited word is searchable within 2 s |
| FR-OCR-007 | Full-text index: diacritic-insensitive, partial (trigram) and CJK matching | Query ≤ 150 ms on 10 k pages |

#### PDF page and document tools — PDF (2 P0 of 25; toolkit otherwise v1.1+)

| ID | Requirement (one line) | Acceptance criterion |
|---|---|---|
| FR-PDF-005 | **"Fit under X" submission presets** when exporting scans: ≤ 50/100/200/300/500 KB, 1/2/5/10/20/25 MB; automatic chain (DPI → gray → B&W → quality); **predicted size shown before export**; auto-split into parts if needed; saved presets per portal; works for images too. Applies to other PDFs once the PDF tools ship (v1.1) | Hits the target or explains the best achievable size; never silently exceeds the cap; prediction within ± 15 % |
| FR-PDF-008 | Safe saving for scan documents: atomic writes, version snapshot before destructive operations. Incremental saves of other PDFs arrive with the PDF tools (v1.1) | Killing the process during a save never corrupts the file |

#### Conversions — CNV (3 P0 of 20)

| ID | Requirement (one line) | Acceptance criterion |
|---|---|---|
| FR-CNV-003 | PDF → long image (vertical stitch) | — (none stated in PRD) |
| FR-CNV-004 | PDF/scan → TXT in reading order | — (none stated in PRD) |
| FR-CNV-005 | Scan → searchable PDF (**the default export**) | See FR-OCR-004 |

#### Library and organization — LIB (5 P0 of 24)

| ID | Requirement (one line) | Acceptance criterion |
|---|---|---|
| FR-LIB-001 | **Home**: recent documents, quick actions (scan modes), continue where you left off. The import action arrives with FR-CAP-012 (v1.1) | Home is interactive within the cold-start budget |
| FR-LIB-005 | **Rename**; **details sheet** (pages, size, source, type, language, processing and export status). Move and copy wait for folders (FR-LIB-002, v1.1) | — |
| FR-LIB-006 | **Trash** with 30-day retention; undo snackbar | — |
| FR-LIB-007 | **Global search** over titles and OCR text: instant, results grouped by Title / Text, hits highlighted on the page image. Filters by tag and folder wait for v1.1 | First results ≤ 150 ms |
| FR-LIB-008 | **Status badges** per document: processing (OCR), queued, done, failed (with retry); "uploading" from v1.1 | — |

#### Send-To, destinations and sharing — SND (3 P0 of 20)

| ID | Requirement (one line) | Acceptance criterion |
|---|---|---|
| FR-SND-001 | **Share sheet with options**: PDF / JPG / ZIP / TXT / long image; quality or "Fit under X" preset; page range; filename template; password from v1.1 (FR-PDF-007) | The share sheet appears ≤ 1 s for a 20-page doc (cached exports) |
| FR-SND-002 | **Save anywhere via SAF**; default export folder | Remembers the folder via a persisted URI permission |
| FR-SND-004 | **Print** (Android print framework, page range, preview) | — |

### 1.2 Cross-cutting rules (16)

#### Security and privacy — SEC (6 P0 of 15)

| ID | Requirement (one line) | Acceptance criterion |
|---|---|---|
| FR-SEC-001 | **No account**; every P0 feature works offline (except uploads) | Airplane-mode test of all P0 flows passes |
| FR-SEC-002 | **Zero network by default**: no request without a user action or user configuration; no analytics or ad SDKs | Automated egress test: fresh install + core flows → 0 requests |
| FR-SEC-003 | **"What left this device" log**, on by default: every upload, model download, TSA/OCSP call, LLM call (time, host, bytes, document) | 100 % of egress paths logged (test with an instrumented network stack) |
| FR-SEC-007 | **Minimal permissions**, each explained in plain language; zero trackers | Exodus report: 0 trackers; no storage/media permission |
| FR-SEC-008 | **Model packs work offline**: import packs from a file, mirror URLs, resumable checksummed downloads | A pack sideloaded from a file installs with no network |
| FR-SEC-009 | **Sensitive scans stay out of the gallery**: scans never go into DCIM; exporting to the gallery is opt-in | Photo-backup apps can't see scans by default |

#### Experience and accessibility — UX (10 P0 of 18)

| ID | Requirement (one line) | Acceptance criterion |
|---|---|---|
| FR-UX-001 | **Design system**: the "Quiet glass" direction (§12) on Material 3 components; dark and light themes designed to the same standard, following the system setting; reduce-motion support | Screenshot tests in both themes; with reduce motion on, no decorative animation plays |
| FR-UX-002 | **Motion and haptics**: edge-to-edge, predictive back, shared-element transitions (thumbnail → editor → viewer), spring motion, haptic spec (capture, snap, drop, success, error) | — |
| FR-UX-003 | **Capture → share in ≤ 3 taps** | Verified by UI test |
| FR-UX-004 | **One-handed**: primary actions anchored at the bottom | — |
| FR-UX-005 | **Undo-first**: undo snackbars instead of confirmation dialogs; explicit "Finalize" only for irreversible steps | — |
| FR-UX-006 | **Instant response**: every tap acknowledged ≤ 100 ms; no blocking spinners; long work runs in the background with inline progress | Macrobenchmark interaction traces |
| FR-UX-009 | **Accessibility**: TalkBack across all P0 flows, 200 % font scale, ≥ 48 dp targets, AA contrast | Accessibility test checks pass; blind-tester sessions |
| FR-UX-010 | **Localization**: English plus community-translated languages at v1.0 (RTL verified with Arabic); 20+ languages by v1.x via Weblate; per-app language picker | No hard-coded strings (lint enforced) |
| FR-UX-011 | **No nags**: no upsell pop-ups, no forced login, at most one review prompt | — |
| FR-UX-018 | **Glass setting**: Full, Reduced or Frosted (no blur), next to the theme setting; the app also picks Reduced or Frosted on its own for older Android versions, battery saver, reduced transparency and 3 GB devices (ADR-0011) | Each tier renders every v1.0 screen legibly (text on glass ≥ 4.5:1); switching applies immediately |

### 1.3 P0 counts by section (audit trail)

| Section | P0 / total in section | P0 IDs |
|---|---|---|
| CAP | 16 / 41 | 002–011, 013–017, 019 |
| EDT | 8 / 22 | 001–008 |
| OCR | 7 / 21 | 001–007 |
| AI | 0 / 24 | — (all P1/P2) |
| GEN | 0 / 16 | — (all P1/P2; generative AI is P1, A5) |
| VWR | 0 / 22 | — (PDF viewer is v1.1) |
| ANN | 0 / 15 | — (annotation is v1.1/v1.3) |
| PDF | 2 / 25 | 005, 008 |
| FRM | 0 / 10 | — |
| SIG | 0 / 15 | — |
| CNV | 3 / 20 | 003, 004, 005 |
| LIB | 5 / 24 | 001, 005, 006, 007, 008 |
| SND | 3 / 20 | 001, 002, 004 |
| WFL | 0 / 6 | — |
| SEC | 6 / 15 | 001, 002, 003, 007, 008, 009 |
| UX | 10 / 18 | 001–006, 009, 010, 011, 018 |
| INT | 0 / 7 | — |
| REG | 0 / 12 | — (regional packs, optional, after v1.4) |
| **Total P0** | **60 / 348** | 44 feature + 16 cross-cutting |

**v1.0 boundary (explicitly deferred, do not build in v1.0):** Tools drawer (removed from v1.0, returns with the PDF suite v1.1) · folders/tags/color labels/sort/bulk · import & share target · widget, QS tile, shortcuts, Scan launcher icon (FR-CAP-001) · app lock & screenshot blocking · PDF viewer, annotation, visual signature · Drive/upload queue/auto-export/email templates · AI classification and auto-naming · adaptive layouts · scan-for-result · on-device LLM. These are the v1.1 "Essentials" wave, whose IDs are listed verbatim in PRD §13 (CAP 001, 012 · AI 001, 003, 004 · VWR 001–008 · ANN 001–006 · PDF 001, 002, 003, 004, 007 · SIG 001–004 · CNV 001, 002 · OCR 021 · LIB 002, 003, 004, 009 · SND 003, 005, 006, 007 · SEC 004, 005, 006 · UX 007, 008 · INT 001, 002).

---

## 2. Non-functional requirements (33 IDs)

The PRD does not tag NFRs P0/P1; applicability to v1.0 is stated in the text where the PRD says so, and inferred from the release plan otherwise (marked below).

| ID | Target | How it is measured | v1.0 |
|---|---|---|---|
| NFR-PERF-001 | Cold start → interactive Home < 500 ms on ref device (< 900 ms on a minimum device) | Macrobenchmark cold-start trace; CI budget | Yes |
| NFR-PERF-002 | Scan orb → live camera preview < 700 ms from a warm process. Widget/tile → preview < 700 ms warm from v1.1 (FR-CAP-001) | Macrobenchmark | Scan-orb half only |
| NFR-PERF-003 | Detection overlay ≥ 24 fps on ref device (≥ 15 fps minimum) | Frame-timing trace | Yes |
| NFR-PERF-004 | Shutter → cropped preview < 400 ms; filter switch < 100 ms | Macrobenchmark | Yes |
| NFR-PERF-005 | OCR < 1.5 s/page in the background on ref device (goal; re-set from spike S3, research estimate 2–5 s) | OCR benchmark harness | Yes |
| NFR-PERF-006 | 500-page PDF: first page < 300 ms; ≥ 99 % jank-free frames while scrolling at 120 Hz. Applies from v1.1 (PDF viewer) | Macrobenchmark | No (v1.1) |
| NFR-PERF-007 | Every tap acknowledged visually < 100 ms | Interaction traces / Macrobenchmark | Yes |
| NFR-PERF-008 | Export of a 20-page searchable PDF < 3 s (renders cached) | Export benchmark | Yes |
| NFR-MEM-001 | Peak memory (PSS) < 300 MB during 100-page batch processing on a 3 GB device; no OOM on 300-page documents | Memory profiling in CI | Yes |
| NFR-SIZE-001 | `play` base download < 30 MB; `foss` per-ABI APK < 45 MB; large models and language packs on demand | APK/AAB size check in CI | Yes |
| NFR-BATT-001 | A 10-minute continuous capture session uses ≤ 5 % battery on ref device. Heavy background work defers on low battery, battery saver or thermal throttling | Device measurement / Battery Historian | Yes |
| NFR-REL-001 | Crash-free users ≥ 99.5 %; user-perceived ANR rate < 0.2 % | Play vitals | Yes |
| NFR-REL-002 | No data loss on process death, power loss or storage full: atomic writes, draft recovery, incremental PDF saves (from v1.1). CI exercises documents with 300+ pages | CI + fault injection | Yes (atomic writes/draft recovery) |
| NFR-REL-003 | Background jobs are idempotent and resumable; uploads are never duplicated | Job/idempotency tests | Yes |
| NFR-PRIV-001 | Zero network activity by default (FR-SEC-002); verified on every release | Instrumented egress test in CI | Yes |
| NFR-PRIV-002 | 100 % of egress paths logged (FR-SEC-003) | Egress-path coverage test | Yes |
| NFR-PRIV-003 | 0 trackers (Exodus); no advertising ID; no personal data in logs or crash reports | Exodus report; log audit | Yes |
| NFR-PRIV-004 | Vault content is never indexed for AI, never sent to an LLM, and never exposed via DocumentsProvider or widgets | Isolation tests | Vault is P1 |
| NFR-SEC-001 | OWASP MASVS L1 overall; L2 controls for the vault, digital IDs, tokens and API keys | MASVS assessment | Yes |
| NFR-SEC-002 | Critical CVEs in native dependencies (MuPDF, OpenCV, etc.) patched within 30 days | Dependency/vulnerability scan tracking | Yes |
| NFR-SEC-003 | Reproducible `foss` builds; dependency verification; CycloneDX SBOM per release | Reproducible-build CI + SBOM artifact per release | Yes |
| NFR-A11Y-001 | App UI meets WCAG 2.2 AA-equivalent criteria; TalkBack can complete every P0 flow | Accessibility test checks + blind-tester sessions | Yes |
| NFR-A11Y-002 | Outputs: searchable PDFs by default (P0); tagged PDF/UA (P2) | Tagged-PDF/UA checks (PAC/veraPDF) | Searchable-PDF half |
| NFR-I18N-001 | All strings externalized; RTL; locale-aware dates, numbers and currency; correct complex-script shaping (Arabic, Indic, Thai…) in UI, OCR and stamps | Lint (no hard-coded strings) + shaping/eval checks | Yes |
| NFR-COMPAT-001 | minSdk 26 → latest targetSdk; arm64-v8a / armeabi-v7a / x86_64; phones, foldables, tablets, ChromeOS; graceful degradation without GPU/NPU delegates or AGSL | Device-lab / Test Lab matrix | Yes |
| NFR-LEGAL-001 | AGPL-3.0 obligations met: source link in the app, third-party notices screen, corresponding source for every release | Release checklist | Yes |
| NFR-LEGAL-002 | `foss` contains only OSI-compatible code **and model weights**; enforced by CI | CI license gate | Yes |
| NFR-LEGAL-003 | Proprietary libraries (ML Kit, Gemini Nano) only in `play`, and only after a license review | CI flavor gate + license review | Yes |
| NFR-AI-001 | **Grounding**: any AI-extracted value must appear in the OCR text or pass a validator (checksum, arithmetic, date sanity), otherwise it's marked unverified. Applies from v1.1 (FR-AI-004) | Grounding check in eval harness | No (v1.1) |
| NFR-AI-002 | All generated content is labelled AI-generated and links to its sources | Eval/UI checks | No (v1.1+) |
| NFR-AI-003 | No AI-initiated side effect (send, delete, schedule, move to vault) without user confirmation. User-authored rules above the confidence threshold are the only exception. Applies from v1.1 (first AI features) | Rule/AI action audit | No (v1.1) |
| NFR-AI-004 | Eval sets per locale and doc type (IDs, invoices and scripts from several regions); prompt and model regression tests run before any model update | Eval harness + regression gate | Eval sets are v0 enablers |
| NFR-MAINT-001 | Engine modules ≥ 80 % line coverage; module layering enforced in CI; ADRs for significant decisions | Coverage report + architecture tests in CI | Yes |

**Related measurement context (PRD §7 success metrics, no analytics shipped).** Metrics come from Play Console and F-Droid/GitHub stats (no SDK), benchmark and eval harnesses in CI, moderated usability tests, and an opt-in, user-reviewable local usage report. Notable targets: first launch → first saved scan ≤ 30 s median · taps capture "Done" → share ≤ 3 · ≥ 90 % pages captured by auto-capture · ≥ 95 % detection on eval set · OCR CER ≤ 2 % Latin / ≤ 5 % other scripts · doc-type top-1 ≥ 90 % and suggestion acceptance ≥ 80 % · crash-free ≥ 99.5 %, ANR < 0.2 % · 100 % of releases meet NFR-PERF on ref device · zero-egress test passes and 0 Exodus trackers every release · Play rating ≥ 4.6, F-Droid inclusion at v1.0 · PAdES valid in Acrobat + EU DSS 100 % of corpus.

---

## 3. §12 Experience design principles (Quiet glass) — verbatim-ish

**Design direction (decided 2026-10-06; revised the same day to "Quiet glass").**

- **Personality: Direction A, "Quiet glass"** (chosen 2026-10-06). It replaces the louder version of "Glass on paper".
  - Glass only on things that float: the dock, the Scan orb, the resume card and the camera controls. Everything else sits flat on the paper.
  - Documents are the hero: real page thumbnails, and multi-page documents shown as small stacks.
  - One accent moment per screen (for example the Scan orb on the library, the detection edge in the camera, the Save button in review).
  - Paper texture at a whisper: pre-baked, never animated. Dark mode is warm graphite card stock; light mode is warm off-white.
  - No glowing outlines on ordinary controls. Icons are bare line icons, never boxed.
- **Navigation:** a trimmed floating glass dock with three stops: **Library**, the **Scan orb** (in a round cut-out) and **Settings**. Search lives at the top of the library.
- **Tools drawer:** removed from v1.0. Tools return with the PDF suite (v1.1).
- **One review screen:** crop, filters and rotate on one surface with a page strip. It replaces the separate Crop and Enhance steps.
- **Themes:** dark and light are designed to the same standard and follow the system setting.

### 3.1 Color — Saffron (chosen 2026-10-06) — exact hexes

| Token | Dark | Light |
|---|---|---|
| Accent (one warm amber) | `#F2B13A` | `#955A09` (darkened from `#A3620A` so accent text reaches 4.8:1 on light paper) |
| Paper (background) | `#161412` warm graphite | `#F3EFE7` warm off-white |
| Ink (foreground text) | `#F5F0E8` | `#221C14` |

- The Scan orb is **saffron glass** (frosted, amber-tinted, light rim). The camera always uses the dark accent.
- **No violet, no flat gradients.** It replaces teal, which read as generic and close to CamScanner's green; no major scanner owns amber (CamScanner is green, Adobe Scan red, Genius Scan blue).
- **[DS]** Board palette adds, dark: Ink 2 = ink·80 %, Ink 3 = ink·58 %, On accent `#2A1A00`, Hairline = white·9 %, Field = white·6 %; light: Ink 2 `#4B4234`, Ink 3 `#6B6152`, On accent `#FFFFFF`, Hairline = ink·10 %, Field = ink·5 %. (CSS var names: `--paper --ink --ink2 --ink3 --acc --accink --hair --field`.)

### 3.2 Type — Mona Sans (chosen 2026-10-06)

- One **variable** family (OFL), **bundled in both flavors**. Titles use a wide cut (`wdth` about **120**, weight **700**, slight **negative tracking**); interface text uses the normal width; numbers use **tabular figures**.
- It replaces Sora + Plus Jakarta Sans, which read as generic.
- **[DS]** Bundled variable TTF because downloadable fonts need Google Play services; titles set `wdth` 118; numbers `tnum`. Board type scale: Display 36/40, 700, wdth 118 %, −0.02em · Title 28/32, 700, 118 %, −0.02em · Headline 22/26, 700, 118 %, −0.02em · Body 15/22, 500 · Label 13/18, 600, ink3 · Caption 12.5/17, 500, ink3 · Numbers: any size, `font-variant-numeric: tabular-nums`.

### 3.3 Glass tiers

- **PRD (FR-UX-018 + ADR-0011):** the Glass setting is **Full, Reduced or Frosted (no blur)**, next to the theme setting. The app also picks Reduced or Frosted on its own for older Android versions, battery saver, reduced transparency and 3 GB devices. Each tier renders every v1.0 screen legibly (**text on glass ≥ 4.5:1**); switching applies immediately. Setting can lower the tier, never raise it. **[DS]**
- **[DS] Tier specs:** **Full** — blur 22 dp with progressive edge, saturation 1.5, light rim; default on Android 13+ with normal transparency settings. **Reduced** — uniform blur, no progressive edge; Android 12, or when the Glass setting is Reduced. **Frosted** — no blur, 95 % tint; below Android 12, battery saver, reduced transparency, 3 GB devices, and the camera controls.
- **[DS] Surfaces:** glass is Haze 2.0.1 (`haze-blur`) behind an in-house `GlassSurface`, on **at most four surfaces per screen**: dock, Scan orb, resume card or toast, sheet. Camera controls always use the frosted tint, never a live blur over the viewfinder. Paper is one pre-baked 256 px tile in its own static layer (`ImageShader`); it never animates and never recomposes. If a background would break 4.5:1 contrast, the surface falls back to Frosted.

### 3.4 Spacing and radius tokens

- **The PRD defines no numeric spacing or radius token scale.** §12 gives no dp values for spacing, padding or corner radius. The only numeric layout constraints in the PRD are: **≥ 48 dp touch targets** and **AA contrast** (FR-UX-009), bottom-anchored primary actions (FR-UX-004), one-handed layout, adaptive compact/medium/expanded breakpoints (FR-UX-008, v1.1), and the dock/orb geometry implied by §12 (three-stop floating dock; Scan orb in a round cut-out).
- **[DS] observed, non-normative values** from the design-system board (a radius token scale is expected in the Compose theme; the PRD does not mandate it): cards 24 px · panels 28 px · portrait page corners 3 px · palette swatch 14 px · field 16 px · secondary button 18 px · toast 18 px · list card 20 px · chips/segmented pill 20 px with 11 px inner · primary pill button 24–27 px · dock and its full-height glass 37 px (74 px tall) · Scan orb 38 px (76 px diameter) · stage 18 px · board gaps 8/10/12/14/16/20/24/28 px.

### 3.5 Motion and haptics

- **Motion:** purposeful (rise, press, detection light, filter sweep, processing shimmer, capture fly-in), and **all of it is disabled by reduce-motion and battery saver**.
- **[DS] Motion spec (moment → motion → haptic):** Press — scale to 0.96, 220 ms ease-out, no haptic (ContextClick on long-press menus) · Edges found — overlay fades in, 120 ms, SegmentTick · Edge lock — stroke pulse, spring stiffness 400 / damping 0.7, Confirm · Auto-capture — ring fills while the page holds still, ~0.6 s, none until capture · Capture — white flash 140 ms; page flies to the tray, spring 300 / 0.8, Confirm (heavy) · Page lands — tray bumps to 1.14 and settles; counter ticks, SegmentTick · Develop — light bar sweeps the page, 500 ms, none · Sheet and dock — rise 14 px with fade, 600 ms; predictive back follows the finger, GestureEnd on release · **Reduce motion — every movement becomes a 150 ms cross-fade; the ring and sweep are removed**, haptics unchanged. All signature motion runs in the draw phase (`graphicsLayer`, `drawWithCache`); springs from Material 3 Expressive `MotionScheme` (opt-in). **[DS]**
- **Four signature moments [DS]:** *Edge lock* (edges snap to the page; ring fills, then captures) · *Into the stack* (captured page shrinks into the tray; counter ticks) · *Develop* (a bar of light passes over the photo, leaving it flat, white and sharp) · *Stack peek* (press and hold a document to fan its pages).

### 3.6 Other §12 items

- **Color and type studio:** [`design/explorations/2026-10-quiet-glass-studio.html`](design/explorations/2026-10-quiet-glass-studio.html), also a private artifact (https://claude.ai/artifact/Cnqf3bbvPm6dBTaLseM5ut). It shows the five palettes and five typefaces that were compared.
- **Superseded:** the earlier "Calm paper" direction, and the louder "Glass on paper" (four-tab dock, Tools drawer, glowing teal rims and border beam on ordinary controls).
- **Home:** the library (search at the top, recent documents). Folders arrive in v1.1.
- **Primary design target:** the everyday consumer.
- **Exploration board:** [`design/explorations/2026-10-ui-directions.html`](design/explorations/2026-10-ui-directions.html), also a private artifact (https://claude.ai/artifact/RcRNsepJ9FdFbYZdzffFdn). Compares four directions, navigation options and signature moments.
- **Prototype and design system:** a clickable mock-up of the v1.0 screens (**Library, Camera, Review, Document, Share, Search, Settings**) in dark and light, plus a design-system board, in a private Claude artifact (OpenScanner Prototype, https://claude.ai/artifact/G5K4Hdh5ApfE2qzNUT9SdU). Rebuilt in Quiet glass, Saffron and Mona Sans on 2026-10-06; sources in `docs/design/prototype/`.
- **Principles (numbered 1–7):** 1. **The camera is the front door** — one tap from anywhere via the Scan orb; from v1.1 also the widget, tile, launcher icon and scan-for-result. 2. **Automatic first, precise second** — auto-capture, Auto filter and auto-naming, with every decision one tap away from manual control. 3. **Show, don't ask** — predicted file size before export; source crop next to every AI value; status badges instead of "is it uploading?" anxiety. 4. **Forgiving** — undo everywhere, drafts that survive anything, version history, and an explicit "Finalize" only for irreversible steps. 5. **Calm** — no nags, no upsells, no dark patterns; notifications only for things the user started. 6. **Tactile** — spring motion, haptics on detection, capture, snap and drop; shared-element continuity from thumbnail to editor to viewer. 7. **Inclusive** — spoken guidance, large text, high contrast, many scripts, works on a 3 GB phone.
- **Delight details** (small items users notice): "Add pages to last document?" prompt · edge-drag crop · an LTR/RTL toggle in book mode · torch that stays on between scans · recent colors · remembers past form entries · grouped search results · per-portal size presets · masked copy offered at share time · shutter-sound toggle (where legal) · a dedicated Scan launcher icon.

---

## 4. Screen inventory and explicit UI strings

### 4.1 v1.0 screens (from §12 prototype paragraph + navigation + home)

| Screen | What it contains |
|---|---|
| **Library / Home** | Search at the top of the library; recent documents (real page thumbnails, multi-page docs as small stacks); quick actions (scan modes); "continue where you left off" (resume card, one of the four glass surfaces); the Scan orb; status badges per document. Folders arrive in v1.1. |
| **Camera** | Live preview with detection overlay, guidance hints, auto-capture countdown ring, shutter, page tray with thumbnails + counter, mode switch (Document / ID card / Book / Whiteboard-Slides / Receipt / QR-Barcode), camera controls (torch, grid, level/tilt, shutter-sound toggle); frosted glass camera controls; dark accent always. TalkBack: spoken hints, announced detection/capture, custom capture action. |
| **Review** | One surface: crop (corners + whole edges, loupe, snap, Auto/Full/Reset), filters with live preview, rotate, page strip/scrubber ("go to page N"), quality-gate "Retake?" chip, Save as the one accent moment. Replaces separate Crop and Enhance steps. |
| **Document** | Rename; details sheet (pages, size, source, type, language, processing and export status); page operations (reorder, rotate, delete, duplicate, insert from camera, retake); OCR text view/edit; selection and copy on the page image; "Reset to original". |
| **Share** | Share sheet with export options (PDF / JPG / ZIP / TXT / long image), quality or "Fit under X" preset, page range, filename template, predicted size before export, "Save anywhere via SAF" default folder, Print; share-safe masked-copy offer. |
| **Search** | Global search over titles and OCR text, instant, results grouped by **Title / Text**, hits highlighted on the page image. |
| **Settings** | Theme setting + **Glass setting (Full / Reduced / Frosted)** adjacent; shutter-sound toggle; "Scan" launcher icon toggle; per-app language picker; offline model-pack import; "What left this device" egress log; permissions explained in plain language. |
| **Design-system board** | Palette, type scale, glass tiers, components, motion/haptics spec (artifacts above; sources in `docs/design/prototype/`). |

Dock = three stops only: **Library · Scan orb (round cut-out) · Settings**. Tools drawer is absent in v1.0.

### 4.2 Explicit UI text strings in the PRD

- Capture hints: **"Move closer"**, **"Too dark"**, **"Hold still"**, **"Glare"**, **"Edge cut off"** (FR-CAP-004).
- Quality gate chip: **"Retake?"** (FR-CAP-008); capture continuation prompt: **"Add pages to ‹last document›?"** (FR-CAP-010); delight wording **"Add pages to last document?"**.
- Review/finish actions: **"Done"**, **"Share"**, **"Save"**; filter **"Auto"**; crop **"Auto / Full / Reset"**; **"Reset to original"** (FR-EDT-007).
- Book mode counter: **"pp. 34–35"** (FR-CAP-015); page scrubber **"go to page N"** (FR-EDT-008); **"Page x of y"** (FR-PDF-006, v1.3).
- OCR/text: **"copy all"** (FR-OCR-005); **"Make searchable"** (FR-OCR-015, v1.3).
- Export presets: **"Fit under X"**, thresholds **≤ 50/100/200/300/500 KB, 1/2/5/10/20/25 MB**, portal example **"≤ 2 MB"**, **"Bank statement, PDF ≤ 2 MB"** (FR-PDF-005, F3); predicted-size copy; return sheet action **"Use"** (F3).
- Status badges: **processing (OCR) · queued · done · failed (with retry) · "uploading" (v1.1)** (FR-LIB-008); search grouping labels **Title / Text** (FR-LIB-007); **"Filed and uploaded"** notification (F2, v1.4).
- Privacy surface: **"What left this device"** log (FR-SEC-003).
- Share-safe (v1.4 wording, listed for continuity): **"Masked copy (last 4 digits only)"** (F8).
- Signing/validation copy (later waves): **"Fill & Sign"**, **"Sign"**, **"Next"**, **"Finalize"**, **"Signed, valid, not modified, timestamped"** (F4, F5); stamps **"Approved / Paid / Confidential"**, **"Sign here"**, **"Self-attested / True copy"** (FR-ANN-011, FR-SIG-005, FR-REG-IN-003).
- Tools hub groups (v1.1+): **Scan / Organize / Optimize / Convert / Edit / Sign / Secure / AI**, with **"Recent"** and **"Recommended"** rows (FR-LIB-009); items **"go to page"**, **"Search"**, **"Compare"**, **"See also"** (FR-AI-015), **"All documents from ‹issuer›"** (FR-AI-006).
- Demo/voice strings for AI (v1.4+): **"Explain"**, **"What do I need to do?"**, **"explain before you sign"**, **"merge my last 3 scans, compress to 2 MB, send to Drive/Taxes"**, **"electricity 40 % above 3-month average"**, **"Page 3 of 5 missing"**.
- **[DS] board strings** (prototype only, not PRD-normative): "Search text in 214 documents", "Moved to trash" + "Undo", "Save 3 pages", "Save to device", "Default filter", "Under 1 MB", "Under 500 KB", "Full / Reduced / Frosted", "3 pages · 09:12", "Apartment lease · 12 pages".

---

## 5. v1.0 exit criteria

**v1.0: Scanner MVP** — theme: scanner only: capture → review (crop and enhance on one screen) → OCR → search → share. Every v1.0 capture mode, on-device OCR and search, save, print and share. Requirements: **All P0 (60: 44 features + 16 cross-cutting UX/security rules)**.

**Exit criteria (verbatim):**
1. The **capture → review → OCR → search → share loop meets all P0 acceptance criteria** and the **NFR budgets that apply to v1.0**.
2. **Zero-egress test** passes.
3. **F-Droid submission.**
4. **Play open testing → production.**

**Prerequisite — v0: Foundations** (enablers, no requirements): scaffold, CI (both flavors), design system v0, perf harness, eval datasets, spikes S1–S16 (ARD §22). *Exit criteria:* every spike answered; ADRs recorded; budgets measurable in CI.

**Release-sequencing constraints that bear on v1.0:** each release is a usable product on its own; within a release, work is ordered by dependency first, then user value; v1.1 = Essentials (features moved out of v1.0), v1.2 = Capture pro (Essentials comes first — open question 13 resolved 2026-10-06); order of v1.3–v1.7 may change with beta feedback. Monetization is deferred entirely: no billing or gating code until the product is feature-complete; the F-Droid build stays fully unlocked; never gated: capture, editing, OCR, export (any format), every destination, privacy and security features, accessibility features.

---

## 6. ID inventory (counts)

- **v1.0 P0 functional requirements tabled: 60** (44 features: CAP 16, EDT 8, OCR 7, PDF 2, CNV 3, LIB 5, SND 3 + 16 cross-cutting: SEC 6, UX 10).
- **NFR IDs tabled: 33** (PERF 8, MEM 1, SIZE 1, BATT 1, REL 3, PRIV 4, SEC 3, A11Y 2, I18N 1, COMPAT 1, LEGAL 3, AI 4, MAINT 1).
- **Total requirement IDs captured: 93** (60 P0 FR + 33 NFR).
- Also captured, non-numbered: 10 user-flow IDs (F1–F10, §10) and the release IDs v0, v1.0–v1.7, Regional packs, v2, Pro unlock (§13).
- Non-P0 IDs are not tabled here except in the §1.3 count audit and the v1.0 boundary note (v1.1 wave list). Full P1/P2 text remains in [`docs/PRD.md`](PRD.md) §9.
