# OpenScanner: Product Requirements Document (PRD)

| | |
|---|---|
| **Status** | Draft v0.2 (v1.0 cut to a scanner-only MVP) |
| **Date** | 2026-10-06 (v0.1: 2026-10-05) |
| **Owner** | @sayantanroy47 |
| **License** | AGPL-3.0 |
| **Related** | [ARD](ARD.md) · [ADRs](adr/README.md) · [Market & user research](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/research/2026-10-market-and-user-research.md) |

---

## Contents
1. [Summary](#1-summary)
2. [Problem and opportunity](#2-problem-and-opportunity)
3. [Vision, thesis and product principles](#3-vision-thesis-and-product-principles)
4. [Personas](#4-personas)
5. [Competitive landscape](#5-competitive-landscape)
6. [Goals and non-goals](#6-goals-and-non-goals)
7. [Success metrics](#7-success-metrics)
8. [Scope, assumptions and priorities](#8-scope-assumptions-and-priorities)
9. [Functional requirements](#9-functional-requirements)
10. [Key user flows](#10-key-user-flows)
11. [Non-functional requirements](#11-non-functional-requirements)
12. [Experience design principles](#12-experience-design-principles)
13. [Release plan](#13-release-plan)
14. [Monetization (deferred)](#14-monetization-deferred)
15. [Risks](#15-risks)
16. [Open questions](#16-open-questions)
17. [Glossary](#17-glossary)

---

## 1. Summary

OpenScanner is a **fast, private, open-source document scanner and PDF suite for Android**.

- **Capture:** live edge detection and auto-capture.
- **Editing:** every page stays re-editable without loss (non-destructive).
- **OCR:** on-device, in many scripts, so every page is searchable.
- **Organization:** the library sorts itself with on-device AI you can verify.
- **PDF toolkit:** pro-grade, including forms, real redaction and PAdES certificate signing.
- **Sharing:** one tap to *your own* cloud or server.

There is **no account, no watermark, no ads**, and nothing leaves the device unless you send it. The app is
AGPL-3.0, ships on F-Droid and Google Play, and is designed to feel excellent on a 3 GB phone as well as on a
foldable.

**v1.0 is a scanner-only MVP** (decided 2026-10-06): capture, one review step (crop and enhance), OCR with
search, and save/share. The PDF toolkit and everything else follow in v1.x (§13).

## 2. Problem and opportunity

- **Incumbents have broken trust.**
  - CamScanner: watermarks, unskippable ads and paywalls that appear *after* you scan, plus a 2019
    malicious-SDK incident and a 2020 ban in India.
  - Adobe Scan: forced sign-in, constant upsells, 200–300 MB installs.
  - Genius Scan: cloud destinations only in paid tiers.
- **Microsoft Lens has been retired** (scanning stopped 9 Mar 2026). Its successor is a cloud-only OneDrive
  scanner capped at 10 pages, so a large group of users is looking for a new home.
- **The best capture tech is locked to flagships or OEMs.** Google Drive's new scanner features need
  ≥ 8 GB RAM, and Samsung's crease and finger removal only runs on Galaxy phones.
- **No credible privacy-respecting Android PDF *editor* exists.** Open-source options are mostly readers.
- **Real workflows are underserved:**
  - Portal size caps: "≤ 200 KB", "≤ 2 MB in a 30-minute exam window".
  - Masking national ID numbers before sharing, and "true copy" or self-attested stamps.
  - Self-hosted pipelines (Paperless-ngx, Nextcloud).
  - Scanning directly into another app's file picker.
  - Certificate signing that validates in Acrobat.
- **On-device AI is now practical:** open OCR, layout and embedding models, Apache-2.0 LLMs that run on
  phones, and LiteRT-LM. This makes a *trustworthy, offline* smart scanner possible for the first time.

See [research](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/research/2026-10-market-and-user-research.md) §1–2 for the evidence.

## 3. Vision, thesis and product principles

**Vision.** The scanner and PDF app people recommend without caveats: the fastest capture, the most
capable toolkit, and the only one you never have to worry about.

**Thesis.** *Private by default, fast everywhere, smart and verifiable, free of lock-in.*

**Principles** (they settle trade-offs, in this order):
1. **The user's documents are theirs.**
   - Local-first and offline.
   - No account.
   - Nothing leaves the device without an explicit action or a rule the user configured.
   - Every egress is logged and visible.
2. **Never hold scans hostage.** No watermarks, no paywall after capture, no nags. Every export path and
   every destination is free.
3. **Speed is a feature.**
   - Every tap responds in ≤ 100 ms.
   - Heavy work runs in the background.
   - Budgets are enforced in CI (NFR-PERF).
4. **Non-destructive and undoable.**
   - Originals are kept and every edit is a re-editable recipe.
   - Irreversible steps (apply redaction, finalize a signature) are explicit and come after a version
     snapshot.
5. **Smart, but verifiable.**
   - AI suggests; the user confirms.
   - Every extracted value shows where it came from and how confident the model is.
   - Validators (checksums, arithmetic) come before trust.
6. **Automatic by default, precise when wanted.** A zero-config path for everyone, plus one-tap manual
   control (crop, filter, lens) for anyone who wants it.
7. **Works for everyone.** Low-end phones, many scripts, TalkBack users and power users with self-hosted
   servers are all first-class.
8. **Open and interoperable.**
   - Standard PDFs and open formats.
   - Export the whole library any time.
   - Hooks for other apps (scan-for-result, Tasker, webhooks).

## 4. Personas

| # | Persona | Context | Top jobs-to-be-done | Must-haves |
|---|---|---|---|---|
| P1 | **Ana: applicant** | Applies for jobs, visas, university places and government services through web portals on a budget 3 GB phone | Certificates and IDs under strict size caps; ID photo to spec; masked ID copies; scan straight into a portal's file picker | Scan-for-result, Fit-under-X, ID photo maker, share-safe masking, fully offline |
| P2 | **Rahul: student** (and **Ms. Iyer: teacher**) | Homework and online exams with 2–5 MB caps and timed upload windows; lecture whiteboards. The teacher batch-scans class work | Fast batch capture; name/roll no. and "page x of y" on every page; submit to LMS; teacher splits a class stack | Continuous capture, reorder, ink-friendly B&W, header/footer, Fit-under-X, (teacher batch P2) |
| P3 | **Lena: self-hoster / privacy power user** | F-Droid, Paperless-ngx, Nextcloud, Syncthing, Tasker | Scan → OCR → upload with metadata → delete locally, never touching a third-party cloud | Reproducible `foss` build, Paperless/WebDAV/SMB/HTTP destinations, auto-export, delete-after-upload, Tasker, open export |
| P4 | **Arjun: small-business owner** (and their accountant) | Shop with VAT/GST/sales-tax invoices; the accountant uses accounting software | Capture receipts before thermal paper fades; reclaim tax; monthly expense report; keep records for years | Receipt mode, faded-text filter, tax extraction, expense ledger and report, accounting export, auto-filing |
| P5 | **Meera: lawyer / real-estate agent** | Court e-filing (PDF/A, OCR, size caps); contracts and exhibits | Exhibits, bookmarks, Bates, redaction, initials on every page, certificate signing and validation | PDF/A, court preset, exhibit stamps, true redaction, apply-to-every-page, PAdES + trust lists, compare |
| P6 | **Joseph: field / NGO / logistics worker** | Offline field forms (ODK), deliveries, inspections | Attach scans to forms without mistakes; proof of delivery; barcodes; offline queue | Scan-for-result to ODK, evidence mode, barcode batches, offline upload queue, managed config |
| P7 | **Sam: household admin and caregiver** | Manages parents' medical records, family IDs, insurance, warranties | Find the right document fast; know what expires; share with a doctor safely | People & assets, IDs & Cards shelf, reminders, vault, share-safe masking, warranty tracker |
| P8 | **Kiran: blind / low-vision user** | TalkBack daily; reads post, bills and forms independently | Capture without sight; have the document read aloud in the right order; fill forms | Spoken guidance and auto-capture, text-grab, read-aloud with layout order, auto language detection, full TalkBack |

Secondary: genealogists and archivists (high DPI, TIFF/PNG, photo restoration, book dewarp).

## 5. Competitive landscape

| Product | Strengths | Gaps we exploit | What we take |
|---|---|---|---|
| CamScanner | Breadth of tools, AI Q&A, Mega Scan, ID modes | Watermarks, ads, post-scan paywalls, trust history | Tool breadth, ID/book modes, auto page-turn |
| Adobe Scan / Acrobat | Capture quality, AI Assistant with citations, Liquid Mode, Fill & Sign | Forced sign-in, upsells, size, cloud AI with limited languages | Citations, reflow, Fill & Sign toolbar, high-speed scan |
| Genius Scan | Privacy-friendly, export targets, scanner-as-a-service, MDM | Destinations paywalled; crashes on long docs (reported) | Scan continuation, edge-drag crop, status badges, intents |
| vFlat | Best book scanning (dewarp, finger removal) | Subscriptions and limits | Book pipeline, interval capture, reading direction |
| Google Drive / Files scanner, ML Kit | Free, good auto-capture, "Important" auto-sorting | Flagship-only (≥ 8 GB) features, Drive lock-in, no PDF tools | Hover capture, duplicate skip, ID auto-collection |
| OneDrive / M365 (Lens successor) | Integrated with Microsoft 365 | Cloud-only, 10-page cap | Win the users Lens left behind |
| Samsung built-in scan | Crease, finger and shadow removal in the camera | Galaxy-only, few tools | Clean-up quality bar |
| Xodo / Foxit / PDF Expert / UPDF | Strong PDF editing, AI copilots | Subscriptions, cloud AI, paywalled basics | Tabs, measurement, review model, copilots |
| Stirling-PDF (OSS, web) | Most complete open tool list, pipelines | Not a mobile app; server-based | Tool checklist, workbench, sanitize, compare UX |
| FairScan / MakeACopy / OSS Document Scanner | Open source, privacy | Narrow scope, early-stage UX | Their top-voted issues are our backlog seeds |

## 6. Goals and non-goals

**Goals (v1.x horizon)**
- G1. Best-in-class capture → share loop: ≤ 3 taps, performance budgets met on a mid-range phone.
- G2. A complete PDF toolkit on device, including forms, real redaction and PAdES signing that
  validates in Acrobat and the EU DSS validator.
- G3. Trustworthy on-device organization: auto-type, auto-name, auto-file with a review inbox.
- G4. Bring-your-own-cloud with every destination free, including self-hosted servers.
- G5. Win the "privacy-respecting scanner" category on F-Droid and Play, and the post-Lens and
  post-CamScanner migration.
- G6. Global from v1.0: multi-script OCR packs, portal size presets, localization infrastructure. Regional
  features (tax and e-invoice formats, national e-ID signing, exam photo presets) ship as optional regional
  packs after launch.

**Non-goals (for now)**
- iOS, desktop and web apps.
- An OpenScanner server, accounts or our own cloud sync (see [ADR-0005](adr/0005-no-backend-v1.md)).
- Sending signature requests to third parties (needs a backend; P2 via self-hosted options).
- Ads, trackers, or selling or using user data for training.
- Office editing (we convert to and from Office formats; we don't edit DOCX/XLSX).
- Off-core gimmicks (calorie or plant scanning, AI image generation).

## 7. Success metrics

OpenScanner ships **no analytics**. Metrics come from Play Console and F-Droid/GitHub stats (no SDK),
benchmark and eval harnesses in CI, moderated usability tests, and an **opt-in, user-reviewable local usage
report**.

| Area | Metric | Target | Source |
|---|---|---|---|
| Activation | Time from first launch to first saved scan | ≤ 30 s median | Usability tests |
| Core loop | Taps from capture "Done" to share target | ≤ 3 | Design audit, UI tests |
| Capture | Pages captured by auto-capture (no manual shutter) | ≥ 90 % | Lab sessions |
| Capture | Document detection success on eval set | ≥ 95 % | Eval harness |
| OCR | Character error rate, printed Latin / other scripts | ≤ 2 % / ≤ 5 % | Eval harness |
| AI | Doc-type top-1 accuracy; suggestion acceptance | ≥ 90 %; ≥ 80 % | Eval set; opt-in report |
| Quality | Crash-free users; user-perceived ANR rate | ≥ 99.5 %; < 0.2 % | Play vitals |
| Performance | Budgets in NFR-PERF met on reference device | 100 % of releases | Macrobenchmark CI |
| Privacy | Zero-egress test passes; Exodus trackers | 100 % of releases; 0 | CI; Exodus report |
| Reputation | Play rating; F-Droid inclusion; GitHub stars | ≥ 4.6; included at v1.0; growth | Stores, GitHub |
| Interop | PAdES signatures valid in Acrobat + EU DSS | 100 % of corpus | Signing test corpus |

## 8. Scope, assumptions and priorities

**Priority legend**
- **P0:** required for v1.0 (Scanner MVP / public launch).
- **P1:** v1.x (post-launch waves).
- **P2:** later / differentiators / needs more research or a backend.

**Assumptions**
- **A1. Market focus: global, no single-country focus** (decided 2026-10-06). Country-specific features
  are optional regional packs (§9.18), P1 or later.
- A2. minSdk 26 (Android 8.0). Reference device: Pixel 6a / Galaxy A55 class. Minimum supported: 3 GB RAM
  (a 2 GB "Lite" tier is best-effort, UX-016).
- A3. Two builds: `foss` (F-Droid, OSS-only) and `play`. **Every P0 requirement must work in `foss`**
  ([ADR-0006](adr/0006-foss-and-play-flavors.md)).
- A4. No backend in v1. Requirements that need a server are P2.
- A5. Generative AI (LLM) features are P1. They must degrade gracefully on devices without a capable
  on-device model and when cloud AI is not enabled.

**Requirement format.** `ID | P | Requirement | Acceptance criteria`. IDs are stable; retired IDs are never
reused. "Ref device" = the reference device in A2.

---

## 9. Functional requirements

### 9.1 Capture (CAP)

| ID | P | Requirement | Acceptance criteria |
|---|---|---|---|
| FR-CAP-001 | P1 | **Instant capture entry**: home-screen widget, Quick Settings tile, launcher shortcuts, an optional separate "Scan" launcher icon (activity alias), and a volume-key shutter | Widget/tile tap → live preview ≤ 700 ms (warm) on ref device; the launcher icon can be toggled in Settings; volume keys capture while the camera is open |
| FR-CAP-002 | P0 | **Live document detection** overlay (ML model + classic fallback) | Overlay ≥ 24 fps on ref device (the detector itself may run at 10–15 Hz, with tracking between passes); ≥ 95 % detection on eval set; falls back to full frame when nothing is found |
| FR-CAP-003 | P0 | **Auto-capture** when the quad is stable, sharp and in focus, with a countdown ring, haptic and sound; can be toggled | ≥ 90 % of pages captured without the manual shutter in lab sessions; false triggers < 5 % |
| FR-CAP-004 | P0 | **Live guidance hints**: "Move closer", "Too dark", "Hold still", "Glare", "Edge cut off" | Hint appears ≤ 300 ms after the condition; localized; the same hint engine drives FR-CAP-005 |
| FR-CAP-005 | P0 | **Accessible capture**: with TalkBack on, hints are spoken, detection and capture are announced, and a TalkBack custom action captures | A blind tester completes a 3-page scan unaided |
| FR-CAP-006 | P0 | **Lens and focus control**: on multi-camera phones, auto-select the camera with the best close focus (main / ultra-wide / macro); manual lens switch; tap-to-focus/exposure; focus lock; refocus at capture | On a multi-camera ref device, an A4 page at 15 cm is captured sharp with no manual action |
| FR-CAP-007 | P0 | **Camera controls**: torch (can persist across scans), grid, level/tilt indicator, shutter-sound toggle | Settings persist; shutter sound stays on in regions where it's legally required |
| FR-CAP-008 | P0 | **Quality gate**: blur, glare and cut-off detection shows a non-blocking "Retake?" chip | Never blocks saving; once dismissed it isn't shown again for that page |
| FR-CAP-009 | P0 | **Batch and single modes**; page tray with thumbnails, retake, delete and reorder before finishing; page counter | A 50-page batch shows no UI slowdown; memory stays within NFR-MEM-001 |
| FR-CAP-010 | P0 | **Scan continuation**: reopening the camera within a configurable window offers "Add pages to ‹last document›?" | Prompt shown within the window; accepting appends pages to that document |
| FR-CAP-011 | P0 | **Draft persistence**: an in-progress capture session survives process death and is offered on next launch | Killing the app after 30 captured pages → all 30 recovered |
| FR-CAP-012 | P1 | **Import**: Photo Picker (multi-select), Files/SAF, share target. Formats: JPEG, PNG, WebP, HEIC/HEIF, AVIF (API 31+), BMP, GIF, multi-page TIFF, PDF | Every format imports; multi-page TIFF → one page each; PDFs import as PDF documents or "edit as scan" |
| FR-CAP-013 | P0 | **Mode: Document** (default), with an automatic filter | Mode switch ≤ 1 swipe |
| FR-CAP-014 | P0 | **Mode: ID card**: guided front/back capture composed on one page at true size (ISO/IEC 7810 ID-1) on A4/Letter | Printed at 100 %, the card measures 85.6 × 54 mm ± 1 mm |
| FR-CAP-015 | P0 | **Mode: Book**: spread detection, spine split, page counter ("pp. 34–35"), LTR/RTL reading direction | Pages come out in the right order for LTR and RTL books |
| FR-CAP-016 | P0 | **Mode: Whiteboard / Slides**: glare-tolerant detection, keystone correction, whiteboard filter | Readable output on the glossy-whiteboard eval set |
| FR-CAP-017 | P0 | **Mode: Receipt**: tall/narrow detection, receipt filter, stores the *receipt* document type (auto-tagging from v1.1) | Long thermal receipts detected end to end |
| FR-CAP-018 | P1 | **Mode: Business card**: card detection and preset (contact extraction FR-AI-010) | Card cropped and saved as its own doc type |
| FR-CAP-019 | P0 | **Mode: QR / Barcode**: scan and act (URL, Wi-Fi, vCard, text, payment URIs shown, never paid); history | Common symbologies (QR, DataMatrix, PDF417, EAN/UPC, Code128) decoded offline |
| FR-CAP-020 | P1 | **Text grab**: live OCR straight to clipboard or share, without saving a document | Text copied ≤ 2 s after pointing at text |
| FR-CAP-021 | P1 | **Passport / MRZ mode** (ICAO 9303) with check-digit validation | MRZ fields parsed; invalid check digits flagged |
| FR-CAP-022 | P1 | **Photo scan mode**: multi-shot glare removal for glossy photos | Glare area reduced ≥ 80 % on eval set |
| FR-CAP-023 | P1 | **Book pro**: dewarp, finger removal, auto-capture on page turn, interval-timer fallback | 100-page book captured hands-free with < 2 % missed or double pages |
| FR-CAP-024 | P1 | **Continuous (hover) capture of loose sheets**: auto-capture as sheets are swapped; duplicate-page skip; best-frame selection | Works on 3 GB devices (unlike flagship-only competitors) |
| FR-CAP-025 | P1 | **Duplex helper**: scan the fronts, flip the stack, scan the backs → automatic interleave (reversed), blank backs dropped | 10 double-sided sheets → 20 correctly ordered pages, blanks removed |
| FR-CAP-026 | P1 | **Multiple documents in one frame** (e.g. receipts on a table) → separate documents | ≥ 4 receipts in one frame are separated |
| FR-CAP-027 | P1 | **Long-document stitching** (long receipts) | Seamless stitch with no duplicated lines |
| FR-CAP-028 | P1 | **Table capture → XLSX** (uses FR-OCR-012) | Cell structure preserved on eval tables |
| FR-CAP-029 | P1 | **AR live translate** overlay | Translated text overlaid in real time, offline with Bergamot packs |
| FR-CAP-030 | P1 | **Per-page quality grading** from text sharpness; review screen flags pages to retake | Grades correlate with OCR CER on eval set |
| FR-CAP-031 | P1 | **Evidence mode**: GPS + time stamp (visible and/or metadata), SHA-256 manifest, signature at capture with a hardware-backed key, optional counter-signature on device | Tampering with any page fails manifest verification |
| FR-CAP-032 | P1 | **Barcode-driven batches**: separator sheets (PATCH-T/QR) split a stack; ASN QR labels set the archive serial number; any barcode can fill a filename or field | A stack with 3 separator sheets yields 4 documents |
| FR-CAP-033 | P2 | **Video-sweep scan**: flip through pages while recording; frames extracted automatically | — |
| FR-CAP-034 | P2 | **Network scanners** (eSCL/AirScan) incl. ADF and duplex | Discovers eSCL scanners on the LAN via mDNS |
| FR-CAP-035 | P2 | **Phone as scanner for a PC**: QR session, LAN only, auto-delete after transfer | — |
| FR-CAP-036 | P2 | **Oversize tile stitching** (posters, blueprints) | — |
| FR-CAP-037 | P2 | **Paper-symbol / printed-QR routing** (Rocketbook-style) into rules | — |
| FR-CAP-038 | P2 | **Gallery suggestions**: opt-in detection of document-like photos (needs media permission) | Off by default; permission requested only when enabled |
| FR-CAP-039 | P2 | **Lock-screen secure capture** into a locked inbox | Library not accessible without unlock |
| FR-CAP-040 | P2 | **"Verified scan"**: C2PA content credentials on captures | Credentials verifiable with the C2PA tooling |
| FR-CAP-041 | P2 | **Object counting** mode | — |

### 9.2 Enhance and image editing (EDT)

| ID | P | Requirement | Acceptance criteria |
|---|---|---|---|
| FR-EDT-001 | P0 | **Crop editor**: drag corners *and whole edges*, magnifier loupe, snap to detected edges, Auto / Full / Reset; any page can be re-cropped later | Drag latency ≤ 1 frame; loupe at ≥ 2.5× |
| FR-EDT-002 | P0 | **Perspective correction** with aspect-ratio estimation; paper-size override | Rectangular output for documents up to 45° tilt |
| FR-EDT-003 | P0 | **Deskew and auto-orientation** (0/90/180/270 from text) | ≥ 98 % correct orientation on eval set |
| FR-EDT-004 | P0 | **Filters with live preview**: Auto (picks color / gray / B&W per page), Original, Magic Color, Grayscale, B&W (adaptive; true 1-bit option), Lighten, Eco/ink-saver, Whiteboard; white-balance correction. Pages with a little color are never forced to gray | Filter switch preview ≤ 100 ms; Auto choice matches expert labels ≥ 90 % |
| FR-EDT-005 | P0 | **Adjustments**: brightness, contrast, detail; shadow removal; paper whitening | Slider preview at ≥ 30 fps |
| FR-EDT-006 | P0 | **Apply to all or selected pages** | One action applies to N pages |
| FR-EDT-007 | P0 | **Non-destructive editing**: original kept, edits stored as a recipe, "Reset to original" ([ADR-0004](adr/0004-non-destructive-scan-model.md)) | Re-editing after restart shows no generational loss (pixel-identical to a fresh render) |
| FR-EDT-008 | P0 | **Page operations**: drag reorder, rotate, delete (undo), duplicate, insert (camera; import from v1.1), retake; multi-select page ops; page scrubber "go to page N" | All operations undoable; scrubber works on 300-page docs |
| FR-EDT-009 | P1 | **Crease / fold / wrinkle removal** | Visible crease artifacts reduced on eval set (MOS ≥ 4) |
| FR-EDT-010 | P1 | **Finger removal** in all modes (edges of receipts and IDs) | Fingers at page edges removed without text loss |
| FR-EDT-011 | P1 | **Dewarp** from text lines (no visible edges needed) + manual curve handles | Curved book pages flattened; text baselines straight |
| FR-EDT-012 | P1 | **Faded / light-text restore** (thermal receipts, pencil) | OCR CER improves on the faded-receipt eval set |
| FR-EDT-013 | P1 | **AI enhance / super-resolution** for low light and low resolution; **moiré removal** for screen photos | — |
| FR-EDT-014 | P1 | **Remove handwriting** (restore a blank form) | Printed text intact; handwriting removed on eval set |
| FR-EDT-015 | P1 | **Smart eraser / inpainting** (stains, staples, holes) | — |
| FR-EDT-016 | P1 | **Color dropout** and **grid/ruled-line removal** (keep the handwriting) | — |
| FR-EDT-017 | P1 | **Page-size normalization** (A4 / Letter / Legal / actual size) and margins | — |
| FR-EDT-018 | P1 | **Image annotations** (pen, highlighter, text, shapes) as a vector layer; **pixelate/blur brush** | Annotations stay editable (recipe layer) |
| FR-EDT-019 | P1 | **Move pages between documents**; split and merge scan documents | — |
| FR-EDT-020 | P1 | **Passport / visa / ID photo maker**: country presets, background replacement, face guide, 4×6 or A4 print sheet | Output meets the chosen country preset (px, background) |
| FR-EDT-021 | P2 | **Old-photo restoration** (dust, scratches, color revival) | — |
| FR-EDT-022 | P2 | **Edit scanned text** with a matched font | — |

### 9.3 OCR and text (OCR)

| ID | P | Requirement | Acceptance criteria |
|---|---|---|---|
| FR-OCR-001 | P0 | **Automatic background OCR** for every page, on device | ≤ 1.5 s/page on ref device (goal; re-set from spike S3 measurements, decided 2026-10-06); never blocks the UI |
| FR-OCR-002 | P0 | **Language from the phone first** (revised 2026-10-06): the phone's languages pick the engine and packs; when recognition confidence is low, a one-tap suggestion offers a better pack (download, or a sideloaded one, FR-SEC-008). Image-based script detection is FR-OCR-021 | Users whose phone language matches the page never pick a language; low-confidence pages show the suggestion |
| FR-OCR-003 | P0 | **Script packs**: Latin bundled; downloadable Cyrillic, Greek, Arabic, Devanagari, Chinese, Japanese, Korean (more scripts in FR-OCR-009) | CER ≤ 2 % printed Latin, ≤ 5 % other scripts on eval set |
| FR-OCR-004 | P0 | **Searchable PDF** with an invisible text layer aligned to words | Text selectable in Acrobat/Chrome; selection boxes match words (IoU ≥ 0.8) |
| FR-OCR-005 | P0 | **Select and copy text on the page image**; "copy all" | Long-press selects word, then line, then block |
| FR-OCR-006 | P0 | **View and edit OCR text**; corrections update the text layer and the search index | An edited word is searchable within 2 s |
| FR-OCR-007 | P0 | **Full-text index**: diacritic-insensitive, partial (trigram) and CJK matching | Query ≤ 150 ms on 10 k pages |
| FR-OCR-008 | P1 | **Garbled-text fallback**: if a PDF's embedded text is unusable (broken ToUnicode), copy and search use OCR | Detected automatically; the user is told |
| FR-OCR-009 | P1 | **100+ languages** via long-tail packs (Tesseract) | — |
| FR-OCR-010 | P1 | **Handwriting recognition** (on device; opt-in cloud for higher quality) | Labelled as lower confidence; editable |
| FR-OCR-011 | P1 | **Layout analysis**: reading order, headings, columns, lists, figures. Powers DOCX, reflow, bookmarks, tagged PDF and read-aloud | Reading order correct on ≥ 90 % of multi-column eval pages |
| FR-OCR-012 | P1 | **Table structure recognition** | Cell F1 ≥ 0.85 on eval tables |
| FR-OCR-013 | P1 | **Interactive proofreading**: low-confidence words highlighted, suggestions, re-OCR a word or region | — |
| FR-OCR-014 | P1 | **OCR backfill**: re-OCR the library when OCR is enabled, a pack is added or the engine improves | Runs in the background with progress; resumable |
| FR-OCR-015 | P1 | **OCR for imported PDFs** ("Make searchable"): skip pages with text / force / redo a bad layer; sidecar TXT; hOCR/ALTO export | — |
| FR-OCR-016 | P1 | **On-device translation** of OCR text (side-by-side) | Offline after pack download |
| FR-OCR-017 | P1 | **Read aloud** with word highlighting, in layout reading order | — |
| FR-OCR-018 | P1 | **Entity actions**: phone, email, URL, address, date, amount → call, mail, open, maps, calendar, contacts | — |
| FR-OCR-019 | P2 | **Math → LaTeX** | — |
| FR-OCR-020 | P2 | **Batch barcode inventory → CSV** | — |
| FR-OCR-021 | P1 | **Automatic script detection from the image**: picks engine and pack with no reliance on the phone's languages (needs an openly licensed or in-house script classifier) | Correct script on ≥ 95 % of eval pages; no manual language picking needed |

### 9.4 Smart organization and extraction (AI)

Everything in this section runs **on device** with deterministic code or small models, in both flavors.
The generative/LLM features are in §9.5.

| ID | P | Requirement | Acceptance criteria |
|---|---|---|---|
| FR-AI-001 | P1 | **Document-type classification** (receipt, invoice, bill, bank statement, ID, passport, contract, letter, certificate, medical, form, ticket, business card, notes, whiteboard, other) → automatic tags | Top-1 ≥ 90 % on eval set; ≤ 300 ms per doc in background; below the confidence threshold the doc stays unclassified (no silent wrong labels) until the review inbox ships (FR-AI-002); every label is one-tap changeable |
| FR-AI-002 | P1 | **Suggestion inbox / review queue**: below a confidence threshold, AI results become suggestions instead of being applied. Each one shows its source crop, a confidence score and a "why"; accept/reject with one tap | No AI change below threshold is applied unreviewed; every AI change is undoable and visible in the document history |
| FR-AI-003 | P1 | **Smart auto-naming** from templates with tokens (`{type}`, `{issuer}`, `{date:<format>}`, `{title}`, `{firstline}`, `{counter}`); locale-aware and custom date formats | Default template applied on save; falls back cleanly when tokens are missing |
| FR-AI-004 | P1 | **Basic metadata extraction**: document date, issuer/vendor, title (best effort) | Values show their source and confidence (per FR-AI-002) |
| FR-AI-005 | P1 | **Learns from corrections**: personal on-device classifier for type, tags, folder and correspondent, retrained from the user's filing | After 50 filed docs, the correction rate drops ≥ 30 % vs baseline |
| FR-AI-006 | P1 | **Correspondent/issuer entity** from letterhead, VAT/GST/tax IDs, IBAN or logo | "All documents from ‹issuer›" view |
| FR-AI-007 | P1 | **Custom typed fields** per document type (text, date, money, select, doc-link) with AI autofill | User-defined "policy no." auto-filled on new policies |
| FR-AI-008 | P1 | **Receipt/invoice extraction**: vendor, date, totals, tax split (GST/VAT), currency, line items; arithmetic validation | Total = Σ lines + tax, or flagged; ≥ 90 % field accuracy on eval set |
| FR-AI-009 | P1 | **Embedded structured data as ground truth**: GST e-invoice signed QR (verified), UPI/EPC/Swiss QR-bill, ZUGFeRD/Factur-X/XRechnung XML | Where present, these values override OCR guesses |
| FR-AI-010 | P1 | **Business card → contact**; **ID/MRZ field extraction** with check-digit validation | Contact created via a system intent after confirmation |
| FR-AI-011 | P1 | **Proactive suggestions feed**: due dates, renewals, expiries, action items → reminder / calendar / task chips | Nothing is scheduled without a tap; dismissals are remembered |
| FR-AI-012 | P1 | **Expense ledger** and **expense report builder** (date range or trip → PDF with summary table + receipt images + CSV/XLSX) | Report totals match the ledger |
| FR-AI-013 | P1 | **Warranty tracker** (product, model, serial, purchase date → expiry) and **claim pack** (invoice + warranty + photos) | — |
| FR-AI-014 | P1 | **Semantic search** and **natural-language queries → structured filters** ("invoices over 500 from IKEA in 2025"); direct answers with a citation | Top-5 recall ≥ 85 % on eval queries; all on device |
| FR-AI-015 | P1 | **Related documents** ("See also") and link chains (invoice ↔ warranty ↔ service; contract ↔ amendment) | — |
| FR-AI-016 | P1 | **Duplicate and near-duplicate detection**; **missing, duplicate and blank page detection** in batches | "Page 3 of 5 missing" style warnings when page numbers are present |
| FR-AI-017 | P1 | **Auto bookmarks / TOC** for long documents, from layout headings | — |
| FR-AI-018 | P1 | **PII detection** with validators (Luhn for cards, IBAN, MRZ check digits, national-ID checksums and formats via regional packs) → redaction and masking suggestions | Precision ≥ 95 % on eval set (validators reduce false positives) |
| FR-AI-019 | P2 | **Entity profiles and life timelines** (people, vehicles, home, pets): key numbers, upcoming expiries | — |
| FR-AI-020 | P2 | **Recurring bills and anomaly detection** ("electricity 40 % above 3-month average") | — |
| FR-AI-021 | P2 | **Cross-document data tables and charts** (e.g. all receipts → one table) | Medical trends carry a disclaimer |
| FR-AI-022 | P2 | **Contract key terms** (parties, term, renewal/notice, fees, obligations) → reminders | — |
| FR-AI-023 | P2 | **Tamper/fraud heuristics** on imports (AI-generator metadata, totals that don't add up, missing camera metadata) | Shown as an advisory only, never as proof |
| FR-AI-024 | P2 | **Smart split**: one PDF holding several documents → split at detected boundaries | — |

### 9.5 Generative assistant (GEN): hybrid, opt-in

On-device by default (device tiers: none / small LLM / Gemma-class / Gemini Nano in `play`). Cloud models
are used **only** if the user enables them with their own key or a LAN endpoint. See the ARD for
`LlmGateway`.

| ID | P | Requirement | Acceptance criteria |
|---|---|---|---|
| FR-GEN-001 | P1 | **AI settings and gateway**: off by default; device-tier detection; on-device model download; cloud providers (Anthropic, Google, OpenAI-compatible incl. LAN Ollama/LM Studio) with a user key; per-feature toggles | Fresh install makes no LLM calls; keys stored encrypted |
| FR-GEN-002 | P1 | **Privacy firewall**: PII masked before any cloud call (mask → call → restore), payload preview before the first send, every call logged in the egress log | Masked tokens never appear in provider logs (verified with a mock provider) |
| FR-GEN-003 | P1 | **Hidden-content and injection sanitizer**: invisible/white/off-page text, hidden layers and metadata are stripped or flagged before AI reads a document; untrusted documents can't trigger external sends without confirmation | Injection test corpus can't cause tool calls or sends |
| FR-GEN-004 | P1 | **Summarize** a document (key points), clearly labelled AI-generated | Each point links to a source location |
| FR-GEN-005 | P1 | **Ask this document**: grounded answers with tap-to-source citations and suggested questions | Every answer cites ≥ 1 location, or says it can't answer |
| FR-GEN-006 | P1 | **"Explain this letter / what do I need to do?"** (deadlines, actions, contacts) and **"explain before you sign"** for contracts | Medical, legal and financial disclaimers shown |
| FR-GEN-007 | P1 | **Text actions on a selection**: define, simplify, explain, translate, proofread | — |
| FR-GEN-008 | P1 | **Ask across a folder or collection** ("Spaces") | — |
| FR-GEN-009 | P1 | **Voice-note transcription** (on-device speech-to-text) | Transcripts are searchable |
| FR-GEN-010 | P2 | **Ask the whole library** (on-device RAG) | — |
| FR-GEN-011 | P2 | **Command bar** (typed or voice): natural language → tool plan → confirmation → run, undoable ("merge my last 3 scans, compress to 2 MB, send to Drive/Taxes") | The plan is always shown before execution |
| FR-GEN-012 | P2 | **Study pack**: quizzes, flashcards (Anki export), mind map, audio overview (on-device TTS) | — |
| FR-GEN-013 | P2 | **Auto-format handwritten notes** → Markdown with headings and bullets | — |
| FR-GEN-014 | P2 | **Semantic multi-document comparison** (e.g. contracts) | — |
| FR-GEN-015 | P2 | **AI reviewer** that writes real PDF comments (standard annotations) | — |
| FR-GEN-016 | P2 | **AI conditions in rules** ("if it's a utility bill from X") | Never auto-acts on external sends without confirmation |

### 9.6 PDF viewer (VWR)

| ID | P | Requirement | Acceptance criteria |
|---|---|---|---|
| FR-VWR-001 | P1 | **Native tiled rendering** with progressive refinement; zoom 25–1600 % | 500-page PDF: first page ≤ 300 ms; no blank tile visible > 150 ms during normal scrolling |
| FR-VWR-002 | P1 | **View modes**: continuous vertical, single page (paged), two-page spread | Mode persists per document |
| FR-VWR-003 | P1 | **Navigation**: thumbnails, outline, internal/external links, page labels, go to page (number or label), scrubber, **back/forward history** | "Back" returns to the position before a link, outline or search jump |
| FR-VWR-004 | P1 | **Search** with hit list and highlights; case and whole-word options | Results stream in while searching; 500 pages searched ≤ 3 s |
| FR-VWR-005 | P1 | **Text selection and copy** (+ share / translate / define) | — |
| FR-VWR-006 | P1 | **Reading comfort**: night (smart invert keeps images), sepia, keep-screen-on, resume last position | — |
| FR-VWR-007 | P1 | **Password-protected PDFs**; optionally remember the password (encrypted) | — |
| FR-VWR-008 | P1 | **Default PDF handler**: open external files without importing (import optional); recent external files | Opens from Gmail, WhatsApp, Files, Chrome downloads |
| FR-VWR-009 | P1 | **Reflow / reading mode**: outline from headings, font size and spacing sliders, annotate in reflow | — |
| FR-VWR-010 | P1 | **Read aloud** in reading order | — |
| FR-VWR-011 | P1 | **Tabs and side-by-side documents**; dual-pane on foldables and tablets | Two docs open side by side on an expanded window |
| FR-VWR-012 | P1 | **Trim-margins view** (non-destructive) | — |
| FR-VWR-013 | P1 | **Layers (OCG) panel** | — |
| FR-VWR-014 | P1 | **Attachments panel**: view, add, extract, delete embedded files | — |
| FR-VWR-015 | P1 | **Table selection → CSV/XLSX** copy | — |
| FR-VWR-016 | P1 | **Advanced search**: regex, diacritics, across pages | — |
| FR-VWR-017 | P1 | **Document inspector**: version, producer, fonts, images, encryption, permissions, PDF/A or PDF/UA claims, JavaScript; JSON export | — |
| FR-VWR-018 | P1 | **Active-content warnings and safe mode** (JavaScript, launch/URI/submit actions, embedded executables) | A banner appears for any PDF with active content |
| FR-VWR-019 | P2 | **Presentation mode** (laser pointer, ink overlay, external display) | — |
| FR-VWR-020 | P2 | **Magnifier/loupe** mode | — |
| FR-VWR-021 | P2 | **E-book and other formats**: EPUB, MOBI, FB2, XPS, CBZ viewing | — |
| FR-VWR-022 | P2 | **XFA forms** via a secondary renderer (pdf.js in a WebView) | — |

### 9.7 Annotation and review (ANN)

| ID | P | Requirement | Acceptance criteria |
|---|---|---|---|
| FR-ANN-001 | P1 | **Text markup**: highlight, underline, strikeout, squiggly | Applied to selected text with a color palette |
| FR-ANN-002 | P1 | **Ink**: pressure, low-latency stylus, palm rejection, finger/stylus modes; **freehand highlighter** (multiply blend) | Stylus latency feels instant (front-buffered rendering) |
| FR-ANN-003 | P1 | **Shapes**: rectangle, ellipse, line, arrow, polygon, polyline; stroke, fill, opacity | — |
| FR-ANN-004 | P1 | **Text box, sticky note, image/stamp insertion** | — |
| FR-ANN-005 | P1 | **Editing**: undo/redo (≥ 50 steps), eraser, select/move/resize, **recent colors (last 6)**, tool presets / favorite pens | — |
| FR-ANN-006 | P1 | **Standards-compliant annotations** that interoperate with Acrobat, pdf.js and Preview | Round-trip corpus shows no loss |
| FR-ANN-007 | P1 | **More shapes and styles**: cloud, callout with leader line, dashed/cloudy borders, line endings | — |
| FR-ANN-008 | P1 | **Shape recognition** ("smart pen": rough strokes → clean shapes) | — |
| FR-ANN-009 | P1 | **Comment threads and review**: replies, status, author, per-reviewer color, filters; annotation list and summary export | — |
| FR-ANN-010 | P1 | **Voice comments** pinned to a location | — |
| FR-ANN-011 | P1 | **Stamp library**: Approved / Paid / Confidential / custom; dynamic stamps (name, date, time); "Sign here" flags | — |
| FR-ANN-012 | P1 | **XFDF/FDF import/export**; remove all annotations; flatten annotations only | — |
| FR-ANN-013 | P1 | **Hyperlink editor**: create, edit and remove links; auto-link plain URLs | — |
| FR-ANN-014 | P2 | **Measurement tools**: distance, perimeter, area, count, with scale calibration | Stored as standard Measure annotations |
| FR-ANN-015 | P2 | **Study and pro extras**: ruler/grid snap, LaTeX equations, note pages with paper templates, annotation layers, audio synced with ink, caret marks | — |

### 9.8 PDF page and document tools (PDF)

| ID | P | Requirement | Acceptance criteria |
|---|---|---|---|
| FR-PDF-001 | P1 | **Page operations**: reorder, rotate, delete, extract, insert (blank / scan / file), duplicate | All undoable until saved; saved as an incremental update |
| FR-PDF-002 | P1 | **Merge** PDFs and images: drag to reorder, page ranges per file, keep bookmarks, optional bookmark per merged file | 10 × 100-page PDFs merged ≤ 10 s on ref device |
| FR-PDF-003 | P1 | **Split** by ranges, every N pages, by size, or by top-level bookmarks | — |
| FR-PDF-004 | P1 | **Compress**: presets plus a target-size mode; grayscale/B&W conversion; **predicted size shown before export** | Prediction within ± 15 % |
| FR-PDF-005 | P0 | **"Fit under X" submission presets** when exporting scans: ≤ 50/100/200/300/500 KB, 1/2/5/10/20/25 MB; automatic chain (DPI → gray → B&W → quality); **predicted size shown before export**; auto-split into parts if needed; saved presets per portal; works for images too. Applies to other PDFs once the PDF tools ship (v1.1) | Hits the target or explains the best achievable size; never silently exceeds the cap; prediction within ± 15 % |
| FR-PDF-006 | P1 | **Header/footer and page numbers** ("Page x of y"), custom text such as name / roll no. / date | — |
| FR-PDF-007 | P1 | **Security**: password-protect (AES-256) and permissions; unlock with a known password; remove restrictions (an explicit action) | Encrypted output opens in Acrobat/Chrome with the password |
| FR-PDF-008 | P0 | **Safe saving** for scan documents: atomic writes, version snapshot before destructive operations. Incremental saves of other PDFs arrive with the PDF tools (v1.1) | Killing the process during a save never corrupts the file |
| FR-PDF-009 | P1 | **Multi-file page workbench**: one grid across files, drag pages between files, page-range input (`1,5,10-15`), undo/redo | — |
| FR-PDF-010 | P1 | **Interleave** two PDFs (alternate and mix, reverse option), **reverse** and **sort** pages | Duplex fronts and backs combined correctly |
| FR-PDF-011 | P1 | **Split pages** in half or into a grid; **split at separator sheets** (QR/barcode) or at blank pages; **remove blank pages** | — |
| FR-PDF-012 | P1 | **Add text and images** as page content; limited editing of existing text; replace images | — |
| FR-PDF-013 | P1 | **Watermark**: text or image, tiled, angle, opacity, behind or over content | — |
| FR-PDF-014 | P1 | **Bates numbering** and **exhibit stamps** (Exhibit A…, Annexure P-1…, auto-increment) | — |
| FR-PDF-015 | P1 | **Crop/resize pages, N-up, booklet; overlay/underlay** (letterhead, stationery) | — |
| FR-PDF-016 | P1 | **Deskew existing pages; rasterize** ("print to image", optionally re-adding an OCR layer) | — |
| FR-PDF-017 | P1 | **Extract images** at original quality; remove images | JPEG streams passed through unchanged |
| FR-PDF-018 | P1 | **True redaction**: text, area, image pixels, line art; overlay text or codes; mark → review → apply; whole-page; **search-and-redact** (regex and PII presets); automatic sanitize afterwards | Redacted content can't be extracted by any tool in the test corpus |
| FR-PDF-019 | P1 | **Sanitize** (JavaScript, embedded files, XMP, links, hidden text, comments, form actions) and **metadata editor** | — |
| FR-PDF-020 | P1 | **Expert compression panel**: per-image DPI and quality, line-art → B&W, font subsetting, object streams, drop thumbnails | — |
| FR-PDF-021 | P1 | **Compare** two PDFs: word-level diff, side-by-side or stacked, synced scroll, next-change navigation; compare signed version vs current | — |
| FR-PDF-022 | P1 | **Bookmark (outline) editor** (add, rename, nest, reorder; auto-generate via FR-AI-017) and **page-label editor** | — |
| FR-PDF-023 | P1 | **Court-filing preset**: PDF/A + OCR + 300 dpi + A4/Letter + size cap/split + bookmark per exhibit | Output passes veraPDF and meets the cap |
| FR-PDF-024 | P2 | **Advanced tools**: split by text match, poster tiling, flip/mirror, page-box editor, recolor/invert/CMYK, "scanner effect", viewer preferences, space-usage audit, linearize, repair | — |
| FR-PDF-025 | P2 | **Certificate-based (public-key) encryption** for named recipients | — |

### 9.9 Forms (FRM)

| ID | P | Requirement | Acceptance criteria |
|---|---|---|---|
| FR-FRM-001 | P1 | **Fill AcroForms**: text, multiline, comb, checkbox, radio, combo, list, date picker; next/previous field navigation | Field corpus fills correctly; appearances correct in Acrobat |
| FR-FRM-002 | P1 | **Fill & Sign toolbar for flat forms**: text, ✓, ✗, dot, line, comb text, date, initials, signature; long-press magnifier; remembers past entries | Typed input is never lost on blur (avoids a known competitor bug) |
| FR-FRM-003 | P1 | **Save** (fields preserved) or **flatten**; **reset form** | — |
| FR-FRM-004 | P1 | **JavaScript calculations and formatting** (Acrobat `AF*` subset) | Common tax and government forms compute totals |
| FR-FRM-005 | P1 | **Autofill** from an encrypted "My Profile" and from **values extracted from scanned documents**, with confirmation per fill | — |
| FR-FRM-006 | P1 | **Field designer**: every widget type (buttons, signature, date, image, comb, password), properties (required, read-only, tooltip, format, validation), tab and calculation order | — |
| FR-FRM-007 | P1 | **Auto-detect fields** on digital PDFs *and* scanned paper forms → make fillable | ≥ 80 % of fields detected on the eval form set |
| FR-FRM-008 | P1 | **FDF/XFDF import/export** of form data | — |
| FR-FRM-009 | P2 | **Barcode form fields**; **form data export and bulk merge** (CSV/JSON); fill N copies from CSV | — |
| FR-FRM-010 | P2 | **Form submit** (email/HTTP) with consent and egress logging; unlock read-only fields | — |

### 9.10 Signatures (SIG)

| ID | P | Requirement | Acceptance criteria |
|---|---|---|---|
| FR-SIG-001 | P1 | **Create a signature**: draw (pressure, smoothing), type (script fonts, including non-Latin scripts), import an image (automatic background removal and tight crop), capture a paper signature with the camera | An imported photo of a signature on lined paper gives a clean transparent result |
| FR-SIG-002 | P1 | **Signature, initials and stamp library**, encrypted; optional authentication before use | Stored only in encrypted form |
| FR-SIG-003 | P1 | **Place and guided signing**: drag, resize, rotate, color; date stamp; "next field → finish" flow for signature fields | — |
| FR-SIG-004 | P1 | **Non-destructive until Finalize**: placements stay editable; finalizing flattens them, after a version snapshot | You can re-open and move a signature until you finalize |
| FR-SIG-005 | P1 | **Apply to every page**: initials, signature or a "Self-attested / True copy" stamp + date at the same position on all or selected pages | 20 pages self-attested in ≤ 3 taps |
| FR-SIG-006 | P1 | **Digital IDs**: import PKCS#12 (.p12/.pfx), use Android KeyChain (device/MDM), generate self-signed; certificate viewer; delete | Private keys are non-exportable (AndroidKeyStore) |
| FR-SIG-007 | P1 | **PAdES signing in one flow**: B-B, B-T (RFC 3161 timestamp), B-LT (embedded revocation data); visible (appearance builder: name, DN, date, reason, location, logo) or invisible | Corpus validates in Acrobat and the EU DSS validator |
| FR-SIG-008 | P1 | **Certify (DocMDP) and lock fields (FieldMDP)**; sequential signatures; pre-placed signature fields for named signers; "lock after signing" | — |
| FR-SIG-009 | P1 | **Validation panel**: status per signature, chain, revocation, timestamp, changes since signing; view the signed version; compare signed vs current | Matches the EU DSS verdicts on the reference corpus |
| FR-SIG-010 | P1 | **Trust-store management**: system + user anchors, EU Trusted List (LOTL), optional national roots via regional packs, (AATL if the license allows); qualified indicators; plain-language explanations | Government-issued signed PDFs show as valid, with an explanation, once the matching trust list is enabled |
| FR-SIG-011 | P1 | **In-person (hand-off) signing mode** with screen pinning and a PIN to exit | The signer sees only their fields |
| FR-SIG-012 | P1 | **Document timestamp and "add verification info"** (PAdES B-LTA) | — |
| FR-SIG-013 | P2 | **Organization e-seal; validation report export; remove-signature copy; local audit trail / certificate of completion** | — |
| FR-SIG-014 | P2 | **Request signatures from others** via an optional backend or self-hosted DocuSeal/Documenso | — |
| FR-SIG-015 | P2 | **Remote and hardware signing**: eIDAS remote QES (CSC API), national e-ID signing services (regional packs), NFC/USB PIV tokens (YubiKey), smart cards | — |

### 9.11 Conversions (CNV)

| ID | P | Requirement | Acceptance criteria |
|---|---|---|---|
| FR-CNV-001 | P1 | **Images → PDF** (every import format; page size fit/A4/Letter/original; margins; orientation; quality) | — |
| FR-CNV-002 | P1 | **PDF → images** (JPG/PNG/WebP; DPI; page range; one file per page or a ZIP) | — |
| FR-CNV-003 | P0 | **PDF → long image** (vertical stitch) | — |
| FR-CNV-004 | P0 | **PDF/scan → TXT** in reading order | — |
| FR-CNV-005 | P0 | **Scan → searchable PDF** (the default export) | See FR-OCR-004 |
| FR-CNV-006 | P1 | **→ DOCX** keeping layout (from the OCR layout model or the PDF's structured text) | Headings, paragraphs, columns, tables and images preserved on the eval set |
| FR-CNV-007 | P1 | **→ XLSX / CSV** (tables) | — |
| FR-CNV-008 | P1 | **→ PPTX** (each page a slide with an image and editable text) | — |
| FR-CNV-009 | P1 | **→ HTML / Markdown** (incl. Markdown with frontmatter for Obsidian), **→ JSON** structured text | — |
| FR-CNV-010 | P1 | **→ EPUB** (reflowable) | — |
| FR-CNV-011 | P1 | **EPUB / MOBI / FB2 / XPS / CBZ / TXT / Markdown / HTML / web URL → PDF** on device | — |
| FR-CNV-012 | P1 | **PDF/A-2b and PDF/A-3b** export | Passes veraPDF |
| FR-CNV-013 | P1 | **Archival image export**: lossless PNG, multi-page TIFF (LZW / CCITT G4) | — |
| FR-CNV-014 | P1 | **Translated PDF that keeps the layout** (offline Bergamot + re-typeset into the original boxes) | Output is a saved, shareable PDF (unlike overlay-only competitors) |
| FR-CNV-015 | P1 | **e-Invoices**: detect, view and validate ZUGFeRD / Factur-X / XRechnung | — |
| FR-CNV-016 | P2 | **DOCX / XLSX / PPTX → PDF** | — |
| FR-CNV-017 | P2 | **PDF → ODT/ODS/ODP/RTF, SVG, CBZ, PS/PCL/PWG**; **EML/MSG → PDF**; DICOM → PDF | — |
| FR-CNV-018 | P2 | **Tagged PDF / PDF/UA** export from the layout model, with an accessibility checker and alt text (FR-GEN) | Passes PAC/veraPDF UA checks |
| FR-CNV-019 | P2 | **PDF/X**; **QR/barcode generation and stamping**; e-invoice creation (PDF/A-3 + EN 16931 XML) | — |
| FR-CNV-020 | P2 | **Archival metadata**: XMP/IPTC/EXIF editing; front/back pairing for photos | — |

### 9.12 Library and organization (LIB)

| ID | P | Requirement | Acceptance criteria |
|---|---|---|---|
| FR-LIB-001 | P0 | **Home**: recent documents, quick actions (scan modes), continue where you left off. The import action arrives with FR-CAP-012 (v1.1) | Home is interactive within the cold-start budget |
| FR-LIB-002 | P1 | **Folders** (nested), **tags**, **color labels**, **pin/favorite** | — |
| FR-LIB-003 | P1 | **Sort and filter** (date, name, size, type, tag, OCR status); grid/list | — |
| FR-LIB-004 | P1 | **Multi-select bulk operations**: move, tag, share, merge, export, delete | — |
| FR-LIB-005 | P0 | **Rename**; **details sheet** (pages, size, source, type, language, processing and export status). Move and copy wait for folders (FR-LIB-002, v1.1) | — |
| FR-LIB-006 | P0 | **Trash** with 30-day retention; undo snackbar | — |
| FR-LIB-007 | P0 | **Global search** over titles and OCR text: instant, results grouped by Title / Text, hits highlighted on the page image. Filters by tag and folder wait for v1.1 | First results ≤ 150 ms |
| FR-LIB-008 | P0 | **Status badges** per document: processing (OCR), queued, done, failed (with retry); "uploading" from v1.1 | — |
| FR-LIB-009 | P1 | **Tools hub**: every tool grouped (Scan / Organize / Optimize / Convert / Edit / Sign / Secure / AI), searchable, with "Recent" and "Recommended" rows | Any tool reachable in ≤ 2 taps from Home |
| FR-LIB-010 | P1 | **Smart folders** (saved searches) | — |
| FR-LIB-011 | P1 | **Timeline view** | — |
| FR-LIB-012 | P1 | **Version history and restore** (covers compress, redact, flatten, sign) | Restore any of the last N versions |
| FR-LIB-013 | P1 | **Storage manager** (usage, clear caches, compact originals) | — |
| FR-LIB-014 | P1 | **Notes and voice notes** per document; **linked documents** | — |
| FR-LIB-015 | P1 | **People & assets**: assign documents to family members, pets, vehicles or home; per-person views and reminders | — |
| FR-LIB-016 | P1 | **IDs & Cards shelf**: quick access to auto-collected IDs, insurance and tickets; barcodes re-rendered; sensitive cards require authentication | Opens a card in ≤ 2 taps from Home or a widget |
| FR-LIB-017 | P1 | **Application kits**: checklist templates (passport, visa, KYC, admission, loan) with a size cap per item → one ordered PDF or separate files | — |
| FR-LIB-018 | P1 | **Migration import** from CamScanner / Adobe Scan / Genius Scan / Lens exports (folders, ZIPs), keeping names and dates, then OCR in the background | 500 files imported without blocking the UI |
| FR-LIB-019 | P1 | **Open-format library export**: folder tree + originals + PDFs + JSON/CSV metadata (tags, OCR, fields) | Readable without OpenScanner |
| FR-LIB-020 | P2 | **Retention schedules and compliance profiles** ("review for deletion after N years"; Japan e-bookkeeping; IRS retention) | — |
| FR-LIB-021 | P2 | **Offload** to cloud (keep thumbnail, OCR and metadata; download again on demand) | — |
| FR-LIB-022 | P2 | **Teacher batch**: split a class stack every N pages or by detected name/roll no.; roster CSV naming; ZIP per student | — |
| FR-LIB-023 | P2 | **Quick-access emergency documents** (lock-screen-safe widget), **.pkpass import**, **loyalty card wallet** | — |
| FR-LIB-024 | P2 | **Family/shared vault and E2EE sync** (needs a backend or peer-to-peer design) | — |

### 9.13 Send-To, destinations and sharing (SND)

**Every destination is free in every build.**

| ID | P | Requirement | Acceptance criteria |
|---|---|---|---|
| FR-SND-001 | P0 | **Share sheet with options**: PDF / JPG / ZIP / TXT / long image; quality or "Fit under X" preset; page range; filename template; password from v1.1 (FR-PDF-007) | The share sheet appears ≤ 1 s for a 20-page doc (cached exports) |
| FR-SND-002 | P0 | **Save anywhere via SAF**; default export folder | Remembers the folder via a persisted URI permission |
| FR-SND-003 | P1 | **Auto-export on save** to a chosen folder (SAF tree) with a naming template; optional **delete local copy after a verified export** ("inbox mode") | Works with Syncthing, Nextcloud and a Paperless consume folder |
| FR-SND-004 | P0 | **Print** (Android print framework, page range, preview) | — |
| FR-SND-005 | P1 | **Email** with templates (subject/body tokens) and an "email to myself" preset | — |
| FR-SND-006 | P1 | **Google Drive** upload (`drive.file` scope): app folder tree, subfolders, resumable uploads | Works in both flavors (see ARD spike S6) |
| FR-SND-007 | P1 | **Upload queue**: offline-tolerant, retries with backoff, Wi-Fi-only option, progress notifications, per-document status | Survives reboots; no duplicate uploads |
| FR-SND-008 | P1 | **Destination profiles**: one-tap chips {service, folder, format, naming, compression, password, conflict policy}; rules can use them | — |
| FR-SND-009 | P1 | **OneDrive / SharePoint, Dropbox, Box** | — |
| FR-SND-010 | P1 | **WebDAV / Nextcloud** (Login Flow v2, chunked uploads, self-signed certificate option), **SFTP / FTP(S)**, **SMB 2/3**, **S3-compatible** | — |
| FR-SND-011 | P1 | **Paperless-ngx**: token auth; tags, correspondent, document type, storage path, custom fields, ASN; tracks the consume task; email-consume fallback | Uploaded document appears in Paperless with its metadata |
| FR-SND-012 | P1 | **Generic HTTP(S) / webhook**: URL template, headers, multipart fields, token/basic auth, response check (Papra, Docspell, n8n, Home Assistant) | — |
| FR-SND-013 | P1 | **Encrypted library backup and restore** to any destination; scheduled | Restore onto a new phone recreates the library |
| FR-SND-014 | P1 | **Note and work apps**: Notion, Evernote, OneNote, Slack; Google Docs (OCR text) and Sheets (tables) | — |
| FR-SND-015 | P1 | **Obsidian / Logseq**: Markdown sidecar with frontmatter (tags, date, type, OCR text); `obsidian://` links | — |
| FR-SND-016 | P1 | **Local transfer**: Quick Share, QR hand-off, Wi-Fi transfer to a PC browser (local server, PIN, auto-expiry) | LAN only; the server stops when you leave the screen |
| FR-SND-017 | P1 | **Contacts and Calendar** (vCard, ICS) | — |
| FR-SND-018 | P1 | **Share-safe check**: when sharing, detect national ID, tax ID, card and account numbers → offer a masked copy | Offered before the share sheet opens; can be turned off |
| FR-SND-019 | P2 | **Fax** (provider API), **Zapier/Make**, **accounting** (QuickBooks, Xero; regional tools in §9.18), **LMS** (Classroom, Canvas, Teams), **Expensify** | — |
| FR-SND-020 | P2 | **Expiring share links** (needs a backend) | — |

### 9.14 Automation and workflows (WFL)

| ID | P | Requirement | Acceptance criteria |
|---|---|---|---|
| FR-WFL-001 | P1 | **Rules engine v1**. Triggers: processed / captured (mode) / imported. Conditions: type, text contains, matchers (any / all / exact / regex / fuzzy), tag, mode, folder. Actions: rename (template), move, tag, color, export to folder or Drive. Includes dry run, rule log and review-queue integration | A receipt rule files and uploads a new receipt with no taps after capture |
| FR-WFL-002 | P1 | **More rule power**: extracted-field conditions (e.g. `total > 1000`), actions (run a destination profile, set a reminder, move to vault), scheduled triggers (monthly report) | — |
| FR-WFL-003 | P1 | **PDF recipes**: saved tool chains (e.g. OCR → compress → PDF/A → watermark → send); batch over many files; run from the share sheet; JSON import/export | A recipe processes 50 PDFs unattended |
| FR-WFL-004 | P1 | **Automation API for Tasker / Automate / MacroDroid**: intents to scan (mode), export, upload, query; events for "scan finished" and "OCR done" with variables; guarded by a user-granted permission | Documented in `docs/` with examples |
| FR-WFL-005 | P2 | **Watched-folder automation** (SAF tree) | — |
| FR-WFL-006 | P2 | **Local automation endpoint** (LAN REST / MCP) | Off by default; authenticated; LAN only |

### 9.15 Security and privacy (SEC)

| ID | P | Requirement | Acceptance criteria |
|---|---|---|---|
| FR-SEC-001 | P0 | **No account**; every P0 feature works offline (except uploads) | Airplane-mode test of all P0 flows passes |
| FR-SEC-002 | P0 | **Zero network by default**: no request without a user action or user configuration; no analytics or ad SDKs | Automated egress test: fresh install + core flows → 0 requests |
| FR-SEC-003 | P0 | **"What left this device" log**, on by default: every upload, model download, TSA/OCSP call, LLM call (time, host, bytes, document) | 100 % of egress paths logged (test with an instrumented network stack) |
| FR-SEC-004 | P1 | **App lock** (biometric/PIN, timeout, lock in recents) | — |
| FR-SEC-005 | P1 | **Secrets encrypted at rest** (tokens, keys, signatures, profile) via Tink + Keystore | No plaintext secrets in app storage (verified by test) |
| FR-SEC-006 | P1 | **Screenshot blocking option** (FLAG_SECURE) | Always on for vault screens |
| FR-SEC-007 | P0 | **Minimal permissions**, each explained in plain language; zero trackers | Exodus report: 0 trackers; no storage/media permission |
| FR-SEC-008 | P0 | **Model packs work offline**: import packs from a file, mirror URLs, resumable checksummed downloads | A pack sideloaded from a file installs with no network |
| FR-SEC-009 | P0 | **Sensitive scans stay out of the gallery**: scans never go into DCIM; exporting to the gallery is opt-in | Photo-backup apps can't see scans by default |
| FR-SEC-010 | P1 | **Private vault**: separately keyed, biometric, hidden from search, recents, widgets, DocumentsProvider and AI | Vault content unreadable without authentication |
| FR-SEC-011 | P1 | **Secure delete** (crypto-shred for vault items) | — |
| FR-SEC-012 | P1 | **Opt-in crash reporting** with preview and PII scrubbing | — |
| FR-SEC-013 | P1 | **Isolated-process parsing** for PDFs from external sources | A crashing malformed PDF doesn't crash the app |
| FR-SEC-014 | P1 | **No-INTERNET build variant** (`foss-offline`) | The manifest has no INTERNET permission |
| FR-SEC-015 | P2 | **E2EE sync** | — |

### 9.16 Experience and accessibility (UX)

| ID | P | Requirement | Acceptance criteria |
|---|---|---|---|
| FR-UX-001 | P0 | **Design system**: the "Quiet glass" direction (§12) on Material 3 components; dark and light themes designed to the same standard, following the system setting; reduce-motion support | Screenshot tests in both themes; with reduce motion on, no decorative animation plays |
| FR-UX-002 | P0 | **Motion and haptics**: edge-to-edge, predictive back, shared-element transitions (thumbnail → editor → viewer), spring motion, haptic spec (capture, snap, drop, success, error) | — |
| FR-UX-003 | P0 | **Capture → share in ≤ 3 taps** | Verified by UI test |
| FR-UX-004 | P0 | **One-handed**: primary actions anchored at the bottom | — |
| FR-UX-005 | P0 | **Undo-first**: undo snackbars instead of confirmation dialogs; explicit "Finalize" only for irreversible steps | — |
| FR-UX-006 | P0 | **Instant response**: every tap acknowledged ≤ 100 ms; no blocking spinners; long work runs in the background with inline progress | Macrobenchmark interaction traces |
| FR-UX-007 | P1 | **Widgets** (quick scan by mode, recent documents), QS tile, app shortcuts | — |
| FR-UX-008 | P1 | **Adaptive layouts**: compact/medium/expanded; list-detail; keyboard shortcuts, mouse/trackpad (ChromeOS, DeX) | — |
| FR-UX-009 | P0 | **Accessibility**: TalkBack across all P0 flows, 200 % font scale, ≥ 48 dp targets, AA contrast | Accessibility test checks pass; blind-tester sessions |
| FR-UX-010 | P0 | **Localization**: English plus community-translated languages at v1.0 (RTL verified with Arabic); 20+ languages by v1.x via Weblate; per-app language picker | No hard-coded strings (lint enforced) |
| FR-UX-011 | P0 | **No nags**: no upsell pop-ups, no forced login, at most one review prompt | — |
| FR-UX-012 | P1 | **Interactive onboarding** (skippable, ≤ 3 screens) | — |
| FR-UX-013 | P1 | **Customizable Home and tools** (pin actions and destinations) | — |
| FR-UX-014 | P1 | **Drag and drop** across multi-window | — |
| FR-UX-015 | P1 | **Stylus handwriting** in text fields (API 34+) | — |
| FR-UX-016 | P1 | **Low-RAM "Lite" tier** (2–3 GB): lower analysis fps, smaller models, no on-device LLM; same features otherwise | Core flows pass on a 2 GB device |
| FR-UX-017 | P2 | **Wear OS remote shutter** | — |
| FR-UX-018 | P0 | **Glass setting**: Full, Reduced or Frosted (no blur), next to the theme setting; the app also picks Reduced or Frosted on its own for older Android versions, battery saver, reduced transparency and 3 GB devices ([ADR-0011](adr/0011-haze-glass-tiers.md)) | Each tier renders every v1.0 screen legibly (text on glass ≥ 4.5:1); switching applies immediately |

### 9.17 Platform integrations (INT)

| ID | P | Requirement | Acceptance criteria |
|---|---|---|---|
| FR-INT-001 | P1 | **Share target**: receive single or multiple images and PDFs → import or open | — |
| FR-INT-002 | P1 | **Scan-for-result provider**: OpenScanner appears in `GET_CONTENT` / `OPEN_DOCUMENT` pickers and handles `IMAGE_CAPTURE`; a documented SCAN intent / Activity Result contract returns PDF or JPEG URIs, honouring the requested MIME type and an optional size cap | From a Chrome `<input type=file>` on a portal: choose OpenScanner → scan → a PDF under the cap is returned. ODK Collect attaches the result to the correct form field |
| FR-INT-003 | P1 | **DocumentsProvider**: the library appears in the Files app and other apps' pickers (vault excluded; respects app lock) | — |
| FR-INT-004 | P1 | **Android Enterprise managed configurations**: destination allowlist, disable AI/cloud, preset servers and credentials, force app lock/FLAG_SECURE, disable Wi-Fi share, default email recipient, audit-log export | Tested with TestDPC |
| FR-INT-005 | P1 | **Work-profile awareness**; KeyChain certificates from MDM | — |
| FR-INT-006 | P1 | **App Actions / AppFunctions and AppSearch indexing**, where supported | "Scan a document" voice action |
| FR-INT-007 | P2 | **Android Autofill service** fed by scanned IDs (biometric confirmation on every fill) | — |

### 9.18 Regional packs (REG)

| ID | P | Requirement | Acceptance criteria |
|---|---|---|---|
| FR-REG-IN-001 | P1 | **Exam photo and signature tool**: exact pixels + KB range, JPEG, clean white background, signature extraction (dark ink), name + date-of-photo band; presets for SSC, UPSC, IBPS, NEET, JEE, GATE and passport; custom presets | Output matches each preset (px, KB, format) |
| FR-REG-IN-002 | P1 | **Aadhaar masking** to UIDAI format (`xxxx xxxx 1234`), masks the QR code too, VID and PAN partial masks → "masked copy" | First 8 digits and QR unreadable in the output |
| FR-REG-IN-003 | P1 | **Self-attestation preset** ("Self-attested", signature, date) via FR-SIG-005 | — |
| FR-REG-IN-004 | P1 | **GST pack**: GSTIN, HSN/SAC, CGST/SGST/IGST extraction; verification of the e-invoice signed QR; ledger ready for input tax credit; **Tally XML** and **Zoho Books** export | Tally import succeeds on sample data |
| FR-REG-IN-005 | P1 | **Indic UI and fonts** for typed signatures and stamps; India CCA trust anchors (FR-SIG-010) | — |
| FR-REG-IN-006 | P2 | **DigiLocker** (partner API), **Aadhaar eSign** (ESP), **ABHA health records**: feasibility to be confirmed | — |
| FR-REG-EU-001 | P1 | **EU e-invoicing**: view and validate ZUGFeRD / Factur-X / XRechnung; EPC QR and Swiss QR-bill reading | — |
| FR-REG-EU-002 | P1 | **EU Trusted List** validation and qualified-signature indicators (FR-SIG-010) | — |
| FR-REG-EU-003 | P2 | **e-invoice creation** and **eIDAS remote QES** (FR-SIG-015) | — |
| FR-REG-JP-001 | P2 | **Japan e-bookkeeping capture profile** (≥ 200 dpi, 24-bit color, timestamp, searchable by date/amount/counterparty) | — |
| FR-REG-US-001 | P2 | **US presets**: IRS retention, court e-filing size presets (FR-PDF-023) | — |

---

## 10. Key user flows

Tap counts start once the relevant screen is open. A release in brackets marks a flow that needs features
after v1.0.

**F1. Scan → share (≤ 3 taps):** FR-CAP-003, FR-EDT-001/004, FR-UX-003
1. Tap the **Scan orb**. Auto-capture takes pages as the user turns them.
2. Tap **Done** (1). The review screen opens with crop and the Auto filter already applied; crop, filters
   and rotate are on the same screen if the user wants them.
3. Tap **Share** (2), then pick the target app (3).

In the background, OCR has already run, so the shared PDF is searchable. From v1.1 the widget, Quick
Settings tile and shortcuts (FR-CAP-001) open the same flow, and classification and auto-naming name the
document.

**F2. Receipt auto-filed (0 taps after capture) (v1.4):** FR-CAP-017, FR-AI-001/008, FR-WFL-001, FR-SND-006
1. Receipt mode captures the receipt.
2. The pipeline runs: OCR → type = receipt (0.97) → vendor, date, total extracted → rule "Receipts".
3. The rule renames it `Receipt – Croma – 2026-10-05`, moves it to `/Expenses/2026-10`, tags it `#tax` and uploads it to Drive/Receipts.
4. A notification confirms "Filed and uploaded". If confidence is low, it waits in the suggestion inbox instead.

**F3. Portal upload under a size cap (Ana) (v1.1):** FR-INT-002, FR-PDF-005
1. A visa portal in Chrome asks for "Bank statement, PDF ≤ 2 MB". Ana taps *Choose file* → **OpenScanner – Scan**.
2. Ana captures 4 pages. The return sheet shows the "≤ 2 MB" preset and the predicted size of 1.7 MB.
3. Ana taps **Use**. The PDF goes back to the portal.
4. Optionally, the doc is also kept in the library under "Applications".

In v1.0, Ana scans in the app, saves with the "≤ 2 MB" preset (FR-SND-001/002), then picks the saved file
in the portal.

**F4. Fill and sign a received form (v1.3):** FR-VWR-008, FR-FRM-001/002, FR-SIG-003/004
1. Open the PDF from Gmail → viewer → **Fill & Sign**.
2. Fields are highlighted. **Next** moves between them; the profile autofills where available.
3. **Sign** → choose a saved signature → it's placed in the signature field. Add a date stamp.
4. **Finalize** (version snapshot, then flatten) → share back.

**F5. Certificate-sign and verify (Meera) (v1.6):** FR-SIG-006/007/009/010
1. Choose a digital ID (KeyChain or .p12) → select or create a signature field → pick an appearance preset → reason and location → timestamp on → authenticate with biometrics.
2. The incremental save writes PAdES B-T, then adds the LTV info.
3. The validation panel shows "Signed, valid, not modified, timestamped". Acrobat and the EU DSS validator agree.

**F6. Merge and compress for e-filing (v1.6):** FR-PDF-002/005/023
1. Tools → **Merge** → pick files → drag to reorder → bookmark per file.
2. Apply the **Court-filing preset** (PDF/A + OCR + 300 dpi + ≤ 20 MB) and preview the predicted size.
3. Save, or send to a destination.

**F7. Self-hosted pipeline (Lena) (v1.5):** FR-SND-011/003, FR-WFL-001/004
1. Configure the Paperless-ngx destination once (URL + token).
2. Add a rule: any scan → upload to Paperless with tags mapped from OpenScanner tags → delete the local copy after the upload is confirmed.
3. Tasker can trigger a "scan mode: receipt" intent from an NFC tag on the desk.

**F8. Share an ID safely (Sam) (v1.4):** FR-LIB-016, FR-SND-018, FR-AI-018
1. IDs & Cards shelf → national ID card → **Share**.
2. The share-safe check offers "Masked copy (last 4 digits only)". Accept → the share sheet opens.
3. The egress log records nothing, because Android share is a local hand-off.

**F9. Book chapter, hands-free (v1.2):** FR-CAP-015/023, FR-EDT-011
1. Book mode with page-turn auto-capture.
2. The counter shows "pp. 34–35"; pages are split and dewarped, and fingers removed.
3. Export as a searchable PDF with auto bookmarks.

**F10. Ask a letter (v1.7):** FR-GEN-005/006, FR-GEN-002
1. Open a tax notice → **Explain** → "What do I need to do?"
2. The answer gives a deadline and actions, each with a tap-to-source citation, labelled AI-generated.
3. If cloud AI is enabled, a masked-payload preview is shown first and the call is logged.

---

## 11. Non-functional requirements

### Performance and resources
| ID | Requirement |
|---|---|
| NFR-PERF-001 | Cold start → interactive Home < 500 ms on ref device (< 900 ms on a minimum device) |
| NFR-PERF-002 | Scan orb → live camera preview < 700 ms from a warm process (v1.0). Widget/tile → preview < 700 ms warm from v1.1 (FR-CAP-001) |
| NFR-PERF-003 | Detection overlay ≥ 24 fps on ref device (≥ 15 fps minimum) |
| NFR-PERF-004 | Shutter → cropped preview < 400 ms; filter switch < 100 ms |
| NFR-PERF-005 | OCR < 1.5 s/page in the background on ref device (goal; re-set from spike S3, where the research estimate is 2–5 s) |
| NFR-PERF-006 | 500-page PDF: first page < 300 ms; ≥ 99 % jank-free frames while scrolling at 120 Hz. Applies from v1.1 (PDF viewer) |
| NFR-PERF-007 | Every tap acknowledged visually < 100 ms |
| NFR-PERF-008 | Export of a 20-page searchable PDF < 3 s (renders cached) |
| NFR-MEM-001 | Peak memory (PSS) < 300 MB during 100-page batch processing on a 3 GB device; no OOM on 300-page documents |
| NFR-SIZE-001 | `play` base download < 30 MB; `foss` per-ABI APK < 45 MB; large models and language packs on demand |
| NFR-BATT-001 | A 10-minute continuous capture session uses ≤ 5 % battery on ref device. Heavy background work defers on low battery, battery saver or thermal throttling |

### Reliability and data safety
| ID | Requirement |
|---|---|
| NFR-REL-001 | Crash-free users ≥ 99.5 %; user-perceived ANR rate < 0.2 % |
| NFR-REL-002 | No data loss on process death, power loss or storage full: atomic writes, draft recovery, incremental PDF saves (from v1.1). CI exercises documents with 300+ pages |
| NFR-REL-003 | Background jobs are idempotent and resumable; uploads are never duplicated |

### Privacy and security
| ID | Requirement |
|---|---|
| NFR-PRIV-001 | Zero network activity by default (FR-SEC-002); verified on every release |
| NFR-PRIV-002 | 100 % of egress paths logged (FR-SEC-003) |
| NFR-PRIV-003 | 0 trackers (Exodus); no advertising ID; no personal data in logs or crash reports |
| NFR-PRIV-004 | Vault content is never indexed for AI, never sent to an LLM, and never exposed via DocumentsProvider or widgets |
| NFR-SEC-001 | OWASP MASVS L1 overall; L2 controls for the vault, digital IDs, tokens and API keys |
| NFR-SEC-002 | Critical CVEs in native dependencies (MuPDF, OpenCV, etc.) patched within 30 days |
| NFR-SEC-003 | Reproducible `foss` builds; dependency verification; CycloneDX SBOM per release |

### Accessibility, internationalization, compatibility
| ID | Requirement |
|---|---|
| NFR-A11Y-001 | App UI meets WCAG 2.2 AA-equivalent criteria; TalkBack can complete every P0 flow |
| NFR-A11Y-002 | Outputs: searchable PDFs by default (P0); tagged PDF/UA (P2) |
| NFR-I18N-001 | All strings externalized; RTL; locale-aware dates, numbers and currency; correct complex-script shaping (Arabic, Indic, Thai…) in UI, OCR and stamps |
| NFR-COMPAT-001 | minSdk 26 → latest targetSdk; arm64-v8a / armeabi-v7a / x86_64; phones, foldables, tablets, ChromeOS; graceful degradation without GPU/NPU delegates or AGSL |

### Licensing and AI
| ID | Requirement |
|---|---|
| NFR-LEGAL-001 | AGPL-3.0 obligations met: source link in the app, third-party notices screen, corresponding source for every release |
| NFR-LEGAL-002 | `foss` contains only OSI-compatible code **and model weights**; enforced by CI |
| NFR-LEGAL-003 | Proprietary libraries (ML Kit, Gemini Nano) only in `play`, and only after a license review |
| NFR-AI-001 | **Grounding**: any AI-extracted value must appear in the OCR text or pass a validator (checksum, arithmetic, date sanity), otherwise it's marked unverified. Applies from v1.1 (FR-AI-004) |
| NFR-AI-002 | All generated content is labelled AI-generated and links to its sources |
| NFR-AI-003 | No AI-initiated side effect (send, delete, schedule, move to vault) without user confirmation. User-authored rules above the confidence threshold are the only exception. Applies from v1.1 (first AI features) |
| NFR-AI-004 | Eval sets per locale and doc type (IDs, invoices and scripts from several regions); prompt and model regression tests run before any model update |
| NFR-MAINT-001 | Engine modules ≥ 80 % line coverage; module layering enforced in CI; ADRs for significant decisions |

---

## 12. Experience design principles

**Design direction (decided 2026-10-06; revised the same day to "Quiet glass").**
- **Personality: Direction A, "Quiet glass"** (chosen 2026-10-06). It replaces the louder version of
  "Glass on paper".
  - Glass only on things that float: the dock, the Scan orb, the resume card and the camera controls.
    Everything else sits flat on the paper.
  - Documents are the hero: real page thumbnails, and multi-page documents shown as small stacks.
  - One accent moment per screen (for example the Scan orb on the library, the detection edge in the camera,
    the Save button in review).
  - Paper texture at a whisper: pre-baked, never animated. Dark mode is warm graphite card stock; light mode is
    warm off-white.
  - No glowing outlines on ordinary controls. Icons are bare line icons, never boxed (the Fold family, with one
    saffron detail on the active icon).
- **Navigation:** a trimmed floating glass dock with three stops: **Library**, the **Scan orb** (in a round
  cut-out) and **Settings**. Search lives at the top of the library.
- **Tools drawer:** removed from v1.0. Tools return with the PDF suite (v1.1).
- **One review screen:** crop, filters and rotate on one surface with a page strip. It replaces the
  separate Crop and Enhance steps.
- **Themes:** dark and light are designed to the same standard and follow the system setting.
- **Color: Saffron** (chosen 2026-10-06). One warm amber accent: `#F2B13A` on dark, `#955A09` on light (darkened
  from `#A3620A` so accent text reaches 4.8:1 on light paper).
  Dark paper is warm graphite `#161412` with ink `#F5F0E8`; light paper is `#F3EFE7` with ink `#221C14`.
  The Scan orb is **saffron glass** (frosted, amber-tinted, light rim). The camera always uses the dark
  accent. No violet, no flat gradients. It replaces teal, which read as generic and close to CamScanner's
  green; no major scanner owns amber (CamScanner is green, Adobe Scan red, Genius Scan blue).
- **Type: Mona Sans** (chosen 2026-10-06): one variable family (OFL), bundled in both flavors. Titles use
  a wide cut (`wdth` about 120, weight 700, slight negative tracking); interface text uses the normal
  width; numbers use tabular figures. It replaces Sora + Plus Jakarta Sans, which read as generic.
- **Color and type studio:** [design/explorations/2026-10-quiet-glass-studio.html](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/design/explorations/2026-10-quiet-glass-studio.html),
  also a private artifact (https://claude.ai/artifact/Cnqf3bbvPm6dBTaLseM5ut). It shows the five palettes
  and five typefaces that were compared.
- **Motion:** purposeful (rise, press, detection light, filter sweep, processing shimmer, capture
  fly-in), and all of it is disabled by reduce-motion and battery saver.
- **Signature details (idea board, 2026-10-15):** the owner picked 20 of 30 ideas from
  [design/explorations/2026-10-ui-idea-board.html](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/design/explorations/2026-10-ui-idea-board.html) (private artifact
  https://claude.ai/artifact/8aDeyWhPKeyk5FmsmugPy8). They extend Quiet glass rather than replace it: the Fold icon
  family with moving icons, paper-cut spot icons and drawn empty scenes, glass that catches a tilt light, the orb's
  hold-for-modes fan and its hand-off into the camera as the shutter, a dock that tucks on scroll, living stacks, a
  Continue card, wide titles that collapse, the light-trace edge, calm guidance words, the page lift, the darkroom
  reveal, a glass loupe, pages with weight, the cover opening into the document, a desk lamp in the paper, and three
  more theme families (Lamplight, Ink, Linen). The list and where each lives is in
  [design/README.md](design/README.md#signature-details-idea-board-picked-2026-10-15).
- **Superseded:** the earlier "Calm paper" direction, and the louder "Glass on paper" (four-tab dock,
  Tools drawer, glowing teal rims and border beam on ordinary controls).
- **Home:** the library (search at the top, recent documents). Folders arrive in v1.1.
- **Primary design target:** the everyday consumer.
- **Exploration board:** [design/explorations/2026-10-ui-directions.html](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/design/explorations/2026-10-ui-directions.html),
  also published as a private artifact (https://claude.ai/artifact/RcRNsepJ9FdFbYZdzffFdn). It compares
  four directions, navigation options and signature moments.
- **Prototype and design system:** a clickable mock-up of the v1.0 screens (Library, Camera, Review,
  Document, Share, Search, Settings) in dark and light, plus a design-system board, in a private Claude
  artifact (OpenScanner Prototype, https://claude.ai/artifact/G5K4Hdh5ApfE2qzNUT9SdU). Rebuilt in Quiet
  glass, Saffron and Mona Sans on 2026-10-06; sources in `docs/design/prototype/`.

1. **The camera is the front door.** One tap from anywhere in the app via the Scan orb; from v1.1 also the
   widget, tile, launcher icon and scan-for-result.
2. **Automatic first, precise second.** Auto-capture, Auto filter and auto-naming, with every decision one tap away from manual control.
3. **Show, don't ask.** Predicted file size before export; source crop next to every AI value; status badges instead of "is it uploading?" anxiety.
4. **Forgiving.** Undo everywhere, drafts that survive anything, version history, and an explicit "Finalize" only for irreversible steps.
5. **Calm.** No nags, no upsells, no dark patterns; notifications only for things the user started.
6. **Tactile.** Spring motion, haptics on detection, capture, snap and drop; shared-element continuity from thumbnail to editor to viewer.
7. **Inclusive.** Spoken guidance, large text, high contrast, many scripts, works on a 3 GB phone.

**Delight details** (small items users notice):
- "Add pages to last document?" prompt
- edge-drag crop
- an LTR/RTL toggle in book mode
- torch that stays on between scans
- recent colors
- remembers past form entries
- grouped search results
- per-portal size presets
- masked copy offered at share time
- shutter-sound toggle (where legal)
- a dedicated Scan launcher icon

---

## 13. Release plan

**Prioritization decisions (2026-10-06).**
- v1.0 is **scanner-only** (decided 2026-10-06): capture, one review step (crop and enhance), OCR with
  search, and save/share. This replaces the earlier "scanner-first plus basic annotation" scope.
- The identity pillars are **capture quality and speed**, **PDF power tools** and **smart AI organization**.
- The primary design target is the **everyday consumer**.
- The first wave after launch is **Essentials** (v1.1): the features moved out of v1.0. **Capture pro**
  follows as v1.2 (decided 2026-10-06).

Priorities map to releases: **P0 = v1.0**, **P1 = v1.1–v1.9** (v1.7 is the One app redesign, which adds no requirements), **P2 = v2+**.

**The release column below follows the ROADMAP's milestone map, which moved the numbering when Capture pro
was folded into v1.0** ([ROADMAP §3](ROADMAP.md#3-milestone-map)). Old v1.2 is now part of v1.0, so every
release after it moves down one: what the table used to call v1.3 is now v1.2, and so on through v1.7, which
is now v1.6. The *content* of each row is unchanged — only the number it carries. Milestones M11–M15 are the
v2 line. The ROADMAP's map is the authority; this table is its release-numbered view.

| Release | Milestone | Theme | Requirements (FR-…) | Exit criteria |
|---|---|---|---|---|
| **v0: Foundations** | — | Scaffold, CI (both flavors), design system v0, perf harness, eval datasets, spikes S1–S16 ([ARD §22](ARD.md#22-risks-and-phase-0-technical-spikes)) | none (enablers) | Every spike answered; ADRs recorded; budgets measurable in CI |
| **v1.0: Scanner MVP** | M1 | Complete scanner: real engines, every capture mode, quick entry, Capture pro, clean-up, release-ready. Capture → review (crop and enhance on one screen) → OCR → search → share | All **P0** (60: 44 features + 16 cross-cutting UX/security rules) + the capture, enhance and scan-OCR P1 items | The capture → review → OCR → search → share loop meets all P0 acceptance criteria and the NFR budgets that apply; zero-egress test; F-Droid submission; Play open testing → production |
| **v1.1: Organize and send** | M2 | Folders and tags, app lock, auto-naming, Drive and auto-export, adaptive layouts; import and share target, widgets, QS tile, shortcuts | CAP 001, 012 · AI 001, 003, 004 · VWR 001, 002, 003, 004, 005, 006, 007, 008 · ANN 001, 002, 003, 004, 005, 006 · PDF 001, 002, 003, 004, 007 · SIG 001, 002, 003, 004 · CNV 001, 002 · OCR 021 · LIB 002, 003, 004, 009 · SND 003, 005, 006, 007 · SEC 004, 005, 006 · UX 007, 008 · INT 001, 002 | Acceptance criteria of these requirements met; NFR-PERF-002 and NFR-PERF-006 met; annotation interop corpus passes; zero-egress test still passes |
| **v1.2: PDF essentials** | M3 | Viewer, annotation, visual signatures, page tools, Tools hub | VWR 001–008, ANN 001–006, SIG 001–004, PDF tools | Tools work on a corpus; annotation interop corpus passes |
| **v1.3: Forms and review** | M4 | Forms, Fill & Sign, full annotation and review, viewer pro | PDF 006, 009, 010, 011, 012, 013, 014, 015, 016, 017, 020, 022 · FRM 001, 002, 003, 004, 005, 006, 007, 008 · SIG 005 · ANN 007, 008, 009, 010, 011, 012, 013 · VWR 009, 010, 011, 012, 013, 014, 015, 016, 017, 018 · EDT 018 · OCR 008, 011, 012, 015 · CAP 028 · CNV 006, 007, 008, 009, 010, 011, 013 · LIB 012 · SEC 013 · UX 014, 015 · WFL 003 | Forms corpus fills correctly; DOCX eval targets; annotation interop corpus passes |
| **v1.4: PDF toolkit and conversions** | M5 | Page workbench, layout OCR, DOCX/PPTX/EPUB, recipes | PDF pro tools, CNV, OCR layout | Conversion eval targets met on the corpus |
| **v1.5: Smart organization** | M6 | Review inbox, extraction, semantic search, rules, shelves | AI 002, 005, 006, 007, 008, 009, 010, 011, 012, 013, 014, 015, 016, 017, 018 · WFL 001, 002 · OCR 009, 010, 016, 017, 018 · LIB 010, 011, 013, 014, 015, 016, 017 · SND 018 · UX 013 · CNV 015 | AI eval targets; suggestion acceptance ≥ 80 % |
| **v1.6: Connected** | M7 | Every destination, self-hosting, backup, migration, automation, enterprise | SND 008, 009, 010, 011, 012, 013, 014, 015, 016, 017 · WFL 004 · CAP 031, 032 · LIB 018, 019 · INT 003, 004, 005, 006 · SEC 014 | Each destination passes contract tests; MDM tested |
| **v1.7: One app** | R | The whole-app redesign from the 2026-10-20 critique: four dock stops, tools on the document, one delete rule, every screen in Quiet glass | No new requirements (quality pass over every FR-UX screen) | A fresh design critique scores at least 30/40 with no P1 |
| **v1.8: Trust** | M8 | PAdES signing and validation, redaction, archival, vault | SIG 006, 007, 008, 009, 010, 011, 012 · PDF 018, 019, 021, 023 · CNV 012 · SEC 010, 011 · REG-EU 002 | Signing corpus valid in Acrobat + EU DSS; redaction corpus leaks nothing; veraPDF passes |
| **v1.9: Assistant** | M9 | Hybrid generative AI with a privacy firewall | GEN 001, 002, 003, 004, 005, 006, 007, 008, 009 · CAP 029 · CNV 014 | Injection corpus passes; grounding checks |
| **Regional packs** | M10 | Optional, community-driven, any time after v1.5 | REG-IN 001, 002, 003, 004, 005 · REG-EU 001 | Pack-specific acceptance criteria |
| **v2** | M11–M15 | **P2** items, prioritized by community demand | All P2 | — |
| **Pro unlock** | M16 | One-time purchase (§14) | — | Only after the product is feature-complete |

Each release is a usable product on its own. Within a release, work is ordered by dependency first, then
by user value. The order of v1.3–v1.7 can change based on beta feedback. Whether Capture pro (v1.2) should
come before Essentials (v1.1) is open (§16).

---

## 14. Monetization (deferred)

Monetization is **intentionally the last phase**. There is no billing or gating code until the product is
feature-complete. When it comes:
- **Model:** a single **one-time Pro unlock** on Google Play. No subscriptions, no ads.
- **The F-Droid build stays fully unlocked** (AGPL; community goodwill).
- **Never gated:** capture, editing, OCR, export (any format), every destination, privacy and security
  features, accessibility features. Scans are never held hostage, and nothing is watermarked.
- **Honesty:** anything that is Pro is marked *before* the user starts the task. No nags.
- Candidate Pro areas are evaluated against these principles in Phase 4.

---

## 15. Risks

| Risk | L | I | Mitigation |
|---|---|---|---|
| Scope is very large (≈ 330 requirements) | H | H | Strict P0 gate; parallel P1 tracks; ADR plus a priority call for every addition |
| Open-source OCR/detection quality falls short of incumbents | M | H | Phase-0 bake-offs; fine-tuning; eval harness; pluggable engines |
| MuPDF integration (JNI memory/threading, missing PDF/A and tagged writers) | M | H | Engine-actor design; isolated process; we write the PDF/A and tag writers ourselves |
| PAdES interop (SubFilter, LTV) | M | M | Spike S2; upstream patches; validation corpus |
| Licensing (ML Kit with AGPL; Gemma Terms models in `foss`) | M | M | OSS-first engines; license gate in CI; legal review before `play` accelerators |
| Small on-device models hallucinate | M | H | Grounding validators, citations, review inbox, no AI side effects without confirmation |
| Prompt injection via documents routes data externally | L | H | Sanitizer; untrusted docs can't trigger sends; confirmation gates |
| Device fragmentation (cameras, lenses, low RAM) | H | M | Lens heuristics, device lab, Test Lab matrix, Lite tier |
| OAuth app verification (Google, Microsoft) delays destinations | M | M | `drive.file` scope; start verification in Phase 1; SAF fallback |
| Regional feature accuracy (exam presets change yearly) | M | M | Presets as data files, updatable without an app release; community contributions |

---

## 16. Open questions

1. ~~Market focus~~: **resolved 2026-10-06**. Global, with no single-country focus (A1).
2. **Name and trademark:** check "OpenScanner" (an "OpenScan" project exists in 3D scanning). Choose the application ID (e.g. `app.openscanner` or `io.github.sayantanroy47.openscanner`).
3. ~~**SPDX**~~: **resolved 2026-10-07**. `AGPL-3.0-or-later` (matches MuPDF).
4. **`play` accelerators:** legal opinion on shipping ML Kit / Gemini Nano with AGPL MuPDF.
5. **Google Drive in `foss`:** an auth path without Play Services (ARD spike S6).
6. **Telemetry:** none, or an opt-in privacy-preserving aggregate report (e.g. a local report the user can share)?
7. **Trust anchors:** which lists ship by default (system, EU LOTL, national roots as regional packs; AATL redistribution terms)?
8. **Default TSA list** for timestamps (free public TSAs vs user-configured only).
9. **Office → PDF (P2):** an on-device engine or an optional self-hostable conversion service?
10. **Model training data:** train or fine-tune our own detection/classification models (dataset licenses) vs adopt existing ones.
11. **Translation platform:** hosted Weblate (libre plan) vs Crowdin.
12. **Pro unlock contents** (Phase 4).
13. ~~**Release order:** Should Capture pro (now v1.2) come before Essentials (v1.1)?~~ Resolved 2026-10-06:
    Essentials (v1.1) comes first, then Capture pro (v1.2).

---

## 17. Glossary

| Term | Meaning |
|---|---|
| AcroForm | Standard interactive PDF form technology (vs XFA) |
| ASN | Archive Serial Number (Paperless-ngx) |
| DocMDP / FieldMDP | PDF signature permissions: certify a document / lock fields |
| DSS / LTV | Document Security Store / Long-Term Validation: embedded certificates and revocation data |
| eSCL | Driverless network-scanning protocol (AirScan) |
| FTS5 | SQLite full-text search engine |
| LiteRT / LiteRT-LM | Google's on-device ML runtime (formerly TFLite) / its LLM runtime |
| MRZ | Machine-Readable Zone on passports and IDs (ICAO 9303) |
| PAdES (B-B/B-T/B-LT/B-LTA) | PDF Advanced Electronic Signatures baseline levels (ETSI EN 319 142) |
| PDF/A, PDF/UA | ISO archival / universal-accessibility PDF profiles |
| SAF | Storage Access Framework (Android system file picker and providers) |
| TSA | Time-Stamping Authority (RFC 3161) |
| XFA | XML Forms Architecture (legacy Adobe dynamic forms) |
