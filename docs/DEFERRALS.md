# Deferrals

> **Where each deferral is closed:** [ROADMAP.md §16](ROADMAP.md#16-deferrals-where-each-one-is-closed). Every item
> below has a named phase in Milestone 1.

Everything the plan through Phase 12 asked for was believed built, and everything that is *not* built is named
here with its reason. §8 records what a later audit found built but not connected. Two kinds of entry appear:

- **Environment-imposed** — the work is understood and the seam exists, but this machine cannot produce
  or verify the artifact. These are not judgement calls; they are hardware and network limits.
- **Deliberately cut** — the work was in scope and was left out because a half-built version would be
  worse than none. These are listed so the gap is a decision rather than an oversight.

The rule throughout has been that a deferral is recorded *where a reader will find it*: in the class
that would have used the missing piece, in the test that cannot run, and here.

---

## 1. Native model weights

Four engines have their interfaces, their registries, their pipeline steps and every consumer of their
results built and tested. None has its weights, because the weights are downloads this environment cannot
fetch or validate.

| Engine | Where the seam is | What runs instead | What is missing |
|---|---|---|---|
| Page detection | `DocumentDetector`, `DetectorRegistry` | `ClassicDocumentDetector` — Sobel gradients, non-maximum suppression, connected-component contour fitting, quad scoring. Tested against synthetic pages. | `DocQuadNet` on ONNX Runtime. The registry already prefers `DetectionSource.ML` and falls back when `isAvailable` is false, so adding it is one implementation. |
| Text recognition | `TextRecognizer`, `RecognizerRegistry`, `OcrJob` | The whole pipeline: `ocr.json`, the reading-order text, the PDF text layer, the FTS index, the TXT export. | PaddleOCR's detection, recognition and classification weights. `RecognizerRegistry.active()` returns null with none, and the UI reports "text recognition unavailable" rather than failing. |
| Barcode decoding | `BarcodeDecoder` | `BarcodeCaptureMode` configures the capture correctly — right filter, right document type, auto-capture off. | zxing-cpp's native build. With a decoder supplied the mode names the document after what it read; without one it is a well-configured photograph of a label, which is a real feature and not the same thing as decoding. |
| Learned enhancement | The `ml_enhance` flag | `AutoEnhance` — the decision rules, from a page's histogram, all tested. | A learned pass on top. The classic path is the plan's own fallback. |

**What this means in practice.** Every path that needs a model runs behind its flag with its documented
fallback. A build with no weights is a working scanner with a weaker detector, no OCR text and no barcode
decoding — not a broken one.

## 2. The PDF writer - resolved in M1 1.11

MuPDF 1.28.5 is vendored under `third_party/mupdf` and built from source (`engine/pdf/mupdf`); the hand-written writer is
deleted. CCITT Group 4 for bilevel pages, a Unicode text layer, and deterministic bytes are tested on the device against
MuPDF's own reader and the platform's `PdfRenderer`. What the build leaves out is in `third_party/mupdf/VENDORED.txt`; the
consequence worth knowing is that a PDF using a font it does not embed, other than the Base 14, may show boxes for those
glyphs when rendered (the Noto, CJK and SIL sets are not built).

## 3. FTS5 and the trigram tokenizer - resolved in M1 1.10

The index is FTS5: a word table and a trigram table, created by migration and queried with `@SkipQueryVerification`
(Room's build-time SQLite does not know the tokenizers; the device suite checks every query against the shipped one).
The 2,000-page substring bound is gone; only queries of one or two characters are scanned, over the 5,000 most recent
pages, and that scan was measured at 12 ms in its worst case. What stays open is in section 8 (1.10 rows).

## 4. Robolectric: fixed, and what it still cannot do

**This entry used to say Robolectric cannot run here at all. That is no longer true (1.1-02), and the fix
was not the one this file predicted.** It said the fix was a JDK 21 — but the same entry records that this
machine's only JDK is 24, so the advice could not be followed, and the build went on pinning a toolchain 21
that did not exist.

The real cause is narrower than "a JDK newer than 21": Robolectric 4.17 reflects into `java.io.FileDescriptor`
internals that the module system closes by default. That is what `--add-opens` is for, and
`AndroidCommon.kt`'s `ROBOLECTRIC_JVM_ARGS` now opens them for every `Test` task. Robolectric 4.17 is also
still the newest release, so upgrading was never an option either.

**What this unblocked:** `RobolectricCanaryTest` proves the framework loads, a `View` constructs, a
descriptor-backed stream reads, every `ThemeVariant` qualifier parses and night mode reaches the
configuration. On top of that the screenshot lane records and verifies **126 baselines** across the design
gallery, Settings, Search and Licences — all under Robolectric, on JDK 24.

**What still cannot run under Robolectric, and it is a different problem.** The app's SQLite is
`BundledSQLiteDriver`, and its `sqlite-bundled` artifact ships **only a `.module` and a `.pom`** — no jar and
no native library — because it is built for Android ABIs. Any test that opens the real database fails with
`UnsatisfiedLinkError: no sqliteJni in java.library.path`, and a JDBC-backed alternative would use a
different SQLite from the one the app ships, which is the one thing such a test must be about.

**So database tests run on the emulator**, in the `androidTest` source sets: `core:database` and `core:data`,
8 tests. That is not a compromise; `docs/database.md` §4 states it as the rule, and the emulator lane is
where the plan puts those tests anyway. Two further rules learned by hitting them are recorded there too —
plain identifiers for `androidTest` method names (D8 rejects the spaces Kotlin puts in the synthetic classes
a backticked name produces), and building the database through `DatabaseFactory` rather than a hand-built
builder.

## 5. Device-only verification

Cannot be run here at all. The plan's own gates, listed so they are not mistaken for passing:

- **NFR-PERF-002/003/004** — the detector's 10–15 Hz budget, capture-to-thumbnail latency, export
  throughput. The guidance engine's tests assert a *generous* CI ceiling (250 ms) where the real number
  is measured on a device.
- **The golden-image and OCR eval harnesses** — they need a corpus of real photographs. The detector's
  tests use synthetic fixtures, which is the right choice for testing an algorithm: a drawn page is the
  one case where the right answer is known exactly, so a failure means the algorithm is wrong rather
  than that the photograph was hard. It is not a substitute for the eval set.
- **The interop corpus** — `qpdf --check`, pdf.js and Acrobat against the exported PDF. The unit tests
  verify structure, passthrough and determinism from the bytes; they cannot verify that a third-party
  reader is happy.
- **TalkBack sessions**, the camera spike S12 decision, tap-to-focus, lens selection, warm-provider
  handoff, shutter sound and haptics.
- **Macrobenchmark baseline profiles.**

## 6. Deliberately cut

| Cut | Why |
|---|---|
| The crop editor's magnifier loupe | A finger covers the corner it drags, so a real crop editor magnifies that region. It needs a second decode and an overlay — neither hard, both worth doing once the crop is proven correct on a device. A correct editor without it beats a pretty one half-built. |
| The rotate glyph | The core Material icon set has no rotate icon, so rotate shares the refresh glyph and reset is a labelled button. Pulling in the extended icon pack for one glyph is not a trade worth making. |
| The export preset row in the share sheet | `ExportPresets` and `SizeOptimizer` are complete and tested; the sheet's own preset picker is not rendered. The sheet exposes format, range, quality and the searchable-text switch, which covers the same ground less conveniently. |
| Language pack download UI | `LanguagePackManager` and `LanguagePackRegistry` are complete and tested. Nothing offers an install because **this build has no network access**, so the button could not work. The privacy section lists what is installed and can remove a pack. |
| Search result page-jump | Opening a result goes to the document rather than to the matched page. Landing on the right page needs the reader's own scroll-to-match. |
| `scripts/` new-module generator, CI workflow, Konsist tests, ktlint, screenshot tests, lint baseline | **Mostly closed by Phase 1.1.** The generator is now `./gradlew newModule` (1.1-20) rather than a script, so it works on Windows and Linux; Konsist (1.1-06), ktlint (1.1-05), the screenshot lane (1.1-11) and lint with no baseline (1.1-08) all exist and run. **CI itself is still unwritten** — every check is a Gradle task `verifyAll` can hand to a runner, but no runner is configured. |

## 8. Built but not connected (audit of 2026-10-07)

A read-through of the code on 2026-10-07 found pieces that are implemented and unit-tested but not wired into the
running app, and a few defects. The statement at the top of this file ("everything … is built") was too strong.
These items were not deferred on purpose; each one is now a task in
[implementation/M1-scanning.md](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M1-scanning.md).

| Area | Finding |
|---|---|
| Camera | `CameraScreen` never calls `facade.setAnalyzer`, so detection, guidance and auto-capture never run on a device. There is no `ImageProxy` → `LumaImage` converter, no quad overlay and no hint text |
| Camera | The Finish button calls `onFinished` directly, bypassing `CameraAction.Finish`: `onSessionFinished` never runs and the document stays a draft |
| Camera | `mode.onCaptured` runs before the page is added to the session, so `lastPageId()` throws on the first capture of any non-Document mode |
| Camera | No mode picker; `CameraRoute` has no arguments and `CameraLauncherImpl` ignores `modeId`; `id_card` vs `idcard` id mismatch |
| Camera | The detected quad is never persisted, so every page keeps a full-frame crop |
| Camera | Torch, level, shutter sound and haptics are state flags only; no tap-to-focus, lens choice or warm provider |
| Drafts | "Resume" promotes the draft instead of reopening it in the camera; no "add pages to a document" route |
| Review | Nothing navigates to `EditorRoute`, so the review screen can't be reached; the crop is drawn over the already-cropped render |
| Render | `Recipe.rotation` is never applied; `detail`, `shadowRemoval`, `paperWhitening` and `whiteBalance` are ignored; `AutoEnhance` has no production caller; the `auto` filter is skipped; render cache key omits engine versions |
| Render | There is no `ml_enhance` flag or step in code (only in docs); (`AGSL_FILTER_PREVIEW` was deleted in 1.6 and OpenCV was dropped in 1.5-09; ONNX Runtime has been used since 1.3) |
| Document | Page grid shows numbers, not thumbnails (nothing writes `thumbPath`); no scrubber, drag-reorder, insert or retake; only delete can be undone |
| Export | `PAGES_FROM_RENDERER = false`: exports use the originals, ignoring crop and filters; quality, size and `oneBit` are not applied; `SizeOptimizer` and `ExportPresets` have no production caller; the PDF text layer is hard-coded to `null` |
| Export | Grayscale JPEGs are declared `/DeviceRGB`; non-ASCII OCR text becomes `?`; export cache key ignores page content and engine version; `TextExporter` is not registered |
| Share | Print loads the PDF into a `WebView`, which can't render it; Save has no persisted folder; JPG save writes only the first page; no quality or page-size control (§6 above says otherwise) |
| Design | Mona Sans is not bundled (`TypeTokens` uses the system font); the paper texture asset is `null`; only a few design-system components animate, so the motion vocabulary of the approved prototype is missing; Settings has no Scanning or Text recognition section |
| Tests | **Partly closed by Phase 1.1.** `androidTest` source sets now exist in `core:database` and `core:data` (8 tests, on the emulator), and the screenshot lane covers the design gallery, Settings, Search and Licences. **Still missing:** tests for the camera, the render pipeline, the exporters other than PDF, share, and the document and library view models. |

## 7. One further note on the repository

The first twenty-six commits tracked build output: 14,411 of 14,683 files were compiled classes, merged
resources and Gradle cache indexes, because there was no `.gitignore`. The object store reached 8.45 GiB
of loose objects and `git gc` began failing on every commit, which is how it surfaced. Commit `04087bdb`
adds the `.gitignore` and untracks it; `42abe68c` fixes the patterns, one of which had let
`build-logic/build/` through.

The tracked tree is 273 files. The objects already in history were not rewritten — that would be a
force-push across twenty-seven commits for a cosmetic gain in a local repository. `git gc --prune=now`
has since removed the unreachable loose objects.

## 8. Recorded during the M1 implementation

What was skipped, replaced or left unmeasured while M1 was built, so the final report and the release notes can be
honest about it. Each row names the task it belongs to. A row is deleted when the work lands, and the commit that
deletes it says so.

| Task | What is not done | Why, and what stands in for it |
|---|---|---|
| 1.6-02 | The 30-page golden corpus with an SSIM >= 0.995 gate | Needs photographed pages and expert-approved outputs. `FilterDeviceTest` instead asserts what each filter must do to a synthetic, unevenly lit page, on the device |
| 1.6-06/07 | AGSL preview shaders and the preview/export parity harness | Preview and export call the same native code, so they cannot differ; a second implementation would add the possibility. `Flags.AGSL_FILTER_PREVIEW` is deleted |
| 1.6-11 | `OrientationRunner` >= 98 % and `AutoFilterRunner` >= 90 % | No labelled photographs. The orientation model measured 61 of 64 on rendered test pages |
| 1.6-12 | The learned illumination/shadow-removal spike | Not run; FR-EDT-013 stays with 1.18/1.19 |
| 1.7-01 | Home quick actions per mode on the library screen | The Main artboard has no such control and new artboards are out of scope; the camera's mode row is one swipe from every mode |
| 1.7-03 | A printed ID card measured with a ruler | Device sign-off. The sheet is measured on the emulator at 85.6 x 54 mm +/- 0.6 mm (`SheetDeviceTest`) |
| 1.7-04 | A draggable split line in review, and page numbers kept with the pages | The book modes show the next spread's pages ("pp. 34–35") on a chip that moves on two a shot; a tap sets the page the next spread starts on (`BookCounter`). The numbers are shown, not stored: pages carry no printed page number, and the document's titles are not numbered. The cut is placed by the gutter finder and the crop handles move either half's edges; there is no single split line to drag |
| 1.7-05/06 | Whiteboard/receipt detection tuned on eval sets, and a tall-receipt eval | No eval sets. The modes carry an aspect range and a glare tolerance (`DetectionHintsTest`) |
| 1.7-08 | Small or distant codes measured on a phone | The barcode mode now asks for a 1280 x 960 analysis stream (seen bound at that size on the emulator, 2026-10-13); the other modes keep 640 x 480. How much farther a code reads on a real phone is not measured |
| 1.7-07 | Vendored native libraries on the Licences screen | `licensee` reads Maven POMs; libjpeg-turbo, zxing-cpp and its libzueci and librscpp are not Maven components. NFR-LEGAL-001 needs a hand-written entry before release (task 1.26) |
| 1.8-01 | The S3 spike: PP-OCRv6 tiny/small and Tesseract compared with PP-OCRv5 mobile | Only v5 mobile was measured. The rows for the others in `docs/models.md` stay candidates |
| 1.8-02 | The per-line 0/180 orientation classifier | The page's own orientation is settled first (1.6-09); a page of upside-down lines on an upright sheet is rare |
| 1.8-14 | OCR concurrency measured on a flagship | A flagship works two pages of a document at a time (`TierPolicy.pagesAtOnce`); Lite and Standard stay at one, because each page in flight holds its picture and the recogniser's working memory and 1.24 is already over its memory budget. The speed-up on a real flagship is not measured |
| 1.8-11 | Boxes for words a person typed | An edit that adds, removes or joins lines now matches each edited line to the page line it still mostly is (`OcrEdit.matchLines`) and keeps that line's box; only a line that matches none has no box, so the overlay cannot mark its words |
| 1.9-05 | The download notification on a device | Built: the download runs as a foreground data-sync job with its percentage and Cancel in the shade (`PackNotifications`); the notification permission is asked when a download starts and a refusal only hides the notice. Not seen on a device: no pack was downloaded in this pass |
| 1.9-09 | CER <= 5 % per script on rendered fixtures | The models are verified by hash and loaded by script, but the multi-script fixtures and the run are not done. Tamil and Telugu would have one test font each; Hebrew has no PP-OCRv5 recogniser |
| 1.9-10 | The script classifier and the low-confidence suggestion chip | Not built. Recognition uses the person's chosen languages; nothing yet suggests a pack from the page's script |
| 1.10-01 | The word index uses the `porter` stemmer on top of `unicode61 remove_diacritics 2` | The plan names `unicode61` alone. Stemming is what makes "invoices" find "invoice"; it is applied to every language, which is harmless for scripts without inflection and imperfect for others |
| 1.10-06 | The page-jump opens the page viewer (`PageViewerRoute(documentId, pageId, query)`), not `DocumentRoute` | The viewer zooms once onto the first matching word (`matchFocus`, seen on the emulator on 2026-10-13); the other matches are marked on the page but not stepped through |
| 1.10-07 | The 10,000-page figures are an emulator guide only | A device sign-off on a real phone is open |
| 1.10 | `highlight()` offsets mapped to word boxes | The page marks words by matching the query against the recognised words (`OcrHighlights`), which agrees with the index on case, accents and the plural "s", but not on every stem the porter tokenizer reduces |
| 1.11-07 | The S11 estimator within +/-15 % on a corpus; a 2-page certificate legible at 200 KB | A PDF that no setting fits under the cap is now cut into the fewest consecutive parts that each fit, named "Title (1 of 3).pdf" and shared together (`ExportDocument.inParts`); a single page over the cap still returns the smallest attempt, marked as missed. No corpus exists to evaluate the estimator on |
| 1.11-09 | `PresetRepository` in `core/presets`, and the predicted sizes measured | Each preset chip shows what it is likely to come to for this document ("Email · ~1.2 MB"), from the current export's real size and `SizeModel`, never above the preset's cap; it is a model and is not measured against built files. Quality and paper size are under More options. The repository is in `core:domain` beside `ExportPresets`, because it needs `ExportSpec` and the module graph does not let `core:presets` see it |
| 1.11-11 | Printing proven through a real print service | `PdfPrintAdapter` streams the file and its copy loop is unit-tested; the framework's callbacks cannot be constructed outside it, so no test drives `onLayout` and `onWrite` |
| 1.11-13 | `qpdf --check` and `mutool` in the interop lane | Neither is installed on this machine; `tools/interop/run.py` runs them when they are on the PATH and says when it skipped them. pdf.js ran and passed |
| 1.11 | The text layer for a bilevel page that was scaled down | The words keep their boxes as fractions of the page, so the layer still sits on the scaled page; not measured against an eval |
| 1.12-01 | An approved artboard for Import | The entry is a chip beside the Trash chip on the library and a text button on the document's action bar; the library and document baselines were re-recorded for them, and the import screen has baselines of its own (the two doors, a run in progress, a run that left a file out). No artboard was drawn for it |
| 1.12-03 | Encoding through `JpegCodec`; the `BitmapFactory` path for Android 8 and 8.1 | A decoded picture is written with `Bitmap.compress`. The older-platform path is the same code the capture review uses, but this machine's emulator is Android 16, so it is not exercised. HEIC and AVIF decoding depend on the device's decoders (both worked on the emulator) |
| 1.12-04 | The migration for `SourceMode.IMPORT` | None is needed: the mode is stored as text, and an older build reads an unknown mode as `document` |
| 1.12-05 | Sharing from the Files app's own screen, and `VIEW` of a PDF | The share target is exercised by sending its `SEND` intent, not by tapping through the Files app. `VIEW` waits for the viewer |
| 1.12 | "The library stays interactive" measured as frame time | Measured as the latency of the library's own query on the main thread during a fifty-file import, not as jank |
| 1.13-01 | Screenshot baselines and an approved artboard for the shortcuts, tile and widgets | They are system surfaces; the widgets follow the home palette (paper, ink, accent) in light and night, and the return screen follows the export sheet. Neither has a baseline. The Scanning card gained a "scan icon" row, which changed the Settings baseline |
| 1.13-02 | Widgets seen on a real launcher; "widget or tile to preview under 700 ms warm" | Widgets are checked as provider metadata and as rendered Glance trees on the host, and the tile and shortcuts by launching them on the emulator. The latency sign-off needs a device and a person with a stopwatch, and has not been made |
| 1.13-03 | `startActivityAndCollapse(PendingIntent)` below Android 14 | The old overload is used there (suppressed lint). Not run on an emulator older than API 36 |
| 1.13-04 | The volume key on a physical phone | Driven on the emulator on 2026-10-13: a volume-down press on the live camera took a page. Not tried on a physical phone |
| 1.13-05 | Holding a page up from the caller's side | The positive path (camera sees a page, person presses Send) is covered inside the app by a test that stages a scan; the cross-app script proves the request reaches the scan activity and cancels cleanly, not that a page was captured, because the emulator's virtual scene needs a person |
| 1.13-07 | Chrome `<input type=file>` and ODK Collect | Manual checks, not made. `scan-intent.md` says so |
| 1.13 | `core:presets` still has no content | Unchanged by this phase |
| 1.14-02 | A phone-number library | Decided against libphonenumber (about 600 KB with its metadata) for the pattern in `ContactExtractor`: 7 to 15 digits with the usual separators, the label printed beside it kept. The number goes to the Contacts app as printed after the person has confirmed it on the sheet. Regional validation and formatting wait for a feature that needs them |
| 1.14-02 | An approved artboard for the contact and passport sheets | Their contents now have baselines (a card read, a passport read, a passport not read), drawn on the sheet's surface because a bottom sheet opens in a window a screenshot does not see; they follow the Details sheet's surface, type scale and list rows, and no artboard was drawn for them |
| 1.14-03 | Recognition constrained to `A-Z0-9<` and a dedicated OCR-B model | The recogniser has no character whitelist, so the constraint is applied to its answer (each position read as the class of character it can hold, the check digits deciding whether it held). No OCR-B model was trained or bundled; a zone the engine splits, drops a line of or misreads beyond that is not recovered. On the drawn page the engine dropped the last character of the second line, so the composite digit was flagged |
| 1.14-03 | Fields as custom fields | Stored as a JSON row per document in `document_fields`; M6 moves them to custom fields. They are read when the pipeline finishes, and again by "Read again" on the sheet. They are not recomputed when the person edits the recognised text |
| 1.14-04 | Card and MRZ eval sets of real photographs | No corpus exists in this repository. The eval is a drawn business card and a drawn passport page (the system monospace face, not OCR-B) through the real pipeline and recogniser on the emulator. It shows the chain works and how the engine reads clean synthetic text; it does not measure photographs of worn or glossy documents, a hologram across the zone, or a TD1 or TD2 card |
| 1.14 | Guidance for the zone before the shutter, and the check on photographs | Each passport shot is looked at for the zone's shape (`ZoneCheck`: two long unbroken lines of marks, one under the other); when it is not there - cut off, or broken by a reflection - the viewfinder says so in place of the prompt and the shot is kept. It looks after the shutter, not on the live preview, and was tested on drawn pages only: a photograph's blur, curvature or a dense paragraph above the zone is not measured |
| 1.14 | Launcher shortcuts and widget entries for the two new modes | The static shortcuts stay at four per the platform limit, and the widget offers four modes; the new modes are reached from the camera's mode strip and by `app.openscanner.extra.MODE` |
| 1.15-01 | Live text on a phone: its rate, its cost, and lines that hold still | Text grab now reads the viewfinder itself: the analysis stream runs at its high-detail size, a frame is read every 1.5 s (never two at once, off the guidance lane), and each line is outlined on the preview where it is, to tap and copy or share; the shutter still reads a full still. Lines are re-read whole each time rather than detected often and recognised once stable, so outlines jump with the hand, and how hot and slow this is on a Lite phone is not measured |
| 1.15-01 | "Copy or share in 2 seconds" measured on a phone | On the emulator a 2400 x 1600 still with three lines was read in 4.3 s, including the first load of the models. The figure on a phone is not known |
| 1.15-02 | bergamot-translator from source through JNI, and the translation models | Not built. The source (browsermt/bergamot-translator with marian-dev, sentencepiece, ssplit-cpp and ruy) was cloned and inspected; the build is a large port (its WASM-compatible sources assume Emscripten, its models are packed for intgemm) and was not started |
| 1.15-03 | `ModelPack(kind = OCR or TRANSLATION)` | Not done. Translation pairs would be the first non-OCR pack; with no engine there is nothing to install them for |
| 1.15-04 | Side-by-side translation of a saved document | Not done (needs 1.15-02) |
| 1.15-05 | AR overlay of translated lines over the camera | Not done (needs 1.15-02, and a live recogniser) |
| 1.16-01 | "Scene change, then stability" as its own policy in `GuidanceEngine` | The guidance engine already waits for the page to leave (`awaitingMoveAway`) after a capture; continuous mode keeps that and adds `ContinuousPolicy` and the duplicate guard beside it in the camera view model. The engine itself is unchanged |
| 1.16-01 | Duplicate skip tested on real stacks, and the thresholds (5 pages, 6 bits) | Chosen on synthetic frames. Whether 6 of 64 bits separates "the same page again" from "a similar page" (two pages of one form) on real paper is not measured; a form filled in differently may be called a duplicate |
| 1.16-02 | Blank-back threshold on real paper | Under 0.3% of the page at or near black, measured on the page the camera found. Tested on drawn pages; thin paper with show-through, or a back with a faint stamp, is not measured |
| 1.16-03 | The patch as another system prints it | PATCH-T is OpenScanner's own three-bar pattern. Sheets from a copier, a feeder or paperless-ngx are not read |
| 1.16-03 | Reading a separator in a photograph taken on a desk, tilted, in poor light | Read from the page the camera found, at 1600 px. Tested on the drawn sheet and on a JPEG at quality 40; not on photographs, and not by holding a printed sheet up to the camera |
| 1.16-04 | Splitting from the review screen, and an undo of the camera's own split | The document screen's details sheet cuts a saved document at its separator sheets (`DocumentSeparatorSplitter`, the camera's own reading): the document keeps the first part, the later parts become documents of their own, and one Undo puts the parts and the separator pages back (`SeparatorCutter`). The split the camera makes when a session finishes still has no undo, and neither was driven on the emulator with a printed separator |
| 1.16 | A screenshot baseline for the new chips and rows | The camera and Settings baselines were re-recorded for the new chips and the Scanning card's four new rows; they follow the existing chip and switch-row styles, with no artboard of their own |
| 1.16 | "Scan for result" with a stack, on a device | A scan requested by another app takes a stack like any other (continuous, two sides) and comes back as **one** document: it is not cut at separator sheets, which stay in it as pages, and the Several chip is not offered (`CameraRoute.oneDocument`). Checked by the camera view model; not driven from a calling app on the emulator |
| 1.17-03 | A learned dewarper (the spike: an openly licensed model on ONNX Runtime and its grid through `remap`) | Not done. `DewarpOp` is the classical fallback: two parabolas for the first and last full-width line of text. It does not handle a page curled at a corner, perspective, text that is not in lines (a figure, a table), or a bow that is not a parabola. A learned model (UVDoc was the candidate) was not evaluated |
| 1.17-03 | Curve handles drawn on the page | Manual curves are set with three sliders under "Straighten lines" (top bow, bottom bow, deepest point), each rendering when let go; no handles are drawn over the picture |
| 1.17-03 | Baseline straightness on photographs | Measured on drawn pages (host) and on a page drawn in the system font and bowed in software (emulator). Real photographs of a book, with shadow at the gutter and uneven lines, are not measured |
| 1.17-04 | Finger removal on real skin | Tested with a skin-coloured oval. Real thumbs vary with light and skin, and a thumb over text takes the text; skin tones outside the YCbCr box are not found; dark skin or strong colour casts are not measured |
| 1.17-04 | Inpainting by a model | The fill is push-pull interpolation (smooth paper); it never invents text, and does not restore text under a finger |
| 1.17-02 | The 100-page book eval on a real book, and a hands-free session on a real one | The 100-page run is a scripted sequence of frames (a burst, a settling page) through the real view model; no book was photographed. The device sign-off "hands-free session on a real book" is not made |
| 1.17 | Operations from the document screen | Both operations can be switched in review for any page, and Apply to all now carries every clean-up operation to the other pages (each keeps its own eraser strokes); the document screen itself offers none |
| 1.17 | Render cost of an operation | Dewarp took 1.2 s on the emulator at 1100 x 1500; at 2480 px wide (the warp's output size) it will be several times that, and on a phone it is unmeasured. The preview render does not do less |
| 1.18-01 | A multi-instance learned detector | Not done. The learned detector still finds one page; several pages come from the classic detector (outlines of lighter regions on a darker table), which needs the pages to be separate and to contrast with the surface. Pages that touch or overlap are found as one |
| 1.18-01 | The several-documents eval on photographs | Four drawn rectangles on a drawn table are found and located. A photograph of four receipts is not measured |
| 1.18-02 | Registration by ORB features and a vertical-constrained homography | Replaced by a translation search (row offset and sideways drift) by direct comparison. It does not correct perspective, scale or rotation between pieces: a frame taken at a different angle or distance from its neighbour is refused ("do not overlap enough") and not warped into place |
| 1.18-02 | Duplicated lines found from the text alone | The overlap is found from the pixels, and when they fit at several places (a roll of look-alike lines) the pieces' recognised text names the place: the lines at the top of the lower piece that repeat, in order, the bottom of the upper one (`TextOverlap`), and the join is made there if the pixels match too. Pieces not yet read get no hint, and the text never joins pieces on its own: a strip whose pixels differ (a printed time that changed between frames) is still refused |
| 1.18-02 | The Long mode's guide measured against real rolls | A Long mode takes overlapping pieces top to bottom: the bottom fifth of the last piece is drawn faint across the top of the viewfinder to line the next one up with, the prompts say the same, and Done joins the pieces (`LongCaptureMode`, `CaptureContext.stitch`), keeping them as pages and saying so when they do not line up. The faint strip is the cropped piece over the uncropped viewfinder, so its scale is only near the picture's; how close a person gets on a real roll is not measured |
| 1.18-02 | Speed and memory of a stitch | Four 900 x 800 pieces took 6.9 s on the emulator, including decoding and encoding; a phone is unmeasured. Four 12-megapixel pieces hold hundreds of megabytes of pixels at once; an out-of-memory is reported as "too big" and nothing is changed, but there is no tiling |
| 1.18-03 | A search index entry for the moved pages in the destination's title | A moved page's search row takes the destination's title when it moves; renaming either document afterwards updates its rows as it always did |
| 1.18 | An approved artboard for moving pages | The camera baselines were re-recorded for the Several chip, and the selection bar and the picker of where pages go have baselines of their own; they follow the existing chip and list-row styles, with no artboard drawn for them |
| 1.19-01 | Faded receipt CER improvement | Measured only on drawn pages (paper to white, ink darker). The eval wants real faded receipts and a before/after recogniser error rate; none were available, so the improvement is **not measured** |
| 1.19-01 | `ColorDropoutOp` on photographs | Tuned and tested on drawn forms in pure hues. Printed forms photographed under warm light, pale pastel inks, and two inks of near hues are not tested; "auto" picks the strongest hue and can pick the wrong one |
| 1.19-01 | `GridRemovalOp` on photographs | Drawn grids only. A grid that is skewed, curved by a book's bend, or lighter than the writing is not tested; rules thicker than the setting (5 px per 1000 px of the smaller side) are kept as if they were writing |
| 1.19-02 | A shape selection, and a wand on a phone | A finger brush (three sizes) and a magic wand: a tap selects the mark under it and everything of its colour joined to it (`MagicWand`, read about 600 px across) and covers it with strokes a band of rows high, so it spills a little past the mark's edge; a tap on the paper itself is refused. Undo takes back a whole rub or tap. No rectangle or lasso selection. Strokes are applied at the end by a vector brush fill, which is a push-pull fill of the surrounding pixels: it is fine for marks on paper, not a learned inpainter, so a mark over a picture is smeared, not reconstructed |
| 1.19-02 | The eraser's touch feel and the brush on a phone | The gesture and the mapping to the picture are tested on the host (frame fitting) and the strokes through the real pipeline on the emulator; no finger on a phone has used it |
| 1.19-02 | The eraser's strokes after the page is re-cropped | The eraser runs after the crop, turn and filter, on the picture the person saw. A quarter turn now turns the strokes with the page (`BrushPaths.turned`); changing the crop, the straightening or the paper size afterwards makes the same strokes land on a different picture, and **Undo erasing** is the way back |
| 1.19-02 | An approved artboard for the eraser screen | It follows the review screen's frame and the crop toolbar (chips, primary button), and now has baselines of its own (a stroke rubbed across the page, the brush and wand chips); no artboard was drawn for it |
| 1.19-03 | `CreaseRemovalOp`, `HandwritingRemovalOp`, `SuperResolutionOp`, `MoireRemovalOp` | **Not started and not exposed.** Each needs its own model spike, license check and eval (crease MOS >= 4, handwriting removed with print intact); none was run, so by the plan's own rule they are not shipped. FR-EDT-020 and FR-EDT-013 stay **at risk** |
| 1.19-04 | Learned enhancement (the 1.6-12 deferral) | Not done; the shadow and illumination work remains the classical filters |
| 1.20-01 | Glare removal on real glossy prints | Measured only on drawn shots (a coloured print with white soft-edged hotspots, then through the real pipeline and JPEG codec on the emulator): glare went from 3.7% to 0.0003% of the picture. Real prints under real lamps (a reflection that is not pure white, glare in the same place in every shot, a matte print with a bright highlight) are not measured, so the plan's "reduced >= 80%" is shown on the synthetic set only |
| 1.20-01 | Registration of shots taken from different angles | A translation only, found on a small copy and refined at full size. Tilting a print between shots also turns and rescales it, which is not corrected: shots whose picture differs by more than a slide are refused ("do not look like one picture") or, when the slide is right but the picture has turned a little, blur where the glare is replaced. The plan's feature-based registration was not built |
| 1.20-01 | Speed and size of a fusion | Three 1200 x 800 shots took 5.4 s on the emulator including decoding and encoding. Shots larger than 6 megapixels are combined at 6 megapixels (the result is smaller than a 12-megapixel capture); a phone is unmeasured |
| 1.20-01 | A guided shot-by-shot capture screen | The camera prompts the shots in words only; there is no overlay that shows how far the glare has moved or which part is still glare in every shot. When the session finishes it says how it went: the share of the glare that is gone, that some is left in every shot (under 60% gone, with what to do), or that the shots did not line up and were kept |
| 1.20-02 | An openly licensed face detector for the guide and the auto-crop | **Not shipped.** The person frames the head under the guide of the preset (the oval, the crown and chin lines, the eye line) with drag, pinch or buttons; nothing measures the head in the picture, so nothing says "head too small", and there is no auto-crop. A detector (YuNet, MIT) and a portrait segmentation model were looked at and fetched, but the session's permission policy refused running third-party model files, so no weight was added to the repository |
| 1.20-02 | A segmentation model for background replacement | **Not shipped.** A classical replacement: the wall is the part of the picture reachable from the top and side margins without crossing an edge or drifting far from the wall's colour, and it must be plain. It refuses a busy wall and a picture where the person fills the frame (and says so), cannot separate a white shirt from a white wall, and loses fine hair against the wall to a soft edge. Measured on drawn portraits only (face area changed < 1%) |
| 1.20-02 | The presets against each office's published rules | The ten presets (US, UK, Schengen/EU, Canada, India, China, Australia, Japan and two generic) were written from public summaries of each rule - size, head share, background, kilobytes - and were **not checked against the issuing offices' current pages** this session. Rules change and differ by application type (the US online upload, the UK digital photograph and the paper one). They must be verified before release; the screen says to check the finished photograph against the rules |
| 1.20-02 | A layout the person edits | The sheet comes in 4 x 6 in, 5 x 7 in, A4 and Letter, and Print the sheet sends it to the system print dialog as a PDF of its true size (`SheetPrint`). The layout is still the roomiest margin that fits the most copies |
| 1.20-02 | A minimum file size | A preset's minimum kilobytes is reported ("smaller than the form asks for") and not met by padding the file |
| 1.20-02 | Where the maker is reached from, and the guide on the viewfinder | From the document screen with one page selected, and from the camera's ID photo mode, which keeps the whole picture as it is, finishes on the shutter and opens the maker on it (`IdPhotoCaptureMode`). The guide is drawn in the maker, not over the viewfinder; the camera is the back one (no switch to the front camera for a self-portrait), and the mode has no launcher shortcut or widget entry |
| 1.20 | Screenshot baselines of the picture inside the framing window, and an approved artboard | The baselines draw the frame with the preset's colour and the guide (a screenshot has no file to decode), and the result step with missing thumbnails. The screen has no artboard of its own: it follows the share sheet and the review screen. The framing gestures are checked by the view model and `IdPhotoGeometry`, not by a drag in a screenshot |
| 1.21-01 | The grade on photographs | Measured on the rendered fixture pages degraded by blur, noise and faint ink (Spearman -0.90 over 39 reads, `PageQualityEvalTest`). A photograph with motion blur, perspective, shadow and a crease is not measured; the weights and the bands were set on these pages, and the recogniser is far more tolerant than the sharpness measure (it reads perfectly through blur that the grade already calls B), so a soft but correct page is graded down on purpose, as an early warning |
| 1.21-01 | A grade in the library | Shown in review ("Retake suggested", with the grade) and as a badge on the page's thumbnail in the document screen; the library's cards do not show it. The grade is not stored: it is worked out from the recorded text each time, so a page read before this version has none until the backfill reads it again |
| 1.21-02 | Beam alternatives measured on real misreads | The alternatives now come first from a CTC prefix beam search over the word's own steps (`CtcBeam`, width 8, the 5 likeliest classes per step kept from the decode), then the single-character swaps fill up; a word wrong in two places can now be offered its fix. How often the right word is among the three on real photographs is not measured |
| 1.21-02 | Proofreading's outlines in a screenshot, and a device test | The word sheet has a baseline (a word read at 62% with three other readings); the outlines over the page have none, since they need a page picture the screenshot cannot decode, and are checked by the view model on the host. A real recogniser's alternatives and region read are checked on the host with the real models (`PageQualityEvalTest`), not on the emulator |
| 1.21-03 | "Starts on engine upgrade" detected by comparing versions | It is asked for at every app start (the question is one query) rather than by remembering the last engine version; the effect is the same, the cost is one query at launch. A pack install and a change of languages ask for it too |
| 1.21-03 | Idle-time reading, and a pause in the shade | The catching-up now waits for the phone to be charging by default (Recognition settings, "Only while charging"; off, it runs whenever the battery is not low). It is not held to idle time, and it runs without a notification, so there is nothing to pause there; the Recognition switch stops it |
| 1.22-01 | A learned table-structure model | The grid is found classically: drawn rules where there are rules, otherwise row clustering and the column gaps. No openly licensed table model could be run here (running a downloaded model was refused, see 1.20), so none ships. Measured on four rendered tables only (cell F1 0.953); a photographed, curved or borderless-and-ragged table is not measured |
| 1.22-01 | Merged cells in an unruled table | A ruled table finds them from the missing rule between cells (`Spans`), keeps them through a cell edit, draws them tinted, and writes them as XLSX merged ranges; an inferred table has nothing that marks a span, and an inserted or deleted row or column splits a span back into cells |
| 1.22-01 | Several tables on a page, side by side | A page now gives every table on it (`TableStructure.recognizeAll`): drawn grids that share no rule are separate tables, and unruled rows are cut into blocks at a gap taller than three row pitches; the table screen picks between them and an edit to one keeps the others. Two unruled tables **side by side** are read as one, and a table whose header stands far above its body is read as two. A wrapped cell is joined back to its row only when its first column is empty (`joinWrapped`) |
| 1.22-02 | The Table capture mode driven through the camera | `TableDeviceTest` runs drawn tables through the app's own pipeline, recogniser and XLSX writer on the emulator (one table, and two on one page read as two); nothing photographs a table through the camera screen, whose virtual scene has none |
| 1.22-03 | A LibreOffice job in CI | `LibreOfficeInteropTest` opens and converts the XLSX when `soffice` is on the machine and passed locally; there is no CI workflow that installs it, so the plan's "in CI" is not met |
| 1.22-03 | A CSV of several tables | Written as a folder with one CSV per table; it is not a single file |
| 1.23-01 | Tink for AEAD secrets | Not added: nothing in this phase keeps an AEAD secret, and a dependency with nothing using it is a cost with no reason. It arrives with the first thing that needs it |
| 1.23-01 | A key in secure hardware, shown on a real phone | The key asks for StrongBox and falls back to the trusted environment; on the emulator it is the software keymaster (`isHardwareBacked` reports false, and the device test prints it rather than asserting it). Non-exportability is asserted on the emulator; hardware backing is not verified on any device |
| 1.23-01 | The attestation's security-level field and revocation list | The chain is now checked link by link against Google's two published hardware attestation roots, which ship with the app (`AttestationCheck`), and the Verify screen says whether the key is vouched for by Google, not shown to be in hardware, or has no or a broken chain. The extension's own security-level field is not read and Google's revocation list (online) is not checked |
| 1.23-02 | Location on a device | The location code is written for a fresh system fix or one waited for up to four seconds, and a document with none says so in its record. Nothing here moved a phone or set a mock location, so no location was read in any test; only the permission set and the single place that reads it are held by a test |
| 1.23-02 | Taking evidence pages on a device | The mode's behaviour is checked on the host (the mode, the camera view model) and a document is run through the pipeline on the emulator; nobody took evidence pages through the camera screen, and the location card has no screenshot (it appears over the viewfinder) |
| 1.23-02 | The stamp's language | The stamp's font now draws digits, every capital and `- : . , + / ( )`, and the stamp gives the phone's own time and offset beside UTC (`11:41 +02:00`). It writes no lower case or non-Latin letters, and its words are not translated |
| 1.23-02 | The seal's moment | A document is sealed when the pipeline has processed it after the scan is finished, not at the instant of the last shot; a page's capture time is the original file's last-modified time. A document whose pages are edited before processing finishes is sealed over the originals, which are never edited |
| 1.23-04 | The counter-signature on a real phone, and biometric-only approval | Built: the Verify screen counter-signs with a Keystore key that signs only within 30 s of confirming the screen lock (`AndroidCounterSigner`), writes `countersign.sig` and `.pub`, and the verifier checks them. Not driven on a device with a screen lock; the confirmation uses the system lock screen (device credential), and a strong biometric counts where the phone offers it there |
| 1.24-02 | The Lite tier under 300 MB (NFR-MEM-001) | Measured on the 2.5 GB emulator with `LiteTierDeviceTest` (100 pages processed, read and exported to one PDF): the timeline sat at 275 to 292 MB while pages were worked, but the peak was 415 MB while the pipeline ran and 421 MB during the export (it was 474 MB before pages were worked one at a time and the export streamed). The 300 MB budget is not met; the test holds the peak under 470 MB so the gain is kept. Most of the rest is native heap held by ONNX Runtime and MuPDF. **Run again 2026-11-29 on the 1.0.1 code (OpenScanner_Lite AVD, 2.5 GB): it failed, and was fixed the same day.** The timeline sat at about 460 MB while pages were worked and peaked at 681 MB while the text detector ran. Two causes, both from review rounds 3 and 4: (1) the page models added then (the shadow model, page mask v2, the orientation model) run on a fixed shape, so they kept ONNX Runtime's memory arena even on Lite, and an arena holds a run's most for as long as the session is open: 137, 38 and 23 MB, measured by closing each session after the batch (the OCR models held 17 MB between them); (2) the Lite detector's picture went from 1280 to 1600 (A3-009), and one run of it held about 170 MB of native memory. Now no model keeps an arena on Lite (`OrtRuntime`), and the Lite detector runs a page in three overlapping bands of under 0.95 MP (`TierPolicy.textDetectionRunPixels`, `DbDetector.bands`), with each band's planes made straight into a direct buffer; on the rendered fixtures the bands read every page exactly as the whole does. **After the fix, 100 pages: the lane passes.** The timeline sits at about 345 MB while pages are read (the process starts at 240), the peak is 453 MB, the batch does not climb, and 341 MB is left after it (300 MB once the sessions are let go). The test's check that every page has text had never worked (`textOf` is never null, so it counted every page) and it stopped waiting before the pages were read; it now waits for every page's text and counts only pages that have some. **The export, fixed 2026-11-29 as well.** Saving the 100 pages as one PDF peaked at 588 MB (633 in a second run; 352 for 20 pages, so it grew with the document). The export alone was not the cause: after a two-minute pause it peaked at 367 MB, its starting level. What ran beside it were the stages after reading (the suggestions' tokenizer, the reference numbers, the other text finders), and they scanned the document's text with Kotlin's `Regex.findAll`, which makes a new matcher for every match; on Android each matcher copies the whole input into native memory until the collector runs, so a 100-page document cost a copy of its text per word found. All 61 `findAll` calls and the 11 `replace(input) { }` calls now use `findAllIn` and `replaceEach` (`core:model` `RegexScan.kt`, one matcher per scan, tested against `findAll`), and the architecture test refuses the old calls. With that, 100 pages and no pause: reading peaks at 441 MB, the export at 367 MB, 334 MB is left after the batch, and the lane now asserts the export's peak against the same 470 MB ceiling. Re-encoding instead of redrawing each page for the export (A4c-012) was tried and measured first; it changed nothing and was taken out |
| 1.25-01 | A design artboard for the first-run screens | None exists and none was made (the plan forbids new artboards); the screens use the design system's tokens and buttons and were compared with the camera permission explainer, the closest approved screen. The owner has not signed off their look |
| 1.25-01 | Going back from the first screen | Back leaves the app, because the first screen is the only entry on the stack; Skip is the way past |
| 1.25-02 | What the log records | A start, each worker run, each export, each pipeline result, each OCR failure, and now each captured page (its size), each import (counts) and each network request (purpose, outcome, host). Nothing about a page's content is written |
| 1.25-03 | Readable stack traces from a release build | A release build is shrunk and its frames are renamed; the report carries the obfuscated names. Each release build now archives its R8 mapping under `release-mappings/<variant>/<versionCode>/` (`archive…Mapping`, ignored by git), which reads them back; publishing it with a release is the release checklist's step |
| 1.25-03 | The crash prompt on a launch that came with something to do | It is offered on the next plain launch only; a share, a shortcut or the tile that opens the app first leaves it for the launch after. The Diagnostics screen shows a "A crash report is saved" row until the report is deleted |
| 1.25-04 | The review card's link | It opens the page of the store the app was installed from, and the app is not listed anywhere yet (the source is private), so until it is the link goes to a page that does not exist. "Five successful exports" is counted as five times the share sheet or print dialog was opened or a folder was saved: the app cannot know whether the other app finished. The card has a baseline of its own and has not been looked at over the library |
| 1.26-01 | A reproducible, from-source `foss` build | `tools/release/Dockerfile`, `docs/release/reproducible-build.md` and the draft `metadata/app.openscanner.yml` are written and have **never been run** (no container runtime on this machine). ONNX Runtime comes from Maven as a prebuilt `.so`; F-Droid builds from source, so the recipe would be rejected until a from-source ORT build for the three ABIs exists (spike S16). Whether `baseline.prof` and R8 output are byte-identical across machines is unknown |
| 1.26-02 | Dependency verification refreshed, native notices | No dependency changed in this milestone's last phases, so `verification-metadata.xml` was not regenerated. The Licences screen names ONNX Runtime (Maven), MuPDF, zxing-cpp, libjpeg-turbo and Mona Sans; OpenCV is not shipped and bergamot (translation) is not built, so neither has an entry |
| 1.26-03 | Play base module under 30 MB, and a size report in CI | The play AAB was not built for this measurement; the foss per-ABI APKs were (38.8, 37.4 and 40.9 MB). The size comes from compressing native libraries in the APK, which makes the installed app larger (ONNX Runtime is unpacked: +31 MB on disk). There is no CI job: the numbers are in the M1 plan |
| 1.26-04 | A generated profile, a macrobenchmark and the frame budgets | The release APK now carries a startup profile (`app/src/main/baseline-prof.txt`: the app's own startup packages by wildcard, 8,947 entries once expanded, rewritten by R8, compiled to `assets/dexopt/baseline.prof`) beside the libraries' own. It is written by hand: the baseline-profile plugin and any `com.android.test` module that targets `:app` must fetch metadata from Google Maven, which this machine's JDK cannot reach (its TLS to dl.google.com times out while Maven Central works), so no profile was generated by walking the app and no macrobenchmark or glass-cost figure exists. The first-start time with the profile is not measured |
| 1.26-05 | The accessibility audit | No TalkBack pass was made (it needs a person). Since 2026-11-29 every screenshot is also checked by Google's Accessibility Test Framework (`core/testing` `ScreenAccessibility`, run from `OsScreenshotRule.capture`): touch targets, names TalkBack can read, and text contrast measured from the drawn frame on the frosted glass tier (the blurring tiers cannot be drawn on API 26, where the screenshots are). A fault fails the test unless it is listed in `core/testing/src/main/resources/accessibility-baseline.txt`, which holds the 51 known faults of that day, grouped by cause. The first run found that Compose drops the name of a field or a button that merges children: every `OsTextField` and direct `BasicTextField` read only "Edit box", the annotation colour swatches and the live text outlines read only "Button" (fixed with `NamedFieldDecoration` and names on the drawn child), unchosen camera modes at 3.9 to 4.4 to 1 contrast (now about 5), and the text-grab rows at 46 dp. `OPENSCANNER_A11Y=report` writes every finding to `build/reports/accessibility/` instead of failing. The 200 % font screenshots exist for every screen with a baseline |
| 1.26-06 | Translations | `locales_config.xml` lists English only. No Weblate project exists and no other language has strings; Arabic is checked only by the right-to-left screenshot variants, not by an Arabic reader |
| 1.26-07 | An Exodus scan | The merged **foss release** manifest declares `INTERNET`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS` (the pack download's notice), `ACCESS_NETWORK_STATE`, `WAKE_LOCK`, `RECEIVE_BOOT_COMPLETED` and `FOREGROUND_SERVICE` besides the camera and location permissions: the app's own manifest holds INTERNET (for the language-pack download, as documented), and the rest are merged in from WorkManager. `MergedPermissionsTest` now holds that exact list against the merged manifest, `ZeroEgressTest` checks that no source writes into MediaStore, and the comments that said the foss flavour has no INTERNET permission are corrected. No Exodus scan was run |
| 1.26-08 | A 300-page document end to end, every worker run twice, storage full | 100 pages were read and exported on the Lite lane (a 163 MB PDF peaked at 569 MB); 300 pages were not run, and a PDF export of more than about 130 such pages is expected to run a Lite phone out of memory. Workers' idempotence and a full disk are covered only where earlier phases tested them |
| 1.26-09 | The weekly vulnerability scan | `tools/release/osv.md` says how; no CI job runs it. Renovate now proposes updates to the git submodules |
| 1.26-10 | A signed release and Play internal testing | The owner's signing key does not exist and was not made. `B:OpenScanner-release-test` (outside the repository) holds APKs signed with a throwaway test key, for trying the build; they cannot update, or be updated by, a release |
| 1.26-11 | Everything on the publishing checklist | Written, not started: the repository is private, no store listing exists, no key exists |

### The page detector on real photographs (v3 shipped 2026-10-15)

`page_corners_v3` (run v2c) replaced v2: trained on every photograph (SmartDoc, Mendeley, CORD, 31 Roboflow Universe
projects with bounding-box labels removed, Open Images general and desk-scene negatives; all CC BY / MIT / PD and
credited) with clutter laid over the pages. It outlines 59.4 % of the DocCornerDataset test photos at IoU >= 0.90 (v2:
57.0 %, v1: 32.8 %), reports a page on 7.1 % of photos with none (v2: 6.6 %), and on SmartDoc's cluttered desk now
finds the page every time (v2: 3.8 %) at median IoU 0.82. Still open: ID cards (43.7 %), the occasional wild outline
in clutter, and the 95 % acceptance figure. Next levers: the eight Roboflow projects not yet downloaded (Chrome blocked
the downloads), occluders in `synth.py`, and the owner's own photos. See docs/models.md.

#### Before (measured 2026-10-12)

`page_corners_v1` was trained only on generated images. Measured on 6,652 real test images
(`mapo80/DocCornerDataset`, evaluation only): all four corners within 2% of the long edge on 17.5% (synthetic:
77.9%), IoU ≥ 0.90 on 33.6% overall and 44% of ordinary page photos, 96% on SmartDoc photos (n = 75), and a
page reported on 89% of photos that contain none — the plausibility gate passes 94% of them. Cheap fixes were
tried and do not move it: training-style resampling, letterboxing, contrast stretch, flip averaging, and an
edge-support gate on the predicted quad (10–17% of false pages removed at 3–5% loss of good ones).

What it needs: real photographs **and negatives** in training (1.3-13), or a presence model trained with
negatives; a 256 px input is the next cheapest lever for corner accuracy. Until then auto-capture can fire on a
scene with no page in it. The owner chose to keep the model for now (2026-10-12).


## 9. Milestone 7: Connected (2026-10-19)

What M7 left out, and where each piece goes. The decisions behind them are in
[M7-connected.md](https://github.com/sayantanroy47/OpenScanner/blob/v1.0.2/docs/implementation/M7-connected.md); each phase note under `implementation/phases/7.*` has the detail.

| Item | Why | Closed in |
|---|---|---|
| Phase 7.2 Self-hosted: WebDAV/Nextcloud, SFTP/FTP(S), SMB, S3, Paperless-ngx, webhooks (FR-SND-010, 011, 012) | Deferred by the owner on 2026-10-19 | 7.2, when the owner schedules it |
| Managed configuration's preset servers and credentials, and KeyChain client certificates from MDM (FR-INT-004, 005) | Only self-hosted servers use them | 7.2 |
| OneDrive, SharePoint, OneNote, Dropbox, Box, Google Drive, Docs and Sheets are not offered in any build | Each needs an OAuth client registered by the publisher (`openscanner.microsoftClientId`, `dropboxAppKey`, `boxClientId` + `boxClientSecret`, `driveClientId`). Built and tested against loopback fakes; hidden until the ids are supplied (owner's rule of 2026-10-18) | Owner input; then a device check against each real service |
| Box's client secret would ship inside the APK | Box's token endpoint requires it, and anyone who unpacks the APK can read it | Owner decision before Box is offered |
| Evernote (FR-SND-014) | Needs an OAuth 1.0a consumer key that Evernote issues only on request | 15.1 |
| AppFunctions (FR-INT-006) | The Jetpack library is alpha and API 36 only. App Actions and AppSearch are built | 13.2 |
| Notion: text beyond about 200,000 characters is cut | `EgressHttp` cannot send `PATCH`, so blocks cannot be appended after the page is created | When `EgressHttp` gains `PATCH` |
| A lost reply can leave a second copy: Slack, OneNote (title check only), and KEEP_BOTH renames on Microsoft and Dropbox | These services expose no content hash the app can search for | 15.1 |
| Disconnecting Dropbox or Microsoft does not revoke the grant | Neither offers revocation to a public client without a kept access token | The person removes the app in their account |
| Scheduled backups to a destination profile; settings in a backup | A profile is resolved by the upload queue, which is per document; settings hold device-bound grants | 15.1 |
| Wi-Fi transfer uses HTTPS with a self-signed certificate made for each session, not one a browser trusts | A certificate a browser trusts cannot be made for a LAN address, so the browser warns once and the phone shows the certificate's fingerprint to compare (A10-101); the screen also offers Quick Share | 15.2 (local API) |
| A change to the managed configuration takes effect on the next start (Settings section, Wi-Fi transfer tool) | The policy is read live, but those surfaces are built once | 15.x |
| `PkceChallenge` and `UrlCodec` are copied into five destination modules | A destination may not depend on another destination | Move to `core:security` in the next destinations phase |
| A PDF document (an imported or migrated PDF, or a PDF tool's result) is shared and sent as its own PDF only; ZIP, TXT and image formats are refused | It has no page rows to render; another format needs its pages drawn through the rasterizer first. Found on the emulator, 2026-10-19 | 15.1 |
