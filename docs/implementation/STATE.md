# M1 implementation: working state

> Companion to [M1-scanning.md](implementation/M1-scanning.md). That file is the plan; this one is where the
> work actually stands, what is verified, and what is next. It is kept current as phases land.

| | |
|---|---|
| **Started** | 2026-10-07 |
| **Current phase** | **1.1, 1.2 complete. 1.3-1.14 built and committed, 1.15 partly (text grab only), 1.16, 1.17, 1.18, 1.19 (classic operations and the eraser; the learned ones are not built) 1.20 (glare removal and the ID photo maker, without the learned detector and segmenter) and 1.21 (page grade, proofreading, background re-reading) built** (see the per-phase status under each phase in [M1-scanning.md](M1-scanning.md); unmet items are listed there and in DEFERRALS). Next: 1.22 Tables (1.15-02..05, translation, is open) |
| **Last verified** | `./gradlew verifyAll` → BUILD SUCCESSFUL, **186 gates**; `check` green; `[checkModuleGraph] 62 projects, 268 dependency edges, no violation`; `[checkFossClasspath] 503 components, none proprietary`; **324 screenshot comparisons**, 0 failures; `./gradlew designFidelity` → 7 artboards, 324 baselines indexed |
| **Owned decisions** | Full Metro migration (D2, owner's choice) · whole of M1 in scope (owner's choice) |
| **Waiting on** | Two *Done when* criteria that are not engineering gates. 1.2's asks for the **owner's sign-off on the fidelity report** — open `build/design-fidelity/index.html`. 1.1's asks for **a fresh clone with only JDK 24 installed**, which has never been run: everything below is verified on one machine |

Each verified step is committed, so `git log` is the record of what actually passed.

---

## 0. Recovery pass (2026-10-12/13): what using the app found

M1 was marked complete, but on a phone the app crashed, ignored the Quiet glass design, and much of the
scan flow did nothing. The gates above were green throughout: they test parts, and nothing drove the app.
This pass drove the real APK on the emulator (`OpenScanner_API36`, camera set to `virtualscene` with a
document on the wall poster) and fixed what it found. Branch `fix/m1-recovery`.

**Broken, now fixed and seen working on the emulator**

| Found | Cause | Fix |
|---|---|---|
| Crash when the app went to the background on onboarding (and five other screens) | Six `NavKey`s missing from `AppRouteSerializers` | Registered |
| No page outline, no auto-capture, every shot a full-frame crop | `CameraEntries.detectors` was `DetectorRegistry? = null`; Metro passed the default | Required parameter |
| Dock over every screen, hiding Review's tools and the document's Share | Shown unless the route was the camera | Library and Settings only |
| Back bounced into Review; camera stayed bound under Review; Back from a document pushed another Library | `goTo` used for hand-overs and for Back | `AppNavigator.replaceTop`, `back()` |
| Scans never rendered, read or indexed; search found nothing, not even titles | Camera finished through `CapturePersistence`, which cannot reach the pipeline | Camera requests processing; blank pages indexed by title |
| Settings rows drawn on top of each other | `OsSettingsSectionFrame` content in a `Box` | `Column` |
| Granting the camera in system settings did nothing until the screen was rebuilt | Permission read once | Re-read on resume |
| "Unfinished scan · 0 pages" after opening and closing the camera | Any draft offered | Drafts with pages only |
| Barcode mode said "Hold still" | Page guidance shown in a mode that reads codes | Mode prompt |

**The design.** The root causes were in the design system, not the screens: the variable font declared
one weight (titles hairline, bold synthetic), glass lost its tint alpha (solid slabs), Material defaults
everywhere (filled icons, saffron on every control, text-only dock). Type, glass, components, icons
(`OsIcons`, generated from the prototype's own paths), dock and orb were rebuilt to the board's values,
then Library, Camera, Review, Document, Share, Search and Settings to their artboards, and the screens the
board does not draw were brought into the same language. Screenshot baselines were re-recorded.

**The page detector does not hold on real photographs** (measured, not fixed — the owner's call to keep it
for now). On 6,652 test images of `DocCornerDataset` (evaluation only, research licence): IoU ≥ 0.90 on
44% of ordinary page photos against 89% on the synthetic set; 96% on SmartDoc-style photos (n = 75); and a
confident page on **89% of photos with no page** (the emulator's living room produces one). An edge-support
gate on the predicted quad was measured and rejected: at 3–5% loss of good detections it removes only
10–17% of false ones. The fix needs real photographs and negatives in training (task 1.3-13) or a
presence model trained with negatives. See DEFERRALS §8.

**OCR is sound.** PP-OCRv5 read a 3264×2448 receipt photo at 0.92 mean confidence, € signs included; a
reference Python pipeline reproduced the app's output exactly on a weak (640 px) photo.

## 0b. Finishing M1's engineering (2026-10-13)

The owner asked for everything in M1 except training models and gathering data. What was still open as
engineering was built, each piece tested on the host and, where it shows on screen, looked at on the
emulator. Each line is a commit on `fix/m1-recovery`; what stays open is in DEFERRALS with its reason.

| Item | What was built |
|---|---|
| 1.19-02 eraser | A magic wand (a tap selects a mark by its colour; undo takes back the whole tap); strokes turn with the page when it is rotated |
| 1.16 scan for result | A stack another app asked for comes back as one document, never cut at separators |
| 1.16-04 separators | Cutting a saved document at its separator sheets now has one Undo; the document stays as its first part |
| 1.20-02 ID photo | A camera mode: one whole picture, then the maker, over the picture's document |
| 1.22-01 tables | Every table on a page is read (separate grids, row blocks) and picked between on the table screen; a device test reads two |
| 1.7-04 book | A "pp. 34–35" counter of the next spread, first in the controls, with the start page typed on an opaque sheet |
| 1.20-01 glare | Finishing says how much glare went, or that the shots did not line up |
| 1.14 passport | A shot whose machine-readable zone is not in view is pointed out at once |
| 1.18-02 long pages | Where the pixels fit at several places the pieces' text names the join; a Long mode takes overlapping pieces with the last one's bottom shown faint, and joins them on Done |
| 1.15-01 live text | Text grab reads the viewfinder every 1.5 s and outlines the lines to tap |
| baselines | Text grab, live text, barcode result, book start, eraser, two tables, contact and passport sheets, word sheet, import, selection bar and move picker |

**Found while using it, and fixed.** A camera photo's turn is in its EXIF tag, and an untouched page's
render *is* its original: the pixel codec, the ID photo frame and the eraser wand read it lying on its
side (the codec now applies the turn; anything it wrote has no tag). A book spread's second half dropped
out of the camera's tray, because the reorder rebuilt the session from a stale copy. Leaving the ID photo
maker left the app. The rotate chip said "this page" over a selection. Text grab showed page guidance and
an auto-capture switch it has no use for.

**Measured.** The Lite lane with 300 pages: every page processed and read in 618 s on the 2.5 GB
emulator, timeline 280–310 MB, peak 424 MB (the 300 MB budget is not met; 1.24-02).

## 0c. M1–M6 driven on the emulator (2026-10-18)

The owner asked for everything from M1 to M6 to be verified. The merged `feature/m2-m6` APK was driven on the light AOSP
emulator (`OpenScanner_Dev`, `tools/emulator/start-dev.ps1 -Install`) in seven rounds, one milestone (or half of one) per
round, each by a tester agent with a checklist from this ROADMAP. Every defect a round reported was checked by hand before it
was fixed; several were the emulator's own (its synthetic camera scene, GPU stalls) or a tester's mistake, and are not listed.
The host unit tests went from about 550 failures to none outside the two modules below, in one serial pass at the end.

**Broken, now fixed** (each seen working again on the emulator, unless marked *host test only*)

| Found | Cause | Fix |
|---|---|---|
| Import sheet reopened on the last import; a discarded scan came back in the camera; Retake and Add pages from Review did nothing | `NavDisplay` had no ViewModel store per entry, so every screen's ViewModel lived as long as the activity | `rememberViewModelStoreNavEntryDecorator` in `OpenScannerNavHost`; the document's trash no longer cancellable when its screen closes |
| A rotate or filter never showed in any thumbnail | Thumbnails rewritten under one path, which Coil keeps showing | `thumb_<crc>.webp`, the old one removed; page tiles fit rather than crop, so a turned page looks turned |
| A turn tapped just before Save was lost; Back right after a filter dropped it | Commits wrote the screen's copy of the recipe; Back did not commit | `PageOperations` serialises recipe writes and commits a change onto the stored recipe (`updateRecipe`); Back commits |
| PDF viewer: top bar under the status bar (could not be tapped), bottom bar, Merge and every tool screen's last button under the navigation bar | The shell gives screens no insets and these never asked for them | `OsScreen` pads the navigation bar (opt-out for six screens that pad themselves); viewer, History, PDF structure, snackbar, lock screen, landscape side bar |
| Annotate showed a black page | The wet-ink `SurfaceView` sat behind the window (media overlay) | On top and translucent; its multi-buffered layer cleared |
| Annotate and Go to were off the right edge; signatures could not be made | The viewer's bottom row overflowed at 360 dp; the signature sheets were drawn under the viewer's controls | View modes scroll in their slot; the sheets sit above the controls; the signature bar's count on its own line |
| Fill and sign opened as the plain viewer | The tool asked for the mode before the document had opened, and the request was dropped | Held until the session starts |
| ZIP export never wrote a file | `fd.sync()` after the zip had closed the file | Synced inside |
| Sharing an expense report (CSV, XLSX) or a claim pack crashed the app | `FileStore.writeShared` returned the file's SHA-256, not its path | Returns the path |
| PDFs could not be found by name; "invoice" found nothing | PDF documents have no page rows, so nothing indexed them; a query of filter words only left no words | A title row per PDF (`pdf:<id>`, back-filled at start); a filter-only query that finds nothing is searched as words |
| Library order ignored Sort by name, size or pages | The list re-sorted by date for its headings | Headings follow the chosen date; other orders are one list |
| IDs and cards, People and Kits could not be reached | Reachable only from a Home tile that is pinned from inside the shelf | Three entries in the Tools hub |
| Page workbench: every Run failed | A blank watermark read as a form error | *Host test found*; Run, interleave, halves, stamps, N-up, booklet, rasterize seen writing |
| Drive upload could leave two copies | A buffered POST is resent by `HttpURLConnection` when the reply is lost | Bodies stream unless the call is `repeatable` (the token request) *(host test only)* |
| Smaller: lock screen Unlock below the fold; title clipped to "Librar" in a narrow pane; viewer sheets in the system face; "Edit first" dropped what was read; missing receipt values said "Does not add up"; EPUB said saved without saving; an empty ZIP from Extract images; no undo after deleting a document; edits dropped by Back in Edit content; the active-content banner could not be closed; "1 pages", "1 documents" and similar | — | Fixed |
| No proactive section on the insurance letter: no dates, chips, phone or e-mail (6.3) | The Details sheet did not scroll, so everything below the values read from the text (notes, storage, the proactive section, Merge, Delete) was cut off; and a phone number with a 7-digit subscriber part (`+49 30 1234567`) never matched | The sheet scrolls; a phone group may have up to 8 digits; a row of prices (`24.90 49.80`) is not a phone; an amount or a phone does not run across a line break. `InsuranceLetterTest` replays the letter's recorded OCR |
| Read a receipt missed the vendor and the total on receipt.jpg, and the date, total and VAT on invoice.jpg (6.2) | PP-OCR gives a printed row as separate pieces (`Subtotal` / `14.00`, `TOTAL` / `EUR` / amount), and the reader took each piece as a line; a shop name with no company word and no larger letters was never a vendor; `Invoice date: … Due date: …` on one line capped both dates as due dates | Pieces of one row are joined (`rowsOf`); the first plain name at the head of a receipt is its vendor; a date is judged by its own label; a price column before the amount gives the quantity and unit price. `RecordedReceiptsTest` replays both recorded pages, word boxes included. receipt.jpg's total runs off the paper (OCR reads `14`): it is read as printed and flagged "Does not add up"; a corrected fixture (`receipt-whole.jpg`) adds up |
| No duplicate warning after re-importing receipt.jpg (6.3) | No page fingerprint was ever kept: the stage decoded the WebP thumbnail with the JPEG-only codec, got nothing, and so `duplicatesOf` always found nothing, for scans and imports alike | `PagePixels` decodes the thumbnail with the platform decoder; documents with no fingerprint are read once at start (`ProactiveStage.backfill`); a trashed copy is not offered; a duplicate is not repeated under "See also". The warning shows in the re-imported document's Details |

**Not verified, or still open**

- *Not reached by a round:* Drive, email and auto-export (2.4); keyboard shortcuts (2.5); the form designer's placement and
  field detection (4.2); most review tools (4.3); expert compression, version restore and recipes (5.5); a rule running on an
  import (6.5); kits, notes and people beyond opening them (6.6); share-safe masking (6.7). Each has host tests.
- *Open:* 6.2's ≥ 90 % receipt target is still unmeasured on real receipts (the corpus and the two fixtures are written for
  the tests); "invoices over 100" needs the deferred classifier; review-inbox cards do not name their
  document; colour labels have no colour to draw (no palette tokens yet); the OCR PDF text layer has no spaces between words;
  the share sheet's formats sit in a short scrolling area on an 800 dp phone.
- *Host tests:* all pass except `engine:imaging:ml` and `engine:ocr:paddle`, whose test JVM exits at start on this machine
  (ONNX Runtime needs the patched JDK). Screenshot baselines were not re-recorded, so pixel changes are not checked.

## 0d. M7 Connected built and driven on the emulator (2026-10-19/20)

The owner asked for Milestone 7 to be built and then tested on the AOSP emulator. 7.2 Self-hosted was deferred by the owner.
Ten packages were built in the main checkout (decisions D1–D13 and the package table in [M7-connected.md](M7-connected.md),
one note per phase under `phases/7.*`). The APK was driven on `OpenScanner_Dev` in three tester rounds plus checks by hand, from
the checklists M7a (profiles, apps, migration, backup) and M7b (Wi-Fi transfer, automation, Files app, enterprise).
Nothing is committed yet.

**Seen working on the emulator**

| Phase | What was checked |
|---|---|
| 7.1 Profiles | Make, edit, validate; share chip; Sending list; "already sent"; a password profile writes an encrypted PDF; profiles offered as rule actions by name |
| 7.1 Cloud drives | OneDrive, SharePoint, OneNote, Dropbox, Box, Google Docs/Sheets hidden (no client ids in this build) |
| 7.3 Migration | Folder with CamScanner, Adobe Scan and Lens exports, and a Genius Scan ZIP: dates and titles from the names, a non-scan left out, filed in a folder |
| 7.3 Export | 39 document folders plus `library.json`, `library.csv`, `README.txt` |
| 7.3 Backup | Encrypted `.osbackup` saved; wrong passphrase refused; preview and warning; restore brought a deleted document back |
| 7.4 Notion, Slack | Token fields masked; a refused token is said on the Settings row |
| 7.4 Obsidian | Scan note with frontmatter, embed and recognised text; PDF document note with its attachment |
| 7.4 Wi-Fi transfer | Login page, PIN, list, PDF download; stops after 5 wrong PINs and says why; stops when the screen is left |
| 7.5 Automation | QUERY and EXPORT replies with the key (seen through the test DPC's echo receiver); none with a wrong key or with the switch off; SCAN opens Receipt mode |
| 7.5 Files app | OpenScanner root with folders and PDFs; a PDF opens |
| 7.6 Enterprise | Test DPC as device owner: "Managed by your organisation" lists four rules; only Folder and email offered; cloud rows gone; screenshots black; Wi-Fi transfer gone from Tools; a Folder profile still sends. Owner removed afterwards |
| 7.6 Offline | `fossOffline` APK has no `INTERNET` (merged-manifest gate and `aapt2 dump permissions`) |

**Broken, now fixed**

| Found | Cause | Fix |
|---|---|---|
| An imported or migrated PDF could not be shared or sent anywhere | A PDF document has no page rows: export failed with `export_no_pages`, the share sheet counted 0 pages and disabled every target, and the PDF viewer had no Share | Export sends the PDF document's own file; the sheet and the queue use the PDF's page count; "Share or send" leads the viewer's page tools (`ShareDocumentAction`) |
| Box: a dropped part made the whole upload fail at the commit | The part loop moved on after a lost part, leaving a hole | The same part is sent again |
| Box: a refused client id showed as a generic refusal | A streamed 401 has no readable body | A 401 from the token endpoint means the client |
| Migration: dates read from names with no time threw | A lookup of a group the pattern does not have throws | Absent group reads as no time |
| Migration: three apps' scans filed as "Adobe Scan import", titles "Adobe Scan scan …" | Ties went to the first app; the title added "scan" after a name ending in Scan | A tie is "Imported scans" with "Exported from several apps: …"; "Adobe Scan 2025-10-12" |
| Long press on a search result trashed the document at once | Comment promised an undo nobody gave | Asks first |
| Notion's first refusal said nothing; setup screens were dark text on a dark window | The check runs after the form closes; the activities used the system's dark theme with no paper | `connectProblem()` on the Settings row; setup screens on `PaperSurface` |
| PDF documents had blank tiles in the library and in search | Tool results are made without a cover; search looked for a page row | Covers drawn in the background for any PDF without one; search uses the cover |
| Library header stayed at "35 documents" | It counted the top level only, beside the whole library's size | The whole library at the top level |
| Settings: Automation and Storage shared an order; opening Settings built the OCR, export and key-store engines | Order 230 twice; destinations and the automation service took them eagerly | Automation 240; those dependencies are `Lazy` |
| Smaller: rule actions showed `notion`/`slack`; the profile form did not say where Folder files go; Format chips flush with the card edge; Automation said "Off" while on; vault reads on the main thread; a race could drop the share sheet's privacy offer | — | Fixed |

**Not verified, or still open**

- *Emulator limits:* "Share as calendar file" opens Bluetooth directly (the only app on the AOSP image that takes `text/calendar`);
  no business-card document to check the vCard; events (`SCAN_FINISHED`, `OCR_DONE`) were not checked on the device, because
  the events list offers known automation apps only.
- *Not reached:* the Files app's search and its locked state; the App Actions voice shortcut; scheduled backups.
- *Deferred:* see [DEFERRALS.md §9](../DEFERRALS.md); new there: a PDF document is shared as PDF only.
- *Host tests:* the final serial run on 2026-10-20 passed: every M7 module, the modules changed by these fixes (domain, search,
  library, viewer, sendto, the app), Konsist, and `checkOfflineManifest`. The whole-project `verifyAll` was not run.

## 1. Verified green

Everything in this section was run and passed. Nothing else may be assumed.

| Task | State | Evidence |
|---|---|---|
| **1.1-01** JDK 24 | Done | `ANDROID_JAVA_TOOLCHAIN` is gone; `JDK_TOOLCHAIN = 24` in `build-logic`. Gradle, `build-logic` and every module compile and test on JDK 24.0.2, the only JDK on this machine. The foojay resolver is removed from both `settings.gradle.kts` files and the `jdk-toolchain` catalog entry is deleted. `jvmTarget` is now actually set (`AndroidConfig.JVM_TARGET`) for Android and JVM modules alike. |
| **1.1-02** Robolectric on JDK 24 | Done, canary green | Robolectric 4.17 **is** the newest release, so the plan's first choice (upgrade) was already exhausted. The fix is the second choice: `ROBOLECTRIC_JVM_ARGS` in `AndroidCommon.kt` opens the packages Robolectric reflects into. `core/testing/src/test/…/RobolectricCanaryTest.kt` proves the framework loads, a `View` constructs, a descriptor-backed stream reads, every `ThemeVariant` qualifier parses, and night mode reaches the configuration. 5 tests, 0 failures. **Amended in 1.1-24**: a package also has to be *exported*, not only opened, and that only shows at API 34+ — see §2b item 19. |
| **1.1-04** `core/testing` | Done | `TestDispatchers`, `TemporaryFileStoreRule`, `FakeClock`, `ThemeVariant` (the 24-combination matrix), `OsScreenshotRule`. The seven private `TestDispatchers` copies are gone; `FileStoreTest` uses the shared rule. `app` and `core:data` depend on it as `testImplementation` only. |
| **1.1-03** Build hygiene (partial) | Mostly done | `TEMPORARY PROBE` deleted; `app/proguard-rules.pro` written; `applyCommonPolicy` de-duplicated with honest KDoc; the orphaned KDoc reattached; the `Â§` mojibake fixed in the files touched; dead `AndroidConfig` helpers removed (`Project.libs`, `Project.version`, `Project.nativeProvider`, `reportLine`); the stale Metro comment in `gradle.properties` replaced with the real `openscanner.native` note; the duplicate `zxing-cpp-android` alias deleted. |
| **1.1-07 `checkModuleGraph`** | Done, green | `[checkModuleGraph] 58 projects, 250 dependency edges, no violation`. One real inversion was found and fixed: see §3. |
| **1.1-08 Lint, no baseline** | Done, green | **0 errors, 0 warnings in all 38 reports** (37 modules + `app:fossDebug`), verified by deleting every lint output directory first so the analysis was real. Policy untouched: `warningsAsErrors`, `abortOnError`, `checkDependencies`, `checkTestSources` and the three `error +=` entries all still on. No `lint-baseline.xml`. No inline `@Suppress`. The only suppressions are three `disable +=` lines with a stated reason, see §2a. |
| **1.1-12 `verifyAll`** | Registered | One root task; `--dry-run` resolves 4,092 tasks. |
| Build fixes found on the way | Done | The catalog pinned `androidx.test:runner 1.8.0` and `espresso 3.8.0`, which **do not exist** on Google Maven; they are now 1.7.0 / 3.7.0. The Compose BOM is applied to `test` and `androidTest` as well as `implementation`, without which `ui-test-junit4` resolves with no version. 197 duplicated test-dependency lines across 28 modules moved into `prepareLibraryUnitTests()` / `prepareUnitTests()`. |
| **1.1-09** Licences and supply chain | **Done** | `licensee` 1.14.1 with an OSI allowlist; `checkFossClasspath` (479 components, none proprietary); `gradle/verification-metadata.xml` for **952 components**; `renovate.json`. Two of the three gates were **vacuous** before they were proven — see §2b item 4. |
| **1.1-10** SPDX headers | Done, green | `spdxCheck` on every module. Placement rules are per-format: XML needs the declaration first, and a precompiled script plugin needs the identifier **below** its imports. |
| **1.1-11** Screenshot lane | **Done — and the lane was drawing overlays until 1.1-24 made it visible** | **7 screens, 324 baselines, all real renders**: design gallery (18), library (72, four states), document (36, two), review (18), share (18), camera (36, two), settings (36), licences (36), search (54). Every screen the plan names is covered. Two silent defects found and fixed: `@GraphicsMode(NATIVE)` was missing, so every baseline was a semantics overlay; and the baselines were not `Test` inputs, so a cached run skipped verification. Both are proven fixed, and a Konsist rule keeps the first from returning. See §2b item 20. |
| **1.1-13** `androidTest` source sets | Mostly done, 8 tests green | 5 in `core:database`, 3 in `core:data`, all on the emulator. `MigrationTestHelper` is deferred — no migration exists to test yet. Three device-lane rules in §2b item 7. |
| **1.1-14** Database baseline | Done | v2 is the baseline, `fallbackToDestructiveMigrationFrom(1)`, `docs/database.md` written. The KDoc that claimed a 1→2 migration existed is corrected. **The fallback firing is not tested** — the gap is stated in `docs/database.md` §1. |
| **1.1-15** Reconciliation data loss | **Done, proven** | `allIdsIncludingTrashed()`, no filtered variant left. A trashed document's files used to be deleted while its row still pointed at them. **Proven by reinstating the bug**: the device test fails, then passes. |
| **1.1-16** Stand-ins and the two screens | Done | `Flags.SAMPLE`, `SampleFlagCard`, `PendingScreen`, `DiagnosticsRoute` all deleted, with the flag plumbing they needed. **Trash screen** built (FR-LIB-006). **Licences screen** built from the licensee bundle (NFR-LEGAL-001). The phase's exit grep for `PendingScreen` is clean. |
| **1.1-17** WorkManager | Done | `OpenScannerApplication` implements `Configuration.Provider`; `WorkManagerInitializer` **actually removed** (it never had been — verified against the merged manifest); `WorkerRegistry` replaces the static `TrashWorkerFactory`. |
| **1.1-18** `EngineMemory` | Done | Moved to `core:common`. It had been an `object` in `app` that **nothing could register with**, because an engine cannot depend on `app`. 6 tests. |
| **1.1-19** Metro | **Done — all 5 steps, with two documented exceptions** | Convention plugin, `AppGraph`, all eight installers contributed via `@ContributesIntoSet`, `WorkerRegistry` reading through the graph, and **the ViewModel migration**. Seven ViewModels now come from the graph: `LibraryViewModel`, `LibraryTrashViewModel`, `DocumentViewModel` (assisted), `ReviewViewModel` (assisted), `ShareViewModel` (assisted), `AppearanceViewModel`, `PrivacyViewModel`. `LocalViewModelFactoryProvider` in `core:ui` is the seam, provided once at the shell. **`SearchViewModel` and `CameraViewModel` deliberately stay hand-built** — their dependencies are per-entry callbacks and a per-composition facade, which a process-scoped graph cannot hold. `DocumentSession` is deleted: assisted injection replaced it. See §2b item 9. |
| **1.1-22** Eval harness | Done | `tools/eval` (JVM): `Corpus` manifest loader with hashes, the `Runner` seam, JSON + Markdown reports, and `fetch`. 10 tests. **No runners are registered** — an engine arrives in Phase 1.3, and a placeholder runner returning a fixed number would make a report of `0.0`, which reads as a measurement. `docs/models.md` and `docs/eval.md` written. |
| **1.1-23** Docs | Done | PRD §13 renumbered to the ROADMAP's milestone map (M1=v1.0 … M9=v1.8); ADR-0013's Decision says JDK 24; ARD §17's AGP row clarified; DEFERRALS §4 rewritten — it claimed Robolectric could not run at all, which 1.1-02 had already disproved. `settings.gradle.kts` had no stale JDK text to remove. |
| **1.1-21** Native convention | **Done, verified on the emulator** | `openscanner.android.native` sets NDK `28.2.13676358`, CMake 3.22.1, three ABIs and `-DOS_NATIVE_SOURCE`, and `engine/imaging/codec` builds `libos_codec.so` linking **vendored libjpeg-turbo 3.2.0**. `JpegCodecTest` — **9 tests on the emulator**, all green. See §2b item 15. |
| **`verifyAll` (1.1-12)** | **Ran for the first time** | 186 tasks. It had only ever been `--dry-run`, and running it found **two real defects**: `verifyAll`'s own action crashed under the configuration cache, and `proguard-rules.pro` had a malformed rule that failed R8 on both release variants. Both fixed. See §2b item 16. |
| **1.1-24** Acceptance tests | **2 of 3 done, verified** | **FR-SEC-009** verified on the device: `ScansStayOutOfTheGalleryTest`, 2 tests, and the second exists so the first cannot pass vacuously. **FR-LIB-005** and **FR-UX-005** are host tests now — 5 + 9 tests, green. See §2b item 19. |
| **Konsist rules** | **Fixed — they had never checked anything** | `declareImplementationsOf` returned an empty list for every rule since 1.1-06. Fixed in round 34; a non-emptiness assertion now guards it. See §2b item 10. |
| **`ktlintFormat`** | **Fixed — it was dead** | It passed `--experimental`, removed in ktlint 1.8. Unknown option is fatal, so it exited 1 and rewrote nothing. Proven fixed by introducing a violation and watching it be rewritten. |

### Measured facts worth keeping

- **Qualifier order.** Robolectric 4.17 accepts `ldrtl-night` and rejects `night-ldrtl`. The canary test
  asserts the whole matrix parses, so a Robolectric upgrade that changes this fails there.
- **Compose test rule.** `androidx.compose.ui.test.junit4.createComposeRule` is deprecated in favour of
  `…junit4.v2`, which drives composition on a `StandardTestDispatcher`. The v2 rule is what the design
  system needs, because a resting-state screenshot must not show a frame mid-animation (1.2-05).
- **`ResourceName`.** An application module must **not** declare a `resourcePrefix`: lint then treats it as
  binding and rejects the launcher icon and `Theme.OpenScanner`. That single line accounted for 63 of 188
  lint errors. Library modules keep their prefix, where a clash is actually possible.

---

## 2. Next: finish 1.1

### 2a. Lint, with no baseline (1.1-08) — **done, green**

Result: `./gradlew lintDebug :app:lintFossDebug --continue` finds **0 errors and 0 warnings** across all
38 reports, with every lint output directory deleted first so the analysis was genuine. The policy was not
weakened. Verify it again with:

```powershell
Remove-Item -Recurse -Force */build/intermediates/lint_intermediate_text_report, app/build/intermediates/lint_intermediate_text_report -ErrorAction SilentlyContinue
.\gradlew.bat lintDebug :app:lintFossDebug --console=plain --continue
```

**The only suppressions** are three `disable +=` entries in `applyCommonLintPolicy()` in `AndroidCommon.kt`,
each with a stated reason, because each is a version-pinning decision rather than a defect:

| Suppressed | Reason |
|---|---|
| `AndroidGradlePluginVersion` | Fires on the mere existence of a newer AGP. The catalog is the one place a version lives and every re-pin is reviewed (ARD §17.1). |
| `NewerVersionAvailable` | Same policy; the flagged `opencv 5.0.0.1` is a major bump, not a re-pin. |
| `OldTargetApi` | The deliberate `compileSdk 37` / `targetSdk 36` gap in `AndroidConfig`: targeting a preview changes runtime behaviour nothing has been tested against. |

There is **no** `lint-baseline.xml` and **no** inline `@Suppress`/`SuppressLint` anywhere.

Substantive fixes made rather than suppressed, so the next reader knows these moved:

- `StaticFieldLeak`: `printPdf` no longer parks a `WebView` in a static field. It returns the view and
  `ShareScreen` holds it in remembered state, destroying it in `DisposableEffect.onDispose`. (1.11-11
  deletes this path entirely.)
- `QueryPermissionsNeeded`: a new `feature/sendto/impl/src/main/AndroidManifest.xml` with `<queries>` for
  `SEND`/`SEND_MULTIPLE` — the first manifest in a library module.
- `NewApi`: `app/src/main/res/values-v29/themes.xml` carries the API-29 contrast attributes over a new
  `Theme.OpenScanner.Base`.
- `ResourceName`: the 17 `os_privacy_*` keys in `feature/settings/impl` became `os_feature_settings_impl_privacy_*`.
- 12 `PluralsCandidate` entries became 8 `<plurals>`; 5 `ConstantLocale` formatters are built per call;
  3 `SuspiciousIndentation`, `EmptySuperCall`, 2 `UseKtx`, 3 `ModifierParameter` and 5 `BomWithoutPlatform`
  all fixed properly.
- **Dead strings were wired up rather than deleted where the current code needed them**: the shell
  placeholders now use the `shell_*` resources; `EnhancePanel` and `DesignGalleryScreen` had their
  hard-coded text externalized (the gallery's token and type *names* stay literal on purpose — they are
  board identifiers); the camera banner maps `camera_unavailable`, and `CameraViewModel.onCameraState`
  records `lastErrorKey` from `CameraState.Failed`.

> **Behaviour change to be aware of:** a camera start failure now shows the error banner. It was silent
> before. No test covered that path.

**Strings deliberately deleted, and the phase that must add them back.** The plan's rule is that a dead
string goes rather than lingering, so these were removed and are named here so no phase is surprised:

| Deleted | Phase that re-adds it |
|---|---|
| `capture/*/values/strings.xml` (the 6 `capture_mode_*` mode titles) | 1.4/1.7 — and the mode picker must also start resolving `CaptureModeInfo.titleKey`, which today names no resource (as `capture/document` never did) |
| `restore`, `empty_trash` | 1.1-16, the Trash screen |
| `go_to_page` | 1.10, the page scrubber |
| `diagnostics_*` | 1.25-02 |
| app-language strings | 1.26-06 |
| Licences and Trash placeholder strings (they move out of `app`) | 1.1-16 builds those screens in `feature/settings/impl` and `feature/library/impl` |

One user-visible hard-coded literal is knowingly left: `ShareScreen.kt`'s `OsChip(text = "x")` clear-range
affordance. 1.11-09 rebuilds that sheet and its own bullet says "strings fixed", so it is fixed there
rather than half-fixed now.

### 2b. Remaining 1.1 tasks, in dependency order

1. **1.1-05 ktlint — DONE, GREEN.** `./gradlew ktlintCheck` is **BUILD SUCCESSFUL with 0 violations**
   across all 28 modules, and `./gradlew checkModuleGraph check :app:lintFossDebug --continue` is
   BUILD SUCCESSFUL alongside it. `openscanner.quality` registers `ktlintCheck` and `ktlintFormat` on
   every module (via `JavaExec` over `ktlint-cli` 1.8.0 from the catalog, so the CLI version is the
   pinned one), `.editorconfig` states the style, and `.gitattributes` ends the LF/CRLF noise.
   **`verifyAll` is no longer blocked on ktlint.**

   **The flag is `-F`, not `--format`.** ktlint 1.8 accepts `--format` and rewrites *nothing*, while
   exiting 1 and printing real violations — so it looks like unfixable violations rather than a dead
   flag. That is spelled out in `openscanner.quality.gradle.kts`. Run `ktlintFormat` twice: some rules
   need the file to settle first.

   The backlog went 351 → 219 → 148 → 112 → 89 → 70 → 43 → 29 → **0**, in that many passes. What each
   pass taught, kept because the same rules will come up in every later phase:

   - **`kdoc` + `no-consecutive-comments` always arrive together and mark a dangling KDoc** — a
     documentation block stranded above another one. **Merge its text into the block below; never delete
     it.** All five instances held real information: `GlassSurface.kt` had the sizing constraints (at
     most 3–4 surfaces per screen, camera controls always frosted) orphaned above the `typealias`;
     `Display.kt` had a one-line note separated from the block describing all six components;
     `OpenScannerDatabase.kt` had the obsolete "Schema version 1" block above the current one;
     `TrashPurgeWorker.kt` had `KEEP`'s meaning above `ensureInitialised`; `LanguagePackManager.kt` had
     the class's own documentation stranded above `DEFAULT_BASE_URL`.
   - **`blank-line-between-when-conditions` and `when-entry-bracing` are one edit, always.** Adding the
     blank lines makes a `when` "multi-line", which then requires every entry braced. Doing them
     separately takes the count back *up* — it happened twice.
   - **`import-ordering` is not a sort.** Case-sensitive **ordinal** (not culture-aware: PowerShell's
     `Sort-Object` puts `draw` before `Modifier`), and in **two tiers**, with `java.`/`javax.`/bare
     `kotlin.`/aliases last. A whole-line ordinal sort does not achieve that, because `kotlinx.` sorts
     after `java.` — `kotlinx.coroutines` must stay in tier 0 for `kotlin.time.Clock` to land after it.
     No comment may sit inside the import block. Getting this wrong took the count from 17 to 49.
   - **`indent` is mostly one shape: a closing paren indented one level deeper than its opener.** ktlint
     wants `)` aligned with the `(` it closes, not with the expression inside it. Three files were that,
     and the fix is mechanical once the shape is recognised.
   - **`if-else-wrapping` is about `else`, not `if`:** `if (x) a = b else c = d` on one line wants braces
     once there is an `else` chain.
   - **`modifier-list-spacing` is a blank line between stacked annotations.** `@OptIn(...)`, blank line,
     `@Composable` — the blank line goes.
   - **Do not script anything beyond the two rules that were scripted** (`ktlint-mechanical.ps1` and
     `ktlint-imports-and-class-body.ps1`, both in `tools/oneshot/`). Two attempts at `when-entry-bracing`
     were reverted because a block-aware rewrite of Kotlin in PowerShell corrupts the file quietly — the
     first welded `}}` onto each block, the second mistook a `let {` lambda in a `when` subject for the
     body and rewrote the rest of the file as entries. **Both were caught by reading the diff, not by a
     test.** The rules are mechanical to *recognise*, not to rewrite.

   **One real defect found while indenting.** `LanguagePackManager`'s `remove()` had
   `OsResult.success(Unit)` indented one level too deep, which in Kotlin makes it a *continuation of the
   preceding line* rather than a statement. ktlint flagged the indentation; the fix restored a statement.
   Worth noting as the reason `indent` is not cosmetic.
2. **1.1-06 Konsist — DONE, GREEN.** `tools/konsist` is a standalone module (`:tools:konsist`, added to
   the standalone list in `settings.gradle.kts`) whose `test` task runs with the repository root as its
   working directory, which is how `Konsist.scopeFromProduction()` finds every module's source. `check`
   depends on it, so `./gradlew check` runs the architecture rules.

   **Eight rules, all green:** `only the design system names a colour`, `only the design system names a
   font family`, `only the security module reaches the network`, `an engine contract does not name an
   Android type`, `a core module does not name a feature` (all in `LayeringTest`), plus
   `every EntryInstaller is registered in the shell` and `every navigation key has a serializer`
   (`RegistrationTest`), plus `the colour exception is still needed`.

   **They are source rules, deliberately, and they complement `checkModuleGraph` rather than repeat it.**
   The Gradle task proves a module does not *depend* on something it should not; these prove its code does
   not reach for it anyway. None of a colour literal, a `java.net` import or an unregistered
   `EntryInstaller` is visible in the dependency graph, and all three survive review because the file
   containing them looks fine.

   **Two things worth knowing before writing another Konsist rule.**

   - **`moduleOf` has to anchor on the package root, not on `/src/`.** `KoFile.path` is absolute, and on
     Windows the drive letter is glued to the first directory (`B:/Github Projects/...`) so it cannot be
     stripped as a segment; a repository under a path containing `/src/` also matches the wrong
     occurrence. Deriving the module by walking back from `app/openscanner/` to the enclosing `src` and
     then out to the nearest module root works with no knowledge of where the repository lives. Getting
     this wrong made every "outside the design system" rule flag the design system itself — expect that
     failure mode from any path-based Konsist rule.
   - **Rely on source text, not on Konsist's typed declaration API.** `hasInterfaceNamed` does not exist
     on `KoClassDeclaration` in the pinned 0.17.3, and the accessor names that do exist are the part of
     Konsist most likely to move. A regex over the supertype list answers "does this class implement
     that interface" and keeps working across a version bump.
   - **`EnhancePanel.swatchColours` genuinely names colours, and the rule allows exactly that one file.**
     A filter's swatch is a two-sample picture of what the filter does to a *photograph* — the filter's
     palette, not the app's chrome — so `ColorTokens` is the wrong home for it. Task **1.6-06** replaces
     those swatches with real downscaled thumbnails, at which point the mapping and the exception both go.
     The exception is a named allowlist entry, not a suppressed rule, and `the colour exception is still
     needed` **fails as soon as the file stops naming a colour**, so the entry cannot outlive its reason.

3. **1.1-10 SPDX — DONE, GREEN.** Every source file states `SPDX-License-Identifier: AGPL-3.0-or-later`,
   and `spdxCheck` (in `openscanner.quality`, so it runs per module and is already in `verifyAll`) fails
   any file that does not. 228 headers were added by `tools/oneshot/add-spdx-headers.ps1`; the file is
   idempotent and is kept as the record.

   **Three comment shapes, and two placement rules that the formats force rather than chose:**

   | Shape | Files |
   |---|---|
   | `// SPDX-…` | `.kt`, `.kts` |
   | `<!-- SPDX-… -->` | `.xml`, `.html` |
   | `# SPDX-…` | `.pro` (ProGuard) |

   - An **XML** file must carry `<?xml … ?>` first, because a comment cannot precede it — so the check
     looks within the first three lines, not only at line 1.
   - A **precompiled script plugin** (`.gradle.kts` under `src/`) must place the identifier *below* its
     `import` block, because Kotlin requires imports before any other declaration. Putting it on line 1
     fails to compile with a bare `Syntax error: Name expected`.
   - `build-logic`'s convention plugins are named `<id>.gradle.kts`, so the file set has to include
     `**/*.gradle.kts` explicitly; a plain `**/*.kts` pattern misses exactly the files that module
     contributes.

   **A trap worth knowing: `file.readText().contains(identifier)` is not a sufficient check.** The first
   pass skipped `openscanner.quality.gradle.kts` because that file *documents* the identifier inside its
   own KDoc, so a whole-file `contains` reported a header it did not have. Both the script and the task
   therefore look only at the first few lines.

   **Two configuration-cache traps in a `doLast`, both hit while writing this task.** A `doLast` lambda
   that closes over a property of a precompiled script plugin captures the *script instance*, which is
   null when the cache replays the task. The failures read `Cannot read field "SPDX_SEARCH_DEPTH" because
   "$this" is null` and then `Cannot invoke "Project.getProjectDir()" because "<local4>" is null` — neither
   names the task nor the cache. Read the values into locals inside `register { }` before the action.
   Related: `const val` is illegal in a script-plugin body, so the constants are plain `val`.

4. **1.1-09 Licences and supply chain — the two gates are in and green.** `licensee` **1.14.1** (the
   catalog's `5.0.0` does not exist) is applied in `app` with an OSI allowlist, and
   `checkFossClasspath` resolves the real runtime classpaths and refuses a proprietary Google dependency.

   ```
   [checkFossClasspath] fossReleaseRuntimeClasspath, fossDebugRuntimeClasspath : 479 components, none proprietary
   ```

   **The gate was proven to fail, not only to pass.** A temporary
   `fossImplementation("com.google.android.gms:play-services-basement:18.9.0")` made it fail and name the
   dependency in *both* classpaths; the line was then removed. A gate that has never failed is a gate
   nobody should trust, and this one had already been wrong twice (below).

   **Two ways this check was silently useless before it worked.** Both are worth knowing because a gate
   that passes while checking nothing is worse than no gate at all:

   1. **The aggregate depended on nothing.** The first version registered a task per configuration and an
      aggregate that found them by name. The derived names did not match, `findByName` returned null, and
      the aggregate reported success having checked nothing. It is now **one task with both classpaths as
      its declared inputs**, so there is no name to get wrong.
   2. **AGP had not created the configurations yet.** Reading `fossReleaseRuntimeClasspath` eagerly from the
      module's own build script finds neither configuration, and the skip is a `logger.lifecycle`, not an
      error. Registration is now deferred to `afterEvaluate`, which runs after AGP's own.

   **Allowlist choice, and why it is by name rather than URL.** Only OSI-approved permissive and
   weak-copyleft licences are allowed, plus the two the native engines carry (MPL-2.0 for MuPDF, Apache-2.0
   for OpenCV/ONNX Runtime/zxing-cpp). A GPL or AGPL dependency fails here, which is correct: this app is
   AGPL-3.0-or-later and a differently-licensed engine is a licensing decision, not a build detail. One
   `allowUrl` entry exists for OpenCV, whose POM declares a GitHub blob URL rather than an SPDX name — a
   URL no allowlist can predict, so it is an explicit decision recorded in the file.

   **Still to do in 1.1-09:** `gradle/verification-metadata.xml` (dependency verification) and
   `renovate.json`.
5. **1.1-11 screenshot tests — infrastructure in place, one Robolectric/Roborazzi blocker outstanding.**

   **Two things fixed and verified:**

   - **`verifyRoborazzi` did not exist anywhere, so `verifyAll` was silently skipping the entire screenshot
     lane.** `verifyAll` resolves gates by name across all projects and skips an absent one, so a gate that
     was never registered looked exactly like one that passed — the **third** instance of this failure mode
     in this phase, after the two in 1.1-09. The Roborazzi plugin is now applied in `openscanner.quality`,
     so **88 `verifyRoborazzi` tasks** exist. That required `libs.roborazzi.plugin` on **build-logic's own
     classpath**: a convention plugin can only apply a plugin whose marker is on *its* classpath, and the
     root project's `alias(...) apply false` makes a plugin resolvable to module build scripts, not to
     build-logic.
   - **`DesignGalleryScreen.GlassSection` drew the same tier three times.** It passed only a string label to
     `GlassSurface` and never `tierOverride`, so all three tiles fell back to the theme's tier — the exact
     bug the plan names in 1.1-11. Fixed, with each tier carried together with its label so the two cannot
     drift apart again.

   **The blocker, with everything needed to solve it.** `DesignGalleryScreenshotTest` is parameterised over
   the whole 16-variant matrix, so every variant is discovered and run: the matrix, the parameterised runner
   and `verifyRoborazzi` all work. Each variant then fails with:

   ```
   NullPointerException: Cannot invoke "ConfigurationRegistry.getInSandboxClassLoader(Class)"
     because "ConfigurationRegistry.instance" is null
     at org.robolectric.config.ConfigurationRegistry.get
     at com.github.takahirom.roborazzi.CanScreenshotKt.canScreenshot
     at com.github.takahirom.roborazzi.RoborazziOptions.<init>
   ```

   `RoborazziOptions`'s constructor calls `canScreenshot()`, which reads Robolectric's registry. Two fixes
   were applied and neither was enough:

   1. **`@get:Rule` must be declared `TestRule`.** A property typed `OsScreenshotRule` fails with
      `InvalidTestClassError: The @Rule 'getScreenshot' must return an implementation of MethodRule or
      TestRule` — which names the property and not the reason. `OsScreenshotRule.rule: TestRule` exists for
      this.
   2. **Build the Roborazzi rule inside the statement, not in the field.** `roborazzi` is `by lazy` and the
      lazy is first read inside `evaluate()`, because even *building* the chain calls the rule's `apply` and
      so constructs the lazy.

   Neither helped, so the registry is still null at `evaluate()` time. **RESOLVED in round 15**, and the
   cause was neither Roborazzi nor the module boundary — see the resolution note below.

   **Round 15 resolution, and the three further silent failures behind it.** The cause is the **runner**:
   `org.junit.runners.Parameterized` constructs each test instance and applies its rules *before*
   Robolectric builds its sandbox. The fix is `org.robolectric.ParameterizedRobolectricTestRunner`. The
   classloader hypothesis above was wrong, and a plain `RoborazziProbeTest` (same module, no
   `core:testing`) passing three tests is what disproved it.

   Three more things were each silently wrong before the lane worked, all now recorded:

   1. **`verifyRoborazzi` did not exist**, so `verifyAll` skipped the whole lane — a gate never registered
      looked exactly like one that passed. The Roborazzi plugin is applied in `openscanner.quality`, which
      needs `libs.roborazzi.plugin` on **build-logic's own classpath**: a convention plugin can only apply
      a plugin whose marker is on *its* classpath, and the root's `alias(...) apply false` reaches module
      build scripts only.
   2. **The screenshots landed in the module root**, not a build directory: Roborazzi's
      `outputDirectoryPath` is relative and a `Test` task's working directory is the module, so eighteen
      PNGs appeared beside the build script where `git status` would have offered them as untracked.
      `OsScreenshotRule.capture` now writes the directory into the path explicitly.
   3. **The baseline could not be committed.** Roborazzi defaults to `build/screenshots`, and `.gitignore`
      excludes every `build` directory — and **git will not re-include a path whose parent directory is
      excluded**, so a `!app/build/screenshots/**` rule has no effect because git never descends into
      `app/build`. `verifyRoborazzi` would therefore have compared each capture against nothing and passed
      for ever. The baseline now lives in `<module>/src/test/screenshots/`, outside the ignored tree.

   **Verified, including that it can fail.** `recordRoborazziFossDebug` writes the baseline and
   `verifyRoborazziFossDebug` is green against it; copying a *different* variant's image over one baseline
   then produced
   `DesignGalleryScreenshotTest > [dark_frosted] > designGallery[dark_frosted] FAILED — ... is changed.`,
   naming the file and the variant, with the other seventeen passing.

   **Three screens are covered, 108 baseline images:**

   | Screen | Module | States |
   |---|---|---|
   | design gallery | `app` | 1 |
   | settings | `feature/settings/impl` | sections, empty |
   | search | `feature/search/impl` | prompt, no results, results |

   **A pattern for each new screen:** `testImplementation(project(":core:testing"))` in the module, a
   `ParameterizedRobolectricTestRunner` class, `@get:Rule val rule: TestRule get() = screenshot.rule`, then
   record and verify. Search needed **no SQLite** — its view model takes a `SearchDao`, so a fake DAO is
   enough, and the fake `WordHitRow`s carry a *real* `matchinfo` blob because the screen decodes it to
   decide whether to badge a row.

   **The remaining five screens need a decision, because a real repository cannot be used.** A probe
   (`RoomUnderRobolectricProbeTest`, since removed) opened `DatabaseFactory.createInMemory(context)` under
   Robolectric and failed with:

   ```
   java.lang.UnsatisfiedLinkError: no sqliteJni in java.library.path: ...
   ```

   `BundledSQLiteDriver` is a native SQLite, and the `sqlite-bundled` artifact ships no host-JVM native
   library — it is built for Android ABIs. So **no test in this repository can use a real
   `DocumentRepository`**, which is what `LibraryScreen`, `DocumentScreen` and `ReviewScreen` all take, and
   no existing test attempted it (checked: no test under `core`/`feature` references
   `inMemoryDatabaseBuilder`, `DatabaseFactory` or `BundledSQLiteDriver`).

   Two honest options, and the choice belongs with the phase that owns those screens:

   - **Fake the repository seam.** `DocumentRepository` and `DocumentActions` are concrete classes, so a
     fake means extracting an interface for each. That is a real design change with a real benefit — the
     screens become testable — and it is what most projects do.
   - **Leave those three to the emulator.** `androidTest` runs on a device with a working SQLite, so the
     same screenshots can be taken there once 1.1-13's source sets exist. Slower, but no production
     refactor for a test's sake.

   `CameraScreen` is separable from both: it takes a `CameraFacade`, and a fake facade is the right shape
   for it regardless.

   **Also still to do in 1.1-09:** `gradle/verification-metadata.xml` (dependency verification) and
   `renovate.json`.

   **Round 19: both are done.**

   - **`gradle/verification-metadata.xml`** — SHA-256 checksums for **940 components**, generated with
     `./gradlew --write-verification-metadata sha256 <real tasks>`. Two things about it:
     - **It has to be generated over the real task set, not `help`.** Metadata written from `help` resolves
       almost nothing, so the file looks complete and then fails on the first genuine build. The task list
       used was `checkModuleGraph check ktlintCheck spdxCheck :app:licensee :app:checkFossClasspath`.
     - **It was proven active rather than assumed.** Gradle will happily not re-verify an artifact already in
       its metadata cache, so a green build proves nothing on its own. Flipping one checksum's last digit and
       running with `--refresh-dependencies` produced
       `Dependency verification failed for configuration 'classpath': One artifact failed verification:
       kotlinx-coroutines-bom-1.8.0.pom`, with an HTML report under
       `build/reports/dependency-verification/`. Restoring the value made it pass again. That is the fifth
       gate in this phase that would otherwise have been silently vacuous.
   - **`renovate.json`** — the pinning policy from ARD §17.1 written as configuration. Renovate opens pull
     requests rather than merging them, and the rules encode *why* certain bumps are not routine: the
     AGP/Kotlin/KSP/Room trio moves together (a compiler-plugin mismatch does not build); Compose is
     versioned by its BOM alone; a native engine is a licence decision, so `onnxruntime`/`opencv`/`zxing-cpp`
     are never automerged and carry a `licence-review` label; the quality gates decide what "passing" means,
     and ktlint in particular has renamed and re-enabled rules between minor versions — which is how the
     1.1-05 pass ended up doing 351 fixes; Robolectric and Roborazzi move together because a bump regenerates
     every screenshot baseline. Security fixes are exempt from the weekly window.


6. **1.1-15 the reconciliation data-loss bug — FIXED and proven, on the emulator.**

   `DocumentDao.allIds()` filtered `trashedAt IS NULL`, and `CapturePersistence.reconcileAtStartup()`
   deletes every document folder whose row it cannot find. So **a document in the trash looked identical to
   one that had been deleted**: its files were removed while its row still pointed at them, and restoring it
   produced a document with no pages. The trash's whole purpose is that deletion is reversible.

   The fix renames the query to `allIdsIncludingTrashed()` with `SELECT id FROM document`, and there is
   deliberately **no filtered variant left in the DAO** — a query returning "ids to keep" that excludes
   trashed documents has no correct caller, so leaving one would only invite the same bug back. Its single
   caller is `DocumentRepository.allDocumentIds()`, whose KDoc *already claimed* it included trashed
   documents, so the code contradicted its own documentation.

   **Three instrumented tests in `core:database/src/androidTest`, and the bug was reinstated to prove they
   catch it.** With `WHERE trashedAt IS NULL` put back, `connectedDebugAndroidTest` fails; with the fix, 3
   tests / 0 failures. A test that has never failed is the same problem as a gate that has never failed.

   | Test | What it pins |
   |---|---|
   | `aTrashedDocumentIsStillAKnownId` | the bug itself — was `["live"]`, now `["live", "trashed"]` |
   | `aDraftIsStillAKnownId` | the same bug by another route: a killed mid-scan session left a draft row, and dropping it deletes pages the user was part-way through |
   | `theLibraryListStillExcludesTrashedDocuments` | the fix must not widen the *library's* view; `observeRecent` still excludes them |

   **Two things this cost, both worth knowing for 1.1-13.**

   - **It had to run on a device.** `sqlite-bundled` ships only a `.module` and a `.pom` — no jar and no
     native library — because it is built for Android ABIs. That is the same fact as the round-18
     `UnsatisfiedLinkError`, now confirmed from the artifact itself rather than from a failure.
   - **D8 rejects spaces in generated class names.** This project's unit tests use backticked names
     (`` fun `a page with no text` ``), which Kotlin compiles into synthetic classes whose names contain
     those spaces:
     `D8: Space characters in SimpleName 'DocumentDaoTrashTest$a trashed document is still a known id$1' are
     not allowed prior to DEX version 040`. **Every `androidTest` in 1.1-13 must use plain identifiers**
     (or the module must set `dexVersion`), and that is a rule to apply from the start rather than to
     discover one failing test at a time.

7. **1.1-13 the `androidTest` source sets — the device lane works, with 8 green tests.** `core:database`
   (5) and `core:data` (3) both have real instrumented tests, and `connectedDebugAndroidTest` runs on the
   AVD. This is the first time anything in this repository has run on a device.

   | Suite | Tests | What they cover |
   |---|---|---|
   | `core:database` | 5 | trashed and draft ids are still "known"; the library list still excludes trashed; the baseline is v2 and only v1 may be dropped |
   | `core:data` | 3 | a trashed document's pages survive reconciliation and are restorable; an orphaned folder is still cleaned up; a `*.tmp` from a kill is swept |

   **The `core:data` test is the end-to-end proof of the 1.1-15 bug**, and it is the one that matters most in
   this phase: it uses a **real database and real files**, because the bug was that reconciliation compared
   the folders on disk against an id list that excluded trashed documents. Each half behaved correctly on
   its own — only the interaction was wrong — so a fake repository or a fake file store would have missed it
   entirely.

   **It was proven to catch the bug.** Reinstating `WHERE trashedAt IS NULL` fails it with
   `AssertionError: A trashed document's page file must survive reconciliation: the trash exists so that
   deleting is reversible, and a file deleted here cannot be restored`. Restoring the fix makes it green
   again, 3 tests / 0 failures.

   **Three rules for the device lane, all learned by hitting them.** They apply to every later `androidTest`:

   1. **Database tests must run on a device.** `sqlite-bundled` ships only a `.module` and a `.pom` — no jar
      and no native library — because it is built for Android ABIs. Under Robolectric it fails with
      `UnsatisfiedLinkError: no sqliteJni in java.library.path`.
   2. **Use plain identifiers, never backticked names.** Host tests here use `` fun `a page with no text` ``,
      which Kotlin compiles into synthetic classes whose names contain the spaces, and D8 refuses them:
      `D8: Space characters in SimpleName '…$a trashed document is still a known id$1' are not allowed prior
      to DEX version 040`.
   3. **Build the database through `DatabaseFactory`, not a hand-built builder.** `BundledSQLiteDriver` is an
      `implementation` dependency of `core:database`, so a test in another module cannot name it — and the
      factory is what the app uses anyway.

   `MigrationTestHelper` (the other half of 1.1-13) is **not** wired up: it needs `androidx.room3:room3-testing`,
   which nothing in this project depends on yet, and it has no migration to exercise until a version 3 exists.
   That is deferred to the phase that adds the first migration, with `docs/database.md` section 4 stating the
   six-step process it must then follow.
8. **1.1-16 stand-in removal — the deletions are done; the Trash and Licences screens are NOT.**

   **Done and verified.** `Flags.SAMPLE` is deleted (with its entry in `Flags.all`), and so are
   `SampleFlagCard`, its two strings, `LibraryUiState.sampleCardVisible`, the `sampleVisible` field on
   `LibraryViewModel.Chrome`, and the flag flow that fed it. Removing that flow left `flagStore` unused by
   both `LibraryViewModel` and `LibraryScreen`, so **the parameter is gone from the view model, the screen
   and `LibraryEntries`** — a parameter nobody reads is an invitation to assume it matters. `AppContainer`'s
   `"ml_detection"` was already `Flags.ML_DETECTION.key`, so the plan's third bullet needed no change.

   `check`, `ktlintCheck`, `spdxCheck`, `checkModuleGraph`, `:app:lintFossDebug` and
   `:app:checkFossClasspath` are all green after the deletion.

   **Not done, and this is the honest part.** I wrote `TrashScreen` and `LibraryTrashViewModel`, could not
   get them compiling inside the round's budget, and **reverted both rather than commit code that does not
   build** — including the strings, which I then had to delete again because lint's `UnusedResources` fails
   on a string no screen uses. What they hit, so the next attempt starts further along:

   - **`Document.trashedAt` is `kotlin.time.Instant`, not `java.time.Instant`.** `java.time.Duration.between`
     wants a `Temporal` and rejects it, and `toJavaInstant()` did not resolve on it from this module. Decide
     the conversion once: convert at the ViewModel boundary and keep `java.time` inside, or stay in
     `kotlin.time` throughout and use `kotlin.time.Duration`.
   - **`UndoHost` lives in `core:designsystem`**, not `core:ui`. Its API is
     `show(message, actionLabel = null, duration)` plus `showUndo(message, undoLabel, onUndo)`, and
     **`undoLabel` is not nullable** — which is the API telling the truth: a purge cannot be undone, so it
     calls `show(...)`. That asymmetry, restore is undoable and delete-forever is not, is the design rather
     than an obstacle.
   - **Add the screen's strings in the same change as the screen**, or lint fails the build.

   `DiagnosticsRoute` and `PendingScreen` are also still present. Removing the route means deleting the
   `ShellEntries` entry **and** its `subclass(DiagnosticsRoute::class)` registration in `EntryInstaller`
   together, or the nav graph refers to a route nothing answers.
9. **1.1-19 Metro — 4 of 5 steps done.**

   **Proven first, before anything was touched.** ADR-0008 names the risk — *"a compiler plugin that is tied
   to Kotlin versions"* — and this project is on Kotlin **2.4.20** / JDK **24** with no `@DependencyGraph`
   ever compiled here. A throwaway build under `build/metroprobe` applied `dev.zacsweers.metro` **1.4.5** and
   compiled a graph: `BUILD SUCCESSFUL`. The probe was then deleted; its result is the point, not its code.
   Metro adds only `runtime-jvm` and `kotlin-stdlib`.

   | Step | State |
   |---|---|
   | `openscanner.metro` convention plugin | Done, verified |
   | `AppGraph` in `app` | Done, verified |
   | All 8 installers via `@ContributesIntoSet` | Done, verified |
   | `WorkerRegistry` reads through the graph | Done, verified |
   | `metrox-viewmodel` | **Mechanism proven; call sites not yet migrated** — see below |

   ### Step 5: the mechanism is proven, and the call sites are the work that remains

   **The riskiest unknown is now answered.** Metro's ViewModel integration works on Kotlin 2.4.20 / JDK 24 /
   AGP 9.4, end to end, across a module boundary. `ViewModelFactoryTest` (3 tests, `app`) builds the real graph
   from a real `AppContainer`, asks the generated factory for a ViewModel that a **feature module** contributed,
   and gets it back. That is the whole chain: contribution → compiler aggregation → map → factory → instance.

   The pieces it took, each of which failed first and is worth not rediscovering:

   1. **`@ViewModelKey` is a `@MapKey` in 1.4.5, not a marker.** Applying it alone fails with
      `` `@MapKey` annotations are only allowed on `@ContributesIntoMap` declarations ``. The shape is
      `@ContributesIntoMap(AppScope::class, binding<ViewModel>())` **plus** `@ViewModelKey(MyViewModel::class)`
      **plus** `@Inject`. The `binding<ViewModel>()` is required whenever the ViewModel has an intermediate base
      class, or it is bound under that base type instead of its own class.
   2. **`ViewModelGraph` does not supply a factory — the application must write one.** Implementing the
      interface alone fails with `[Metro/MissingBinding] No binding found for MetroViewModelFactory`, and the
      message names the type rather than the omission. `OpenScannerViewModelFactory` is that class: it takes the
      three multibinding maps and extends `MetroViewModelFactory`. The lazy `() -> ViewModel` wrappers are what
      keep a screen's ViewModel unconstructed until it is asked for, which is ADR-0008's lazy graph.
   3. **`create` takes a `KClass`, not a `java.lang.Class`.** `factory.create(MyViewModel::class.java)` does not
      match `create(KClass<T>, CreationExtras)`, so Kotlin silently selects the *deprecated* `create(Class<T>)`
      overload, whose AndroidX default throws `UnsupportedOperationException: Factory.create(String,
      CreationExtras) is not implemented` — naming a method nobody called. Use `MyViewModel::class`.
   4. **Kotlin's `override` inherits the base member's visibility.** `override val viewModelProviders` on a
      `protected` base member is `protected` too, so it cannot be asserted from a test. `knownViewModelNames()`
      exists because of that, and a narrow accessor is the better shape anyway: anything holding the map can
      construct any screen's ViewModel at any time.
   5. **ktlint and Metro disagree about `@Inject constructor`, and the compromise indents the class body by
      eight.** Metro's documented form is `class X @Inject constructor(`; ktlint's `annotation` rule rejects it
      with *both* `Expected newline before annotation` and `Expected newline after last annotation`. Moving
      `@Inject` to its own line satisfies that and then makes the header multi-line, which ktlint's `indent`
      rule indents by eight rather than four. **There is no editorconfig option for the `annotation` rule** —
      it is `ktlint_official` default behaviour, confirmed by reading the rule's own class — so this shape is
      the only one both tools accept. The same conflict and the same eight spaces already apply to every
      `EntryInstaller` in this repository. **Moving `@Inject` to the class does not escape it:** Metro suggests
      that and the compiler accepts it, but ktlint then reports nine `indent` violations, so it is the same
      reindentation and not a way around it. Do not "fix" it back into a failure; it is documented on
      `LibraryViewModel` so the next ViewModel inherits it rather than rediscovering it.

   **What that cost, and what it bought.** `gradle/verification-metadata.xml` grew by **5 components** (956 →
   961) and must be regenerated over the **full task set** — `checkModuleGraph check ktlintCheck spdxCheck
   :app:licensee :app:checkFossClasspath`. Generating it from `:app:compileFossDebugKotlin` alone looks complete
   and then fails on `:app:ktlintCli`, which is a different configuration entirely. `checkFossClasspath` now
   reports **491 components, none proprietary**, and `:app:licensee` accepts the new dependency group. The
   `org.jetbrains.androidx.lifecycle` entries that appear are **not new**: Navigation 3 already constrains that
   group, and `metrox-viewmodel-jvm` only pins versions it was already resolving.

   **The remaining work is the ten call sites, and it is a real change rather than a mechanical one:**

   1. **A `CompositionLocal` in `core:ui`** carrying the factory, provided at the shell. `core:ui` cannot name
      `AppGraph` — `app` depends on `core:ui` and not the reverse — so this is what lets a screen reach the
      factory without a dependency on the composition root. `metrox-viewmodel-compose` supplies
      `LocalMetroViewModelFactory` and `metroViewModel()` for exactly this.
   2. **`@AssistedInject` for the ViewModels with navigation arguments** — `DocumentViewModel(documentId)`,
      `ReviewViewModel(documentId, startPageId)`, `ShareViewModel(documentId)`, `LibraryTrashViewModel` and
      `CameraViewModel` all take runtime values the graph cannot provide. Since MEEP-1826 Metro matches assisted
      parameters **by name**, so a rename on one side and not the other is a compile error.
   3. **`@ViewModelKey` + `@Inject` on the remaining ViewModels**, and `@AssistedFactory` +
      `@ViewModelAssistedFactoryKey` + `@ContributesIntoMap` for the assisted ones.
   4. **A re-baseline of all 324 screenshots.** This is the *strongest* argument for doing the migration at all:
      the images are pinned, so the change is proved visually neutral rather than asserted to be.

   **Two things are done and should not be redone:** `LibraryViewModel` already carries `@Inject` +
   `@ContributesIntoMap` + `@ViewModelKey` and is created by the factory, and `AppGraph` already implements
   `ViewModelGraph`. `LibraryScreen` still builds its ViewModel the old way through `osViewModel` — the two
   coexist harmlessly, which is what makes the migration resumable one screen at a time.

   **What this buys beyond ADR conformance:** each screen currently receives `repository`, `actions` and
   `exportDocument` through its composable signature, and every one of those parameters is something a test has
   to construct. Step 5 shrinks that surface. What it does not change is whether the app is correct, which is
   why 1.1's other 23 tasks did not wait for it.

   ### Step 5, finished: seven ViewModels moved, two deliberately did not

   **The migration landed and `verifyAll` is green with all 324 screenshot baselines unchanged** — which is the
   proof that it was a wiring change and not a behaviour change. What each piece became:

   | ViewModel | Shape | What it needed |
   |---|---|---|
   | `LibraryViewModel` | `@ViewModelKey` + `@Inject` + `@ContributesIntoMap` | nothing — the first, and the template |
   | `LibraryTrashViewModel` | same | its `Clock` moved from a **defaulted constructor parameter to a private field**: Metro treats a defaulted parameter as a required binding, so `Clock` would have needed a `@Provides` and a qualifier |
   | `DocumentViewModel` | `@AssistedInject`, 1 assisted param | the first assisted one; introduced `CreationExtras` |
   | `ReviewViewModel` | `@AssistedInject`, 2 assisted params | `START_PAGE_ID` is `Key<PageId>` and set only when present — a `CreationExtras` slot holds a non-null value, so "no start page" is an absent key rather than a null one |
   | `ShareViewModel` | `@AssistedInject`, 1 assisted param | the filename template needed a `@Named` qualifier, because every `String` is one type to Metro |
   | `AppearanceViewModel` | `@ViewModelKey` + `@Inject` | `SettingsStoreFactory` had to become a graph binding |
   | `PrivacyViewModel` | `@ViewModelKey` + `@Inject` | `languagePacks` stopped being nullable, and the consent callback needed `@Named("egressConsentSink")` |

   **`SearchViewModel` and `CameraViewModel` stay hand-built, on purpose, and the reasons differ:**
   `SearchViewModel` takes two functions it *calls but does not own* — `onDelete` and `onOpen`, closed over
   the entry's navigator — so the dependency is the route rather than the application; moving it would mean
   `@Named` bindings for two function types serving one screen. `CameraViewModel` takes a `CameraFacade` built
   from the composition's own `Context`, which a process-scoped graph cannot hold, plus a nullable
   `DetectorRegistry`. Both use `osScreenViewModel`, and **lint's `ViewModelConstructorInComposable` is why
   that helper exists rather than constructing the ViewModel inline**: it failed the build on the first
   attempt, and an inline `ViewModel(...)` in a composable is genuinely recreated per recomposition.

   **`DocumentSession` is deleted.** It was an app-scoped holder whose only job was to carry the route's
   `documentId` to a ViewModel constructor, because Navigation 3 gives each entry a `ViewModelStore` but does
   not pass route arguments to one. Assisted injection replaces it exactly — and better, because the holder had
   one mutable field shared by every document.

   **Screens lost their dependency parameters**, which is the visible win: `LibraryEntries` went from three
   constructor parameters to one, `DocumentEntries` from four to one, `EditorEntries` from four to two. A
   navigation installer now contains navigation.

   **The tests moved to the same seam as the app.** `core:testing: TestViewModelFactory` extends
   `MetroViewModelFactory` over a map of test-supplied ViewModels, and each screenshot test wraps its screen in
   `LocalViewModelFactoryProvider` with it. The ViewModels are the *real* ones over a `FakeDocumentStore`; what
   the test replaces is where the dependencies come from. **`TestViewModelFactory` overrides properties rather
   than passing constructor arguments** — `MetroViewModelFactory` is an abstract class with no constructor
   parameters, and the first attempt failed with `No parameter with name 'viewModelProviders' found`, which
   reads like a typo and is a wrong shape.

   **Four traps, all recorded in the code so they cost nothing again.**

   1. **`kotlin-dsl` applies every plugin on build-logic's classpath** to generate `plugins {}` accessors, and
      Metro's plugin needs Kotlin's `kotlin` extension, which does not exist then:
      `Extension with name 'kotlin' does not exist. Currently registered extension names: [ext, versionCatalogs]`
      — a message about the *root* project that names neither Metro nor the accessor task. Roborazzi survives
      the same treatment only because its plugin has no such requirement. **So `openscanner.metro` applies
      Metro through `pluginManager`, not the `plugins {}` block** — that is forced, not stylistic.
   2. **Metro's plugin marker is not resolvable from build-logic** (no Gradle Plugin Portal there). The jar
      goes on the classpath by coordinate: `dev.zacsweers.metro:gradle-plugin:1.4.5`.
   3. **`createGraphFactory` and `createGraph` are not interchangeable.** Metro's docs say
      `createGraphFactory<AppGraph.Factory>()`; it did **not** resolve while the graph had no factory input,
      and does once it has one. `createGraph<AppGraph.Factory>()` fails with *"must be annotated with a
      `@DependencyGraph` annotation"*, which reads as "your factory is malformed" and means "wrong intrinsic".
   4. **Three constructor shapes Metro cannot bind**, each a real design constraint rather than an obstacle:
      `DetectorRegistry?` (nullable params need a qualifier), `String` with a default (same), and
      `List<FilterSpec>` (a `List` parameter is a *multibinding*, so the list is bound explicitly).

   **`ktlint` fights Metro's documented syntax.** Metro writes
   `class LibraryEntries @Inject constructor(...)`; ktlint rejects it with `Expected newline before
   annotation`. Putting `@Inject` on its own line satisfies that and then trips `indent`, which wants the body
   of a class with a multi-line header at **8** rather than 4. Both are satisfied by the shape now in
   `LibraryEntries.kt` — **no rule suppressed, no `@Suppress`** — and the odd indentation is documented in the
   KDoc so nobody "fixes" it back into a failure.

   **Three consequences nothing else accounts for**, each of which will fail a gate the moment the next
   dependency lands: `verification-metadata.xml` must be regenerated (Metro needed **8 then 2** new artifact
   entries); `:app:licensee` must see `dev.zacsweers.metro` as Apache-2.0; and `renovate.json` must keep
   Metro in the Kotlin toolchain group, because ADR-0008 says *"a Kotlin upgrade waits for a compatible Metro
   release"* — it did not, and that is fixed.

10. **The Konsist rules had never checked anything (fixed in round 34).** This is the **sixth** gate in this
    phase found green while inspecting nothing, and the most serious, because two of the nine rules in
    `verifyAll` were decorative from 1.1-06 until round 34.

    `declareImplementationsOf` matched a declaration and its supertype with **one regex whose supertype
    group stops at a line end**. Most installers declare theirs across lines:

    ```kotlin
    class CameraEntries(
        private val navigator: AppNavigator,
    ) : EntryInstaller {
    ```

    So it matched the head, captured an **empty** supertype, and the `contains` filter dropped it. The only
    matches it ever produced *with* a non-empty supertype were inside KDoc — where a declaration is on one
    line — and those were dropped for being comments. **The list was always empty, and an empty list makes
    `filterNot` return empty, so the rule passed.**

    It would have kept passing after 1.1-19 moved all eight installers to `@ContributesIntoSet`, which is
    precisely the change the rule existed to catch. What found it was printing the scan's own output:
    `sample=LibraryEntries|` — a name with an empty supertype. Nothing else in the toolchain would have.

    **The fix scopes the supertype search to each declaration's head** — keyword through opening brace —
    which is broad enough for a multi-line header and narrow enough to exclude the body. Two false positives
    appeared the moment it worked, and both are now excluded by requiring a terminator after the name:
    `DockDestination(val route: NavKey, ...)` (a constructor *property*) and
    `override fun EntryProviderScope<NavKey>.install()` (a type *argument*).

    **Guarded so it cannot recur silently:** the rule now asserts the scan found at least eight
    implementations, with the message *"A rule that inspects nothing passes for ever"*.

11. **The one-graph rule, and why it is a rule rather than a comment (round 34).** `OpenScannerShell` built
    its **own** graph in round 33. Every `@SingleIn(AppScope::class)` binding then existed twice — two
    navigators, two capture states, two views of the file store. It compiled, ran, and looked correct,
    because each binding happened to delegate to the same container instance; it would have become a real bug
    the moment a binding stopped delegating. `the graph is built in exactly one place` now fails on a second
    call, **and was proven to fail** by reintroducing one.

    Writing that rule needed three exclusions, each learned by hitting it: a **definition**
    (`fun createAppGraph(`), a **comment**, and a **string literal** — `ShellContributions` contains the
    sentence ``"…or that `createAppGraph()` was not called at all."`` and a substring check counted it as a
    call. A comment made the other rule pass; a string made this one fail. Same trap, opposite directions.

12. **`ktlintFormat` was dead (fixed in round 32).** It passed `--experimental`, which ktlint 1.8 removed.
    An unknown option is fatal, so the task exited 1 and rewrote nothing. Proven fixed by introducing a
    trailing-space violation and watching the task rewrite the file. Worth noting the task's own KDoc
    documents the *other* way it silently does nothing (`--format` rewriting nothing) — a second failure mode
    sat underneath the first for several rounds.

13. **The `EntryInstaller` list is gone.** `ShellContributions.appContainerEntryInstallers` no longer names a
    single installer: all eight carry `@ContributesIntoSet(AppScope::class)` and `@Inject`, and `app` reads
    `application.graph.entryInstallers`. `openscanner.metro` is applied to `app` and to the seven feature
    modules that contribute. This is ADR-0014's "add, don't edit" actually delivered for navigation, which the
    hand-written list never did.


   **What was actually in doubt, and is now answered.** ADR-0008's own risk section names the danger:
   *"a compiler plugin that is tied to Kotlin versions."* This project is on Kotlin **2.4.20** and JDK **24**,
   and nothing had ever compiled a `@DependencyGraph` here. So the first thing done was to answer that
   question in isolation, before any of `AppContainer` was touched.

   A throwaway Gradle build under `build/metroprobe` — its own `settings.gradle.kts`, so the repository's
   module auto-discovery could not see it — applied `dev.zacsweers.metro` **1.4.5** over Kotlin **2.4.20**
   and compiled a `@DependencyGraph` with a `@Provides` function and a `createGraph<ProbeGraph>()` call:

   ```
   BUILD SUCCESSFUL
   ```

   **The plugin resolves from the Gradle Plugin Portal, attaches to Kotlin 2.4.20, and generates the graph.**
   The probe has been deleted; its result is the point, not its code.

   **Metro adds almost nothing.** `runtime` resolves to `runtime-jvm`, which depends only on
   `kotlin-stdlib` (2.3.0, upgraded to this project's 2.4.20). No KSP, no annotation processor, no new
   transitive tree — which is what ADR-0008 predicted and is now measured.

   **The catalog was already most of the way there.** `metro = "1.4.5"`, `metro-runtime`,
   `metro-compiler` and the `dev.zacsweers.metro` plugin were all present from the catalog's first pass.
   Only `metrox-android` and `metrox-viewmodel` were missing, and both coordinates are confirmed real on
   Maven Central (`dev.zacsweers.metro:metrox-android`, `:metrox-viewmodel`), so ADR-0008's naming was
   accurate.

   **What remains, and the order to do it in.** The migration is large and is not half-done — nothing has
   been moved:

   1. **A `openscanner.metro` convention plugin** in `build-logic`, putting the plugin marker on
      build-logic's own classpath (the same lesson as `verifyRoborazzi` in 1.1-11: a convention plugin can
      only apply a plugin whose marker is on *its* classpath).
   2. **The `AppGraph`** in `app`, replacing `AppContainer`. ADR-0008: *"The dependency graph (DI root) lives
      in `app`"* and *"the graph is created lazily"* — nothing eager at startup.
   3. **Multibindings** for the seven contribution points: `EntryInstaller`, `SettingsSection`,
      `CaptureMode`, `Exporter`, `PipelineStep`, `DocumentDetector`, `TextRecognizer`, replacing
      `ShellContributions.kt`'s hand-written lists with `@ContributesIntoSet`.
   4. **`metrox-viewmodel`** for the per-entry ViewModels ADR-0008 names.
   5. **Re-point `WorkerRegistry`** at the graph; 1.1-17's registry stays, because WorkManager still
      constructs workers itself, but the resolvers should read from the graph rather than a global.

   **Three consequences nothing currently accounts for**, each of which will fail a gate when the migration
   lands:

   - **`gradle/verification-metadata.xml` must be regenerated** (1.1-09's SHA-256 file). Metro brings new
     artifacts, and dependency verification fails the build for an artifact with no checksum — which is the
     gate working, not a problem with it.
   - **`licensee` must be re-run**: `dev.zacsweers.metro` is a new dependency group and must be Apache-2.0 on
     the `app` allowlist, or `:app:licensee` fails.
   - **`gradle/libs.versions.toml` needs Metro's version grouped with Kotlin** for Renovate, because
     ADR-0008 says *"Kotlin and Metro versions move together… a Kotlin upgrade waits for a compatible Metro
     release."* `renovate.json` currently groups `org.jetbrains.kotlin**` without Metro, so a Kotlin bump
     could arrive alone and break the build.

14. **The device lane: RESOLVED, and the cause was the AVD (round 41).**

    It failed intermittently with:

    ```
    Skipping device 'Rekindle_API36(AVD)' for ':core:data:': Unknown API Level
    Found 1 connected device(s), 0 of which were compatible.
    ```

    **Both messages blame the emulator, and `Rekindle_API36` was the problem — just not in the way they
    suggest.** `adb shell getprop ro.build.version.sdk` answered `36` every time, which is why four
    workarounds were tried and all failed:

    | Tried | Result |
    |---|---|
    | `--serial emulator-5554` | Changed the message to `UnsupportedOperationException`; still failed |
    | Restarting `Rekindle_API36` (twice) | No change |
    | `adb kill-server` then run immediately | Worked **once**, then not again |
    | `testOptions.targetSdk = 36` | No change — reverted rather than left in as cargo cult |
    | AGP-internal `DeviceProviderInstrumentTestTask` config | Never compiled; abandoned as guesswork |

    **A freshly created AVD fixes it outright.** `OpenScanner_API36` (same image, same API 36, same ABI,
    `-no-snapshot`) booted and the whole lane ran first time — then again under `--rerun-tasks`:

    ```
    :core:data:connectedDebugAndroidTest      tests=5 failures=0 errors=0
    :core:database:connectedDebugAndroidTest  tests=5 failures=0 errors=0
    ```

    So the fault was in `Rekindle_API36`'s own persisted state — an AVD carries snapshots and a `config.ini`
    that outlive the emulator process, and something in them defeated ddmlib's property fetch. **A stale AVD
    is a device problem that no amount of Gradle configuration can fix**, which is why every workaround above
    was aimed at the wrong layer.

    **Recreate, do not reconfigure:** `avdmanager create avd -n OpenScanner_API36 -k
    "system-images;android-36;google_apis_playstore;x86_64" -d pixel_7`. Note `google_apis_playstore_ps16k`
    exists on disk but `avdmanager` rejects it as *"Package path is not valid"*, so the 16 KB-page image is
    not usable for an AVD here despite being installed.

    **A green build still proves nothing.** Two earlier runs reported `BUILD SUCCESSFUL` while the emulator
    died mid-run, with `Broken pipe` warnings and **no test-results XML at all**. Check for
    `core/data/build/outputs/androidTest-results/**/*.xml` rather than trusting the exit code.

15. **1.1-21: the native toolchain works; the codec itself is not libjpeg-turbo.**

    **What is proven, on the emulator:**

    | Link | Evidence |
    |---|---|
    | Pinned NDK 28.2.13676358 | `:engine:imaging:codec:configureCMakeDebug[x86_64 \| arm64-v8a \| armeabi-v7a]` |
    | CMake builds a shared library | `buildCMakeDebug[<abi>]`, `mergeDebugNativeLibs` |
    | JNI binds it | `NativeRoundTripTest`, 4 tests green |
    | The buffer crosses intact | 0/1/2/255/256/1024/4097-byte round trips, plus a checksum compared against Kotlin's own FNV-1a |
    | `OS_NATIVE_SOURCE` reaches C | `buildKind` returns `prebuilt` |

    **`x86_64` is in `NATIVE_ABIS` for this reason and not as a formality**: the plan's acceptance test is a
    round trip *on the emulator*, and the only images installed here are x86_64. Without it the criterion
    could be written and never met.

    **The one bug the tests caught, and it is instructive.** The first version passed
    `-DOS_NATIVE_SOURCE=${nativeSourceEnabled()}` where that function returned a `Boolean`, so C received
    `"false"` — neither `prebuilt` nor `source`. **The round trip passed anyway**; what failed was the test
    that asks the *library* how it was built instead of trusting the Gradle file. A `CMakeLists.txt` branch
    like `if(OS_NATIVE_SOURCE STREQUAL "prebuilt")` would have taken the wrong path silently, in a release
    build, with no error. Fixed by passing the mode string.

    **What is not done: the codec.** The plan vendors libjpeg-turbo 3.2.0 under `third_party/libjpeg-turbo`.
    That directory does not exist and the library is not vendored, so building it means fetching ~2 MB at
    build time — which this project refuses everywhere else (`tools/eval:fetch` refuses for the same reason:
    a build that reaches the network fails when the network does). `JpegCodec` therefore exposes the plan's
    surface with a round trip behind it, and says so in its own KDoc.

    **Vendoring it is a source drop plus an `add_subdirectory` and a link line** — the `.so` name, the JNI
    symbols and the three ABIs do not change, which is why the proof was worth having first.

    **One observation worth keeping:** the build logs
    `[CXX5304] Observed package id 'emulator' in inconsistent location 'B:\AndroidSDK\Sdk\emulator-2'`.
    There is a second emulator package directory. AGP tolerates it; it is recorded because it is the kind of
    SDK-state oddity that produces a confusing failure later.

16. **`verifyAll` had never actually run, and running it found two real defects.**

    It was registered in 1.1-12 and reported as green on the strength of a `--dry-run` that resolved 4,092
    tasks. **A dry run resolves the graph without executing any action**, so neither defect below could
    appear. The first real run was round 41 and it failed twice.

    **Defect 1 — `verifyAll`'s own action crashed under the configuration cache.**

    ```
    Execution failed for task ':verifyAll'.
    > Cannot invoke "org.gradle.api.Task.getProject()" because "it" is null
    ```

    The action captured `List<Task>` and read `it.project.path` at execution time. The configuration cache
    deserialises tasks into the action as nulls. The message names neither `verifyAll` nor the cache, and it
    only appears on the *second* run, when a cached entry is replayed — so a dry run could never have shown
    it. Fixed by resolving the names at configuration time and passing only strings.

    **Defect 2 — `app/proguard-rules.pro` broke both release builds.**

    ```
    ERROR: app/proguard-rules.pro:24:21: R8: Expected field or method name
    ```

    Line 24 was `<1>$$serializer { *; }` inside a rule that had already named the class `<1>$$serializer`, so
    R8 read it as a member named after the class. It should be `*;`. **This means `assembleFossRelease` and
    `assemblePlayRelease` had never succeeded in this repository** — no gate had ever built a minified
    release, which is precisely the variant that ships.

    Both are the same lesson as the six vacuous gates, in a new form: *a gate that has never executed is not
    a gate.* `verifyAll` now passes with **186 tasks**, including R8 on both flavours.

17. **libjpeg-turbo 3.2.0 is vendored** under `third_party/`, and the vendoring is where the licensing
    lesson is.

    **The codec is real.** `JpegCodec.encode`/`decode` are libjpeg-turbo's in-memory API, so a JPEG goes from
    a `ByteArray` to a `ByteArray` with no filesystem. **9 emulator tests**: round trip at four sizes, a
    quality control that fails if the parameter is ignored, a SOI/EOI magic-number check, a gradient error
    bound that a channel swap would break, and rejection of garbage and truncation with libjpeg's own
    message. `flatColoursSurviveAlmostExactly` exists because a flat colour is where a stride or channel
    error is *not* hidden by compression noise.

    **Upstream's `CMakeLists.txt` refuses `add_subdirectory`** in a `FATAL_ERROR`. So this project compiles
    the sources directly, which is why `third_party/CMakeLists.txt` is ours and upstream's is kept as
    `CMakeLists.upstream.txt` — it is the record of the `JPEG_SOURCES` list ours derives from. Three
    generated headers (`jconfig.h`, `jconfigint.h`, `jversion.h`) are written out under `platform/` rather
    than configured.

    **What the linker taught, and the guesses it corrected.** The wrapper sources come in 8/12/16-bit
    variants and it is not obvious which are needed:

    - The 8-bit ones are the library.
    - **The 12-bit ones are mandatory**, because `jcinit.c` dispatches on `data_precision` with *no*
      preprocessor guard around its `<= 12` branch.
    - **The 16-bit ones are mandatory too**, and the reason is not the encoder: `jcinit.c`'s 16-bit branch
      *is* guarded by `C_LOSSLESS_SUPPORTED`, which is undefined, so the first attempt omitted them — and the
      link failed on `j16init_color_deconverter` from **`jdmaster.c`**, the decoder. Reading the decoder's
      dispatch, not the encoder's, is what settles the list.
    - The `wrapper/*.c` files `#include "../<name>.c"` for the real implementation, so those sources must be
      present even though they are not compiled directly. Deleting them as "unused" fails with
      `fatal error: '../jccolor.c' file not found`.
    - `platform/` must be a **PUBLIC** include directory: `jpeglib.h` includes `jconfig.h` from there, so
      every consumer — including the JNI bridge — needs it. `PRIVATE` fails inside `jpeglib.h`, naming
      neither the directory nor the target.

    **SIMD is off, deliberately.** It is NASM assembly for x86 and hand-written NEON for arm64, and wiring it
    is a separate change from vendoring. The C paths are bit-exact with the assembly ones — upstream's test
    suite requires that — so what is lost is speed, not correctness.

18. **The licence gap the build gates cannot see, and why it nearly shipped.**

    `licensee` reads the **Gradle dependency graph**; `checkFossClasspath` reads the **runtime classpath**. A
    vendored C library compiled by CMake has neither, so **both gates pass whether or not its attribution is
    present.** libjpeg-turbo's IJG licence requires the notice because this app links it statically, so this
    was a real compliance gap with no build failure attached — and the Licences screen, generated from
    `licensee`'s report, did not list it.

    Fixed by making the bundle generation reproducible rather than hand-refreshed:
    `tools/licenses/vendored.json` is the committed record of vendored dependencies, and
    `tools/licenses/generate-licenses.ps1` appends it to licensee's output.

    **Proven by corrupting the bundle and regenerating it byte-for-byte**, because a generator nobody runs is
    the same failure this file keeps recording. The bundle went from 240 to **241 entries**, and the Licences
    screenshot test now renders the libjpeg-turbo row so the path is visible rather than assumed.

    `tools/` is now `konsist/`, `eval/`, `licenses/` and the four one-shot ktlint scripts.

19. **1.1-24 — the two remaining acceptance tests, and the reason neither could be written before.**

    **FR-LIB-005** (`feature/document/impl: DocumentDetailsTest`, 5 tests) and **FR-UX-005**
    (`core/domain: UndoContractTest`, 9 tests) are green in the host lane. Together with 1.1-13's device
    tests, that closes the acceptance half of 1.1. Both were blocked on the same thing, and it was not the
    assertions:

    **`DocumentRepository` was untestable off a device.** `sqlite-bundled` ships no host-JVM native
    library, so opening the database under Robolectric fails with `UnsatisfiedLinkError: no sqliteJni`
    (1.1-15, confirmed twice). The new `core/testing: FakeDocumentStore` is the way through: it keeps the
    rows in memory and **enforces the two constraints `Entities.kt` declares** — the unique
    `(documentId, pageIndex)` index and the page→document `CASCADE`. That is what makes it worth having
    rather than a call recorder: the repository's undo decides "delete the pages, resequence the survivors,
    then put the removed page back at its old index", and a fake without the index would confirm a sequence
    a device rejects.

    **It is three DAOs, not one class, and Kotlin forced that.** `DocumentDao` and `PageDao` both declare
    `delete(String)` and `observeById(String)` with different return types, and `PageDao` and `VersionDao`
    both declare `forDocument(String)`. One class implementing two of them is `CONFLICTING_OVERLOADS`.

    **A fixture that has never been watched failing is the failure mode this file keeps recording, so it was
    watched.** With the unique-index check commented out of `FakeDocumentStore`, **every test still passed** —
    the repository's undo is correct, so it never produces a collision for the fake to catch. The constraint
    is therefore a guard against a *future* regression rather than something today's code exercises, and
    `the fake store refuses a page index collision` now fires it on purpose. Without that test the honest
    description of this fixture would be "a fake that might be enforcing nothing".

    **Four things the device lane and the existing tests could not have told us:**

    1. **`--add-exports`, not `--add-opens`, is what Robolectric 4.17 needs on JDK 24.** 1.1-24 is the first
       test in this repository to run at the module's real `compileSdk`; every earlier Robolectric test pins
       `@Config(sdk = [O])`. That matters because `AndroidTestEnvironment.setUpApplicationState` reaches
       `ApplicationSharedMemory.create()` **only at API 34 and above**, and that call needs
       `jdk.internal.access` *exported*. `opens` on a package does not grant it: they are different flags, and
       all 23 lines added by 1.1-02 were `opens`. The failure reads
       `Failed to interact with raw FileDescriptor internals; perhaps JRE has changed?`, which looks like a
       JDK-version problem and is a missing flag. Added as the first line of `ROBOLECTRIC_JVM_ARGS`, with the
       diagnosis in its KDoc.
    2. **JUnit constructs the test class before it runs the `@Rule`s.** Reading `TemporaryFileStoreRule.store`
       from a field initialiser fails every test in a class with
       `UninitializedPropertyAccessException: lateinit property root has not been initialized` — naming the
       rule and not the ordering. `DocumentRepository` is therefore built in a `by lazy`.
    3. **`stateIn(…, WhileSubscribed)` collects nothing until something subscribes.** A test that calls
       `onAction` and reads `state.value` gets `DocumentUiState()` — `document = null`, `detailsVisible =
       false` — however well the ViewModel works. The first version of `DocumentDetailsTest` did exactly that
       and produced four failures whose messages all described the ViewModel as broken when the test was. The
       fix is one collector in `backgroundScope`, and it is documented at the helper.
    4. **`pageCount` is a denormalised column, not a live count.** `DocumentDao.refreshCounters` maintains it
       with a correlated subquery, and it is called from `addPage`/`deletePage(s)`/`reinsertPage`/
       `duplicatePage` — so a test that seeds page rows straight into the table sees `0`. That is a real rule
       for later phases rather than a test artefact: **a page written directly to the table is invisible to
       the details sheet and the document grid.**

    **One more Kotlin fact worth keeping, because it cost a debugging round.** `hasMethodNamed` used an exact
    name match and reported six of seven `DocumentActions` methods as missing. Kotlin **mangles the JVM name
    of any function that takes a value class** — `deletePages(List<PageId>)` is emitted as
    `deletePages-EQgToX8(List, Continuation)`, `purge(DocumentId)` as `purge-jfO-6xg`. Only `purgeExpired`
    matched, because its parameters are plain types. The prefix is the stable part. Any future reflection over
    this codebase hits the same thing.

20. **1.1-11 — the screenshot lane was photographing debug overlays, and the gate could not tell.**

    This is the most serious finding in the phase, and the one to read first. **Every screenshot baseline in
    this repository was a Robolectric accessibility overlay, not the app.** They were coloured rectangles
    labelled `Node at (l=20.0, t=12.0, r=28.0, h=44.0)px / Text = [Library]`, 1169×1313, drawn in the theme's
    palette — which is why nobody looked twice. `verifyRoborazzi` passed. The perturbation check that was
    supposed to prove the lane worked also passed, because **a perturbed overlay differs from another overlay
    just as reliably as a perturbed render does.** 126 images, 36 + 54 + 36, none of them the UI.

    **The cause is one missing annotation.** Robolectric does not render unless the test class carries
    `@GraphicsMode(GraphicsMode.Mode.NATIVE)`; without it there is no canvas, and Compose draws its semantics
    tree instead. It is documented in Roborazzi's own setup instructions and in Robolectric's. All four
    existing classes were missing it, and two of the four were copied from a third during 1.1-11 — which is
    exactly how it would happen again.

    **The fix, verified by eye and not by a green build:** the annotation on all five classes, every baseline
    re-recorded, and each inspected as an image. The library's list, the settings sections and the design
    gallery now show real screens at 320×470 with the right Saffron, paper and ink.

    **A second silent defect sat underneath the first.** Baselines under `src/test/screenshots` are not
    declared inputs of the `Test` task, and Roborazzi drives verification *through* that task — so once Gradle
    considered `testDebugUnitTest` up to date, the comparison was skipped and `verifyRoborazziDebug` reported
    **BUILD SUCCESSFUL in 16 s against a deliberately corrupted baseline**. Only `--rerun-tasks` revealed it.
    Fixed in `openscanner.quality` by declaring the baseline tree an optional input of every `Test` task, which
    re-runs the suite when a baseline changes and leaves other modules' caching alone. Proven the same way: the
    same perturbation now fails a plain `verifyRoborazziDebug`.

    **A third guard, so the first defect cannot come back.** `tools/konsist: ScreenshotLaneTest` fails any
    `*ScreenshotTest` without `@GraphicsMode(GraphicsMode.Mode.NATIVE)`, and was proven to fail by removing the
    annotation from `SearchScreenshotTest` — it named the file and the reason. It carries the same
    non-emptiness assertion the other Konsist rules needed, and that assertion earned its place immediately:
    the rule first swept **zero** files because Konsist's `KoFile.name` has **no file extension**
    (`SearchScreenshotTest`, not `SearchScreenshotTest.kt`), so `endsWith("ScreenshotTest.kt")` matched
    nothing while looking entirely correct.

    **The five-screen blocker is gone, and all five screens are now covered.** The earlier note said no test
    could use a real `DocumentRepository` because `sqlite-bundled` ships no host-JVM native library.
    `FakeDocumentStore` (item 19) is the seam, and every remaining screen is photographed over it or over a
    seam of its own — **324 baselines across seven screens, all compared in one `--rerun-tasks` pass, 0
    failures**:

    | Screen | Module | States | Baselines |
    |---|---|---|---|
    | design gallery | `app` | 1 | 18 |
    | library | `feature/library/impl` | empty, list, trash chip, draft recovery | 72 |
    | document | `feature/document/impl` | with pages, empty | 36 |
    | review | `feature/editor/impl` | editor | 18 |
    | share | `feature/sendto/impl` | sheet | 18 |
    | camera | `feature/camera/impl` | chrome, unavailable | 36 |
    | settings, licences, search | `feature/settings/impl`, `feature/search/impl` | sections/empty, list/empty, three search states | 126 |

    **Four things each of those needed, and each is a pattern for the next screen:**

    - **The camera's permission has to be granted**, or `CameraScreen` draws its permission card and nothing
      else. The first run of that test produced **byte-identical images for both of its states** — a
      duplicated baseline, which is worse than a missing one because `verifyRoborazzi` compares each against
      itself and passes. `grantCameraPermission()` is now called by every state.
    - **A `Test` dependency on `capture:*` is refused by `checkModuleGraph`**, correctly: a `feature-impl`
      may not depend on a `capture` module (ADR-0014). The camera test was reaching for
      `capture:document`'s mode and now uses a local `ConfigOnlyCaptureMode`, which is also the better test —
      the camera core is supposed to work with *any* registered mode.
    - **The review editor needs a render, and a cached one is the honest way to give it one.**
      `PageRenderer.render` checks the cache before it touches the pipeline, and `renderKey(page, recipe)` is
      public and deterministic — so the test computes the exact path the renderer will look for and writes a
      real PNG there. The `RenderPipeline` is empty and **never runs**, which is why stubbing it would have
      been describing a code path the screenshot does not exercise.
    - **A screen that builds its own ViewModel cannot be handed a state**, so the tests seed a
      `FakeDocumentStore` and let the screen read it. `runBlocking` covers the seeding, because the repository
      writes on its IO dispatcher and a JUnit test body is not a coroutine.

    **One asymmetry worth knowing before the next person reads these images.** `light_reduced_*` and
    `light_full_*` are **byte-identical for the document and review screens** — `GlassTier` does not reach
    them, because neither draws a glass surface. That is information, not a duplicate to remove: an
    assertion that they differ would have to be special-cased per screen, and the day a glass surface is
    added there, the two diverge and the baseline records it. The library's tiers *do* differ, which is what
    "the tier reaches the screen" looks like.

    **The rule for the next person: a screenshot lane is not proven by a green verification task.** Both
    halves of this lane were mechanically correct — images were written, differences were detected — and the
    images were of the wrong thing. It was found by opening one, which is the only check that would have
    caught it.

### 2c. Exit checklist
**Where each item actually stands**, because three of the four are now done and the fourth is partly done for a
reason rather than by omission:

- **A fresh clone builds and checks green with only JDK 24 installed.** *Not tested as a fresh clone*, but every
  other part holds: JDK 24 is the only JDK on this machine (1.1-01), the foojay resolver is gone from both
  settings files, and `verifyAll` passes. A fresh clone would additionally prove the wrapper and the
  verification metadata are complete, which is worth doing once before the first release.
- **`./gradlew verifyAll` and the local emulator lane pass.** *Done.* `verifyAll` was run for real rather than
  dry-run (it had only ever been dry-run until round 41) and the device lane passes on `OpenScanner_API36`.
- **The grep finds nothing.** *Done.* The only remaining hit is a KDoc sentence in `ShellEntries.kt` that
  *documents* the deletion of `PendingScreen` — a comment, not code. Worth keeping: it tells the next reader why
  the file has a gap where a route used to be.
- **D2 resolved and recorded.** *Resolved, and four fifths delivered.* Metro works on Kotlin 2.4.20 / JDK 24, the
  convention plugin and `AppGraph` are in, all eight installers contribute themselves, and `WorkerRegistry` reads
  through the graph. **`metrox-viewmodel` remains, and §2b item 9 now scopes it** — it is the one part that is a
  session of its own rather than a tail-end change. D2's own wording was "if it works, replace `AppContainer` and
  `ShellContributions` with a Metro graph and `@ContributesIntoSet` contributions", and that is done; what is
  left is the ViewModel half ADR-0008 names.

---

## 2d. Phase 1.2: Quiet glass

**1.2-01 Mona Sans — done, verified by eye.** The app now renders in Mona Sans rather than the platform
font, and the screenshots are the evidence: the wide-cut geometric forms are unmistakable in a re-recorded
baseline.

| | |
|---|---|
| **File** | `core/designsystem/src/main/res/font/mona_sans_variable.ttf` — **756 KB** |
| **Source** | Mona Sans **v2.0.27**, `MonaSansVF[wdth,opsz,wght].ttf`, SHA-256 `a9512755…d066ec` **verified against the GitHub release digest** on download |
| **Licence** | OFL-1.1 · `third_party/mona-sans/OFL.txt` vendored · listed in `tools/licenses/vendored.json`, so the Licences screen renders it |
| **Axes** | `wdth` 75–125 (default 100) · `wght` 200–900 · `opsz` 0–100 — **read from the `fvar` table, not assumed** |

**It had to be the three-axis build, and that is the one decision worth recording.** The plan asks for a wide
cut through `FontVariation` at `wdth ≈ 120`. Mona Sans publishes four variable variants: the 340 KB
`[opsz,wght]` has **no width axis at all**, and the dedicated `-Expanded` static is a separate file that loses
weight interpolation. Only `[wdth,opsz,wght]` can express "wide cut for titles, normal width for UI" from one
resource — so the 416 KB difference between the two candidates buys the feature rather than convenience.

**Titles get the wide cut through a second `FontFamily`, not a per-style override.** `TypeTokens.titleFamily`
bakes `FontVariation.width(120f)` into the family and `materialTypography` applies it to the six display and
headline roles; body, label and title roles keep the default width. `tabular()` is a `TextStyle` extension
rather than a family, because `tnum` is an OpenType **feature** and not an axis — the family already carries
the glyphs, and applying it to all type would make prose worse.

**All 324 baselines were re-recorded and every one verifies.** `checkModuleGraph`, `ktlintCheck`,
`spdxCheck`, the Konsist rules, `:app:licensee` and `checkFossClasspath` (503 components, none proprietary)
are all green. **The exit checklist's "Mona Sans and the paper textures ship" is half met.**

**The remaining 1.2 tasks**, in the order they depend on each other: 1.2-02 paper textures and
1.2-03's token audit are the other half of "type, paper and tokens" and are the prerequisites for 1.2-06/
1.2-07 (screens to their artboards), because a fidelity comparison against an artboard is meaningless until
the palette and the paper are right. 1.2-04's motion vocabulary and 1.2-05's reduce-motion work are
independent of both. 1.2-08's `designFidelity` task needs the artboard renderer (`check.js` plus a headless
browser) and 1.2-09's gallery needs the motion pieces to display.

---

### 1.2-02 Paper textures — done, and the interesting part was a mistake

**The app's background is now paper**, and the mistake that got it there is worth more than the asset.

| | |
|---|---|
| **Files** | `res/drawable-nodpi/os_core_designsystem_paper_{dark,light}.webp` — 256×256 lossless WebP, **6 KB and 29 KB** |
| **Generator** | `tools/design/paper-textures/generate_textures.py`, with a `--verify` mode that measures seam continuity *and* grain amplitude |
| **Tiles** | dark: warm graphite `#131110`–`#1A1817` · light: warm off-white `#ECE7DC`–`#F6F2EA` |
| **Seams** | seam diff 0.6/0.5 against an interior 0.3/0.3 — indistinguishable, by construction |

**The first version put the grain in the tile's alpha channel over a flat tint, and it rendered as nothing.**
The mean alpha came out at 12/255; drawing that with `drawImage(alpha = 0.05f)` composites about **0.2 %** of
anything, which is below the 1/255 quantisation of the surface underneath. It passed a seam check handsomely
and was invisible — the worst pair of properties an asset can have, and the same failure shape as the
screenshot lane's overlays in 1.1-11.

**It was caught by measuring, not by looking.** A stdev of 0.267 luminance units over a supposedly textured
region is not something an eye resolves in a 320×470 baseline, so the check that found it was a stdev over a
sampled patch — and then an exaggerated alpha (0.60) to confirm the layer was drawing at all before blaming the
numbers. **The tiles are now opaque and carry the variation in their colour**, so drawing one at full opacity
*is* the paper; `textureAlpha` is 1, which is a real number rather than a knob turned to hide a bug. That also
means a theme changes its paper by choosing a different tile rather than by changing an opacity — which is what
lets the frosted tier keep the texture (ADR-0011) with no per-tier multiplier.

**Two design decisions inside it:**

- **`textureRes` is an `@DrawableRes Int?`, not the asset *name* the token held.** The string form would need
  `Resources.getIdentifier` at runtime — lint flags it (`DiscouragedApi`), it fails *silently* by returning 0
  for a typo, and R8 cannot see it.
- **Tiling is manual**, because Compose has no repeat mode for a plain bitmap draw: `ContentScale`/`TileMode`
  belong to painters and `DrawScope.drawImage` takes source and destination rects. The alternative was an AGSL
  program to repeat a static 256-pixel square.

**`PaperSurface` wraps the shell and the screenshot rule**, so the real app and every baseline share one
substrate. Putting it in the screenshot wrapper rather than in each test is deliberate: at 0.63 stdev the grain
is exactly the kind of difference nobody catches in a baseline review, so the wrapper is what stops a future
screen from being photographed on a background the user never sees. `lint`'s `ResourceName` rule then required
the module's `resourcePrefix` on the tiles, which is what stops two modules' `paper_dark` colliding in the
merged APK.

---

### 1.2-03 Token audit — eight differences, all in the secondary roles

**The audit was done by reading the board's own custom properties out of `DesignSystem.dc.html` and comparing
them value by value**, rather than by eye, because that is the only version of "every difference" that can be
claimed. `--paper`, `--ink`, `--ink2`, `--ink3`, `--hair`, `--field`, `--card`, `--acc`, `--accink`, `--rim`
and `--scrim` are all in that file's first two rule blocks.

| Role | Board | Was | |
|---|---|---|---|
| dark `inkMuted` | ink @ **0.80** | ink @ 0.72 | fixed |
| dark `inkFaint` | ink @ **0.58** | ink @ 0.48 | fixed |
| dark `onAccent` | **#2A1A00** | #231A08 | fixed |
| dark `outline` | white @ **0.09** | ink @ 0.14 | fixed |
| dark `rim` | white @ **0.11** | white @ 0.20, warm | fixed |
| light `inkMuted` | **#4B4234** | ink @ 0.70 | fixed |
| light `inkFaint` | **#6B6152** | ink @ 0.46 | fixed |
| light `onAccent` | **#FFFFFF** | #FFF8EC | fixed |

Plus light `outline` (board: ink @ 0.10, was 0.14), and **two roles the board names and the code did not have
at all**: `--field` and `--card`, added to `ColorTokens` because an input is *recessed* where a card is
*raised*, and the board draws them in opposite directions in both themes. Reusing `surface` or `surfaceRaised`
for either would have made the search field read as a card.

**The pattern is the finding.** The accent values were right, the paper was right, and everything that was
wrong was a *secondary* role — the values nobody re-checks because the two that define the brand are correct.
That is also why the light theme's difference matters most: `#4B4234` over warm paper and `#221C14` at 70 % are
visibly different colours, and the board's is the one that was signed off.

**`ContrastTest` is the test the plan asks for**, and it is arithmetic rather than a screenshot for a reason:
a screenshot can show that one string at one size is legible and cannot show that a colour *pairing* is, which
is what a token change actually affects. Five tests, all green: body text ≥ 4.5:1 on every surface it is drawn
on (including `card` and `field` composited over the background), the accent as text and as a fill, the three
status colours, glass text at **every tier** (with `onGlassMuted` held to 3:1 as a secondary role, stated
rather than skipped), and a guard that the eight audited values still hold the board's numbers.

**The audit's guard is the part worth keeping.** A future "tidy" that rounds `0.80` to `0.8` or flattens
`#4B4234` back to an alpha fails there, and the failure message says the value is the *board's* — so a diff in
that test reads as "re-read the board" rather than as "adjust the number".

---

### 1.2-04 and 1.2-05 Motion — eleven pieces, and a flag that replaced a proxy

**All eleven pieces exist**, in `core/designsystem/.../motion/`: `riseIn`, `pressScale`, `settle`, `fadeIn`,
`fanOnPress`, `processingShimmer`, `developSweep`, `RollingNumber`, `highlighterSweep`, `OsSpringSwitch`,
`detectionLight`, `CaptureFlash`, `rememberFlyToTrayProgress`, `rememberAutoCaptureProgress` and
`AutoCaptureRing`. Each reads `OsTheme.motion` and gates on one flag. **Wiring them into screens is 1.2-06 and
1.2-07**, which is where they get call sites; building the vocabulary is what this task was.

**`MotionTokens.animationsEnabled` replaced `decorativeMotionEnabled()`, which computed `scrimMillis > 0`.** That
is a duration standing in for a different question: true today, and silently *false* for any theme that zeroed a
scrim duration for its own reasons. A motion state inferred from a duration is a motion state that a typography
change can break, so the flag now says what it means and `motionEnabled()` reads the same one — one answer to
"is motion on" in the app.

**The reduce-motion tests measure pixels, against a plain `Box` as the control.** The plan asks for "the first
frame equals its resting screenshot", and the obvious implementation — capture two images and compare — is
*weaker than it looks*: a screenshot shows where a thing ended up, not how it got there, so a piece that
animated over 40 ms and one that never moved produce the same final frame. `ReduceMotionTest` instead renders a
red square and measures **which row it starts on**, with `Modifier`-less as the definition of rest. Seven tests,
all green.

**Three of them are worth naming because the first drafts were wrong:**

1. **`riseIn`'s control was mislabelled.** The first version compared the reduce-motion case against the
   *motion-on* case and asserted they were equal — which passes for a piece that never moved, i.e. it proved
   nothing. The control is now the same square with no motion modifier at all.
2. **A pixel test cannot see a delay**, so the stagger's arithmetic was extracted to
   `riseInDelayMillis(index, staggerMillis)` and tested directly. That is also where the cap lives: without it a
   hundred-row list staggers for four and a half seconds, which reads as a hang rather than as an entrance.
3. **One control had to be deleted rather than fixed.** The attempt to measure `riseIn` mid-animation with the
   test clock stopped was not reliable under Robolectric, and a flaky assertion is worse than a missing one, so
   it was removed and the remaining test strengthened with a `waitForIdle` *after* the piece appears — which is
   what catches an implementation that animates.

**Two deliberate omissions, both stated in code rather than left to be discovered:**

- **`OsSpringSwitch` wraps Material's `Switch`, and its thumb travels on Material's own spec.** `Switch` takes
  no `animationSpec`, so the spring cannot be injected. The colours come from the theme and the control's
  *state* is correct under reduce motion, which is what a switch communicates. A hand-drawn track would have
  traded the 48 dp target, the ripple, the `ToggleableState` semantics TalkBack reads and the RTL mirroring for
  an animation nobody asked to keep.
- **The countdown ring returns `null` under reduce motion rather than freezing at 100 %.** A ring is a timer
  *made visible*, so it is exactly what the setting removes — and **the shutter still fires**, because
  `autoCaptureMillis` remains the authority on when. A frozen ring would say "about to fire" for ever.

---

### 1.2-06 Library to its artboard — and one decision the owner should look at

**Four changes, one of which is a visual judgement rather than a mechanical fix.**

1. **The resume card is glass.** It was a flat `accentSoft` fill, which was wrong twice over: the board lists
   the resume card among the four *floating* surfaces (dock, Scan orb, resume card, camera controls) that
   everything else sits flat beneath, and a flat accent panel was a second Saffron thing on a screen allowed
   one.
2. **`riseIn` is keyed on the document's position, not the lazy list's index.** `items` hands back the position
   within the *visible* range, so a scrolled list would have restarted the stagger at zero and the rows below
   the fold would have arrived a second time.
3. **The page stack's real sheets spread on press.** The first attempt used `Modifier.fanOnPress` — translucent
   rectangles painted over the thumbnail — which `PageStackThumbnail` would have contradicted, because it draws
   *actual* sheets whose geometry is already a fan. That overlay was deleted rather than left as an unused
   alternative, and the spread now lives on the component, driven by the row's own `InteractionSource` so the
   fan and the row's press scale read the same press.
4. **The empty state's "Scan a document" button is now ink, not Saffron — and this is the one to review.** The
   board's rule for this screen is *"Saffron used only on the orb"*, and the empty state's own copy already
   points at that orb. So the rule was honoured rather than bent: `OsPrimaryButton` gained a `ButtonTone`, the
   library asks for `INK`, and screens with no orb of their own (dialogs, sheets, the review editor) keep
   `ACCENT`. **If the owner would rather have a Saffron empty-state button, dropping the `tone` argument
   restores it** — it is one line, and the reasoning is recorded so the choice is visible rather than implicit.

**A latent bug fixed on the way:** `OsPrimaryButton`'s press scale was hard-coded to a constant, so the most
noticeable motion on the library screen — a button springing — ignored reduce motion entirely. It now reads
`OsTheme.motion` like every other piece.

---

### 1.2-07 Settings — two new sections, and a test that claimed to exist

**Settings → Scanning** (from `feature:camera:impl`) and **Settings → Text recognition** (from
`feature:document:impl`). Each is contributed by the module that owns the behaviour its rows control, which is
the ADR-0014 seam working: `app` names both sections and neither feature names the other.

Two new schemas in `core:datastore`, `ScanningSettings` and `RecognitionSettings`, each with a default for
every field — which is what makes the sections *safe* to add rather than merely additive. A user who never opens
Settings gets exactly the app they had, and a file written by an older build deserialises into the defaults
instead of failing.

**`RecognitionSettings.languageTags` is an empty list meaning "follow the phone", not an empty list meaning
"none".** The board's row reads *"From your phone: English"* with a count of 1, and that is a real state rather
than a placeholder — so pre-filling `["en"]` would have frozen the device's language at the moment the section
was first opened, and a user who later switched their phone to German would keep recognising English with no
indication why. The section renders the device's own language and says that is what it is doing.

**Then the interesting part: the screenshot lane could not see any of it.**

`SettingsScreenshotTest` photographs the screen with **stub sections**, deliberately — a screenshot pins the
screen's *layout*, and real sections would make the baseline churn on unrelated wording. Its KDoc said the real
list was covered by "`SettingsSectionsPlaceholderTest` below". **That class did not exist.** The comment named a
test that was never written, in the one place a reader would have trusted it, and so *nothing rendered the app's
real Settings sections* — a claim that was false rather than merely incomplete.

It matters much more now than it did. Both new sections build their own ViewModel through `osViewModel`, and a
ViewModel whose dependencies Metro cannot resolve throws `MissingBinding` **when the section renders** — which
is when the user scrolls to it. A screenshot of the top of Settings never sees it, and the build stays green
either way.

So `SettingsSectionsTest` now exists, in `app` because that is the only module allowed to see both
`settingsSectionsOf` and every `feature:*:impl`. Three tests: the five sections the board lists are present; the
orders are distinct and sort to the board's own sequence (10, 100, 150, 210, 900 — the shell owns 0–99); and
**every section renders its content through the real ViewModel factory**, which is the assertion that would have
caught a `MissingBinding`.

**Its first run failed**, and the failure was worth having: `No OsTheme provided`. That was a defect in the new
test rather than in the sections — `LocalOsTheme` is a `staticCompositionLocalOf` that throws rather than
defaulting, and the screenshot lane gets a theme from `OsScreenshotRule` where this test had to supply one.

**One duplication, made safe rather than left silent.** The auto-capture window is 3.2 s in `core:designsystem`
(the ring's animation) and 3.2 s in `core:datastore` (the row's number), because the theme may not depend on a
settings schema. `ViewModelFactoryTest` asserts the two constants are equal, so a change to one cannot make the
ring count down over a window the Settings screen describes differently.

**Two rows the board draws are deliberately absent, and the reason is the same for both:** the board shows
*Torch memory* and the *default filter*, and both exist in `ScanningSettings` — but neither has a **reader** yet.
The torch is re-read on every camera start and nothing consults `rememberTorch`; the filter is applied by
`DocumentCaptureMode` from its own registry value. **A settings row that writes a value nothing reads is a worse
lie than a missing row**, because it looks like it worked. They arrive with their readers in 1.4-12 and 1.4-17.
The same reasoning leaves the board's *Page size* row out: it belongs to the export presets, which is Phase 11.

---

### 1.2-09 Design gallery — a motion section, and the tokens the audit had added

**A `Motion` section, and the reasoning for why a gallery needs one at all.** Every other section shows a
*state*, and a state can be reviewed in a screenshot. Motion is the one part of the design system whose entire
subject is the transition, and the screenshot lane photographs a single instant of it — which is to say, none of
it. So this section exists to be **looked at on a device**: `riseIn`, `settle`, `PageStackThumbnail`'s press fan,
`processingShimmer` and `developSweep`, each with a replay control where one is meaningful.

**`key(...)` is what makes replay work, and it is a composable rather than a modifier.** My first version wrote
`Modifier.key(riseKey)`, which does not compile — and the distinction is the whole mechanism: `key(...)`
*replaces the subtree* when its argument changes, which is what restarts the piece's `Animatable`. Re-setting a
value under the same key would leave the effect running and the replay would appear to do nothing.

**The two pieces with no replay chip pass `null` rather than showing a dead control.** A shimmer runs for as long
as it is mounted and the page stack responds to a press, so neither has a "replay" — and **a control that appears
to act and does not is worse than no control**.

**`field` and `card` were missing from the token gallery**, which is how the 1.2-03 audit's two new roles would
have stayed invisible to a reviewer. They are drawn **composited over the background** rather than as raw values,
because both are low-alpha washes and a swatch of 5 % white on a black card shows nothing at all — the same shape
as the paper-texture bug, where an asset that measured correctly rendered as nothing. The gallery now shows what
a token looks like *in use*.

**The "move literals to strings" item was already largely true, and the exceptions are deliberate.** The gallery's
prose is all in `strings.xml`; what remains hard-coded is the **type-scale labels** (`displayLarge`,
`AppType.metadata`) and the **colour token names** (`inkMuted`, `onGlass`). Those are not user-facing copy — they
are the *identifiers* the design board uses, and the gallery's documented purpose is to be compared side by side
with that board. Translating `displayLarge` into a word would make the board unusable as a reference, so they stay
as they are, and that is recorded here rather than discovered later as an oversight.

---

### 1.2-08 The fidelity report — and the mismatch it found on its first run

`./gradlew designFidelity` renders all **13 artboards** (7 screens, 6 of them with a light variant) and builds
`build/design-fidelity/index.html`: every artboard beside the **324** Roborazzi baselines for the same screen,
grouped by theme, glass tier and RTL. Reviewed by eye, as the plan says — font rasterisation differs between
Chrome and Android, so a diff would be dominated by type and would say nothing about layout, colour or glass.

**The whole thing runs on tools already on the machine: no dependency was added.** The prototype's own
`generator/check.js` expands the `.dc.html` templates with Node, and Chrome's `--headless --screenshot`
rasterises them. Puppeteer or Playwright would each have meant a Node dependency tree downloaded at build time,
which is precisely what the supply-chain gates (1.1-09, `checkFossClasspath`, the verification metadata) exist to
keep out. So the task **finds** its tools or says so: `onlyIf` skips it with a message naming what was missing,
because a developer with no browser cannot fix that by editing the repository and a hard failure would make
`check` unpassable for them — which is how a gate gets commented out. It is deliberately **not** in `check` or
`verifyAll`: it is a review artefact, and a report regenerated on every build would either be committed and go
stale or slow every build down.

**It found a real mismatch within minutes of first running, which is the entire point of building it.** The
`SettingsLight` render showed the board drawing **one `Scanning` card with a divider between rows**, while the
section I had written invented two nested sub-headings, `Capture` and `Timing`. Tidier, arguably — and not the
board. The section was rewritten to one card and the sub-headings deleted. **That is a defect no gate in this
repository could have caught**: lint cannot see layout, a screenshot baseline pins whatever was written, and the
tests all passed. It took the artboard next to the screen.

**Three implementation notes worth keeping:**

- **`tasks.create` rather than `tasks.register`.** The Kotlin DSL's generated `TaskContainer` accessor
  (`register(name, Action<in Task>)`) **shadows** Kotlin's typed `register<T>` overload inside a precompiled
  script plugin, so `register<Exec>("designFidelity")` fails with "No type arguments expected" and
  `register("designFidelity", Exec::class.java)` hands back a `Task` with no `commandLine`. `create(name, type,
  action)` has no generated accessor.
- **The screenshot walk only descends into `src/test/screenshots`.** A plain recursive walk found **345** PNGs,
  because Roborazzi writes copies under `build/outputs/roborazzi` — a report that listed every screen twice, once
  from the baseline and once from its own output copy.
- **The report lists unmatched baselines rather than dropping them**, on the principle that a screenshot missing
  from the report is a screen nobody reviews.

**And it found a second defect, in the screenshot lane itself.** The `search_results` baseline was pinning the
**prompt** state — "Search your scans" under a filename that claims results. Two causes, stacked:

1. **`viewModelScope` runs on `Dispatchers.Main`, and nothing in the screenshot lane provides one.** So
   `onAction(SetQuery)` updated `state` synchronously (which is why the field showed the typed query) while the
   `init` block's collector — the thing that actually runs the search — never ran.
2. **The search sits behind `debounce(220)`, so even with a dispatcher installed the work needs virtual time
   advanced** before results arrive.

Both are fixed in the Search test, not in `OsScreenshotRule`: it is the **only** screenshot test that drives an
action after composition (verified by grepping `onAction(` across the lane), so installing a main dispatcher into
the shared rule would have changed how twenty other baselines settle in order to fix one. The test now installs
an `UnconfinedTestDispatcher` *before* `setContent` — the ordering is the fix, because the ViewModel is
constructed inside the composition — advances past the debounce, and **asserts the results actually arrived**.

**Three tests could have been lying and only one was, which is the useful lesson.** `search_prompt` was correct.
`searchNoResults` claimed to show "a query that ran and matched nothing" and was really a second copy of the
prompt. `searchWithResults` claimed to show results and showed the prompt. Both now assert their own
precondition, because **a screenshot test whose subject did not render is worse than no test — it looks like
coverage.**

**Then the Search screen itself, to its artboard.** Two differences the report made obvious and neither was
cosmetic:

- **The `All · Titles · Text` filter row was missing entirely.** It is UI state rather than a view-model action,
  because every result already carries `matchedInTitle` — making it a re-query would grow the provider a
  parameter that only changes how rows are displayed, and would cost a database round trip per filter tap. The
  honest consequence, recorded in the code: with a filter active the count says how many rows are *shown*, not
  how many matched.
- **The board groups by `In titles` / `In text` headings**, and it draws those headings **only when both kinds
  are present** — with a filter active only one kind can appear, so a heading would be a label on everything.

**`OsChip` gained `ChipTone`, because the board's selected filter is ink and not Saffron** — the same rule the
library's empty-state button follows. Refactoring it produced a **real regression that the baselines caught**:
collapsing the two tones' unselected label colour to one value turned the camera's `Grid` and `Close` chips from
`ink` to `inkMuted`, and three `cameraUnavailable` baselines failed on a two-token difference no reviewer would
have seen. The tones now differ in the unselected case as well, deliberately, and the camera baselines were left
untouched.

---

### 1.2-07 Document to its artboard — and a layout bug the baseline caught twice

**The board's metadata line replaced a bare "Page 1 of 6".** The old subtitle told the user where they were in
the *grid* and nothing about the document; the new one reads `6 pages · 0 KB · saved 5:14 PM · Page 1 of 6`,
composed of the parts that exist and **omitting rather than faking the ones that do not**. The board's `A4` is
not drawn: `Document` does not carry a paper size — that comes from the export preset at export time — and
showing one would be a guess about paper the app has not been told. A wrong metadata line is read as fact.

**The board's `Share / Edit / Copy text / Delete` bar now exists**, and getting it to fit took three attempts,
each failure visible in a baseline:

1. **Natural widths** pushed `Delete` off the right edge of a 320 dp screen — a destructive action the user
   cannot reach.
2. **Equal weights** squeezed the labels instead: `Edit` wrapped to `Edi/t`, `Delete` to `De/let/e`. All the
   letters present, and useless as a control.
3. **Two rows** — the three quiet actions above, the accent-filled `Share` full width below. That is the board's
   reading order with the line break moved: the accent stays the last thing before the dock, where a thumb is,
   and no label truncates at any width.

**`onEdit` carries the page id, and that is not incidental.** `EditorRoute` requires a `documentId` *and* a
`pageId`; the entry knows only the document, and passing `""` would have compiled. The screen is the one thing
that knows which page the user is looking at, so the callback receives it.

**Two omissions, both stated in the code.** The board's status chips (`Searchable text`, `English`) are **not
drawn**: `DocumentUiState` carries no recognition state until 1.8, and a chip claiming searchable text that
nothing has recognised is worse than no chip — the same rule the Settings sections follow for rows with no
reader. `Copy text` is drawn **disabled** rather than hidden, so the layout does not gain a gap the next phase
has to rediscover, and TalkBack reports it as unavailable rather than absent.

**One process note worth recording:** two files were corrupted mid-edit by a PowerShell string replacement that
wrote UTF-8 over content containing a form-feed character — `DocumentEntries.kt` came out unreadable, and the
`feature:editor:api` text in a comment was mangled. Both were rewritten from scratch. The `edit` tool does not
have this failure mode, and the replacements that silently did nothing (a `CRLF` mismatch) were the warning sign
that preceded it.

---

### 1.2-07 Share to its artboard — the Size row, and two chip rows that must not both be accent

**The board's `Size` row now exists**: `Original · Under 1 MB · Under 500 KB · Under 200 KB`, with `Original` as
a **chip rather than an absent value**. That is why the state stores `null` and renders it as `Original` — a chip
row with nothing selected reads as "not chosen yet", and the board's default is a real choice: keep the quality.
Setting a target clears the artifact, like the format and page-size controls already did, because **leaving a
stale estimate visible beside a new ceiling is how a user comes to believe a 1.9 MB file fits in 500 KB.**

**The estimate became a card with a bar, and the bar is only drawn when there is a ceiling.** A progress bar
against no limit has no denominator; drawing a full one beside `Original` would say "at the maximum" about a file
with no maximum. When there *is* a ceiling and the export misses it, the bar goes to `error` rather than simply
maxing out — a bar that stopped at full would look like it had just fitted.

**The two chip rows on one sheet use different tones, deliberately.** `Format` picks *what the file is* and its
selected chip takes the accent; `Size` is a ceiling the user is negotiating with themselves, so its selected chip
is ink. Two accent-filled rows on one sheet would leave neither of them meaning anything — which is the same
reasoning that produced `ChipTone` for Search's filters two commits earlier, now applied where the contrast is
visible on a single screen.

**A transient note for the record:** one `ktlintFormat` run died with a JVM `malloc` failure in `:capture:book`
(a native allocation failure, not a code fault). The immediate re-run was green and so was `verifyAll`; it is
recorded here so a future heap failure is not mistaken for a new defect.

---

## 3. The two root gates (1.1-07, 1.1-12)

Both live in `build-logic/src/main/kotlin/app/openscanner/buildlogic/ProjectGraph.kt`, registered from the
new `openscanner.root` precompiled script plugin that the root build file applies by id. They are in a
convention plugin rather than in `build.gradle.kts` because a build-logic function is not visible to the
root script: the classpath `includeBuild("build-logic")` provides goes to subprojects.

- **`checkModuleGraph`** reads every project dependency edge and applies `ModuleGraph.allowed`. Verified
  working: it reported exactly the violations that exist and nothing else.
- **`verifyAll`** depends on the four assemble variants (`foss`/`play` × debug/release) plus `check`,
  `checkModuleGraph`, `verifyRoborazzi`, `ktlintCheck`, `spdxCheck` and `checkFossClasspath`. The last four
  do not exist yet and are resolved by name, so the gate grows as those tasks land — which is what the
  plan means by "plus the interop tasks once they exist". Verified: `--dry-run` resolves 4,092 tasks.

### The engine-family finding, and how it was resolved

`checkModuleGraph`'s first real run reported four edges. One was genuine:

```
:engine:ocr:api must not depend on :engine:pdf:api
```

`engine/ocr/api/…/PdfTextLayer.kt` built `PdfWord` values, a type owned by `engine:pdf:api`, so the OCR
contract depended on the PDF engine to describe its own output. Resolved by moving the conversion to where
it belongs: `PdfTextLayer.kt` and `PdfTextLayerTest.kt` now live in `engine/pdf/api` (the test moved out of
`OcrDocumentCodecTest`), and the dependency runs `engine:pdf:api → engine:ocr:api`. The writer is what needs
text; OCR must not have to know a PDF exists.

The other three were the rule being too blunt, and the rule was corrected rather than the code:

- `engine:pdf:mupdf → engine:pdf:api` and `engine:imaging:native → engine:imaging:api` are an engine
  *implementing* its own family's `api`. That is the seam working as designed.
- The remaining question was whether one engine family may reach another at all. It must: the PDF text
  layer converts OCR output. So the invariant is not prohibition but **direction**, now written down as
  `ModuleGraph.ENGINE_FAMILY_ORDER = [ocr, imaging, pdf]` — a higher family may depend on a lower one and
  never the reverse, which also makes a cycle between two engines impossible.

The `PdfTextLayer.overlapOf` defect the plan names in 1.8-13 (it compares the word's height with itself, so
it is always 1) was carried across **unchanged**, with a KDoc note saying so, because this change was a move
and nothing else. 1.8-13 fixes it and the test beside it asserts the corrected number.

---

## 4. Environment facts

| | |
|---|---|
| JDK | 24.0.2 (`C:\Program Files\Java\jdk-24`) — the only one installed |
| Gradle | 9.8.0 through the wrapper; `GRADLE_USER_HOME=D:\Gradle` |
| Android SDK | `B:\AndroidSDK\Sdk` |
| AVD | `Rekindle_API36` (API 36 google_apis_playstore x86_64). No API 26/30/35 image is installed. |
| NDK | 25.1.8937393, 26.3.11579264, 27.0.12077973, **28.2.13676358** — 1.1-21 is unblocked |
| CMake | 3.22.1 |
| Network | available (Maven Central, Google Maven, GitHub all reachable) |
| AVD | `OpenScanner_API36` (created in round 41) **and** `Rekindle_API36`. **Use `OpenScanner_API36`**: `Rekindle_API36`'s persisted state defeats ddmlib's property fetch and fails the device lane — see §2b item 14. |
| platform-tools | `adb` works; `google_apis_playstore_ps16k` is installed but `avdmanager` rejects it as *"Package path is not valid"*, so no AVD can use the 16 KB-page image. |

**Both environment gaps are now closed.** NDK 28.2.13676358 is installed (it was one `sdkmanager` command),
and a freshly created AVD runs the device lane reliably. Neither needed a code change, and both had been
recorded as owner actions — which is a reminder that "blocked on the environment" deserves a second look
before it is written down as a blocker.

The only remaining gap is the AVD/image mismatch with the plan, which names API 26/30/35: only API 36 images
are installed, so `connectedDebugAndroidTest` runs against 36.

---

## 5. How to verify

```powershell
# Every host-side gate the plan requires (1.1-12)
.\gradlew.bat verifyAll --console=plain

# The host test lane on its own
.\gradlew.bat check --console=plain --continue

# The module graph on its own (1.1-07)
.\gradlew.bat checkModuleGraph --console=plain

# One module's host tests
.\gradlew.bat :core:testing:testDebugUnitTest --console=plain

# Lint, no baseline
.\gradlew.bat :app:lintFossDebug --console=plain

# The device lane — and CHECK FOR THE XML, because a green build here proves nothing
.\gradlew.bat :core:data:connectedDebugAndroidTest --console=plain
Get-ChildItem -Recurse core\data\build\outputs\androidTest-results -Filter *.xml

# The full text report
# app\build\intermediates\lint_intermediate_text_report\fossDebug\lintReportFossDebug\lint-results-fossDebug.txt
```

### The one rule that matters most when picking this up

**A gate is only real once you have watched it fail.** Six gates in Phase 1.1 were found green while
inspecting nothing — `checkFossClasspath` twice, `verifyRoborazzi`, the screenshot baseline, dependency
verification, and both Konsist rules. Every one looked exactly like a passing gate.

So when adding a check, prove it fails first. That is how `checkFossClasspath`, `verifyRoborazzi`,
`verification-metadata.xml`, the screenshot lane, the corrected Konsist rules, `the graph is built in exactly
one place` and `ktlintFormat` were each confirmed to be doing something.
