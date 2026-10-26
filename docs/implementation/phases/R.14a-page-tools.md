# Phase R.14a Page tools and Versions: the workbench on Make smaller, Versions on the list frame

Roadmap: [ROADMAP §10a, row R.14](../../ROADMAP.md#10a-milestone-r-one-app). Pick X2 (the workbench), with the R.14 call that list
screens use the X2 frame without the page canvas. Brief: `R14abcd.md` (R14a). Built on R.1 (`OsWorkbench`, `OsWorkbenchListFrame`,
`OsBeforeAfter`, `AdvancedOptionRow`, the states kit), R.2 (Undo and ConfirmSheet), R.3 (glossary and the W2 table), R.6 (the
Make smaller and Expert compression merge).

This pass delivers **Make smaller** and **Versions**. The other page tools are not yet on the workbench (see Not delivered).

## What was built

- **Make smaller** (`CompressScreen.kt`, `CompressChoice.kt`, `CompressPreview.kt`, `CompressViewModel.kt`): one `OsWorkbench`.
  - The desk shows the document's first page (`Document.coverThumbPath`) before and after the chosen setting, split by
    `OsBeforeAfter`, with the figures "Before · 4.2 MB" and "After · 1.1 MB".
  - Two everyday segments: **Quality** (Best, Balanced, Smallest) and **Colour** (in colour, Grey, Black and white), with
    **Fit under a size** as a switch. The switch's target field and "Find a setting" replace the two segments while it is on.
  - Advanced row: **Expert compression**, opened in place from the sheet. Its route is the one R.6 kept
    (`PdfExpertCompressRoute`), wired through `onExpert` in `PagetoolsEntries`.
  - The primary names the predicted size: "Make it 1.1 MB"; the sheet heading is the predicted size, "from 4.2 MB" beside it.
  - Done: `WorkbenchJob.Done` with "Made smaller" and "Saved as a copy, 1.1 MB. The original is unchanged." Primary becomes Done.
  - Failed: `WorkbenchJob.Failed` with the reason in plain words, Try again, and the original unchanged.
  - A locked document shows the password form on the sheet; a document that will not open says so on the desk (`OsFailure`).
- **Versions** (`HistoryScreen.kt`): the hand-built `headlineSmall` header and its inset handling are replaced by
  `OsWorkbenchListFrame`, with the document's title as the meta line. The versions list, the selected version's preview, Restore
  (Undo for 8 s through `UndoHost`, backed by Versions) and Delete (ConfirmSheet) are unchanged. `HistoryContent`'s signature is
  unchanged, so `HistoryScreenshotTest` still compiles.

## Design decisions

1. **Quality and Colour compose the presets, not new settings.** Each quality is one of the domain's named presets (`HIGH_QUALITY`,
   `BALANCED`, `SMALLEST`), so the resolution and JPEG quality are the ones the predictor already knows. The colour replaces only the
   colour mode. `CompressChoice.setting` is the one place this is composed, and it is host-tested.
2. **A default choice is made on open.** Balanced in colour is chosen and its size predicted as the document opens, so the desk shows a
   result at once (the board's X2 mockup starts with Balanced). The predicted size is applied only if the setting is still the one
   on screen, so a slow prediction never shows the size of a setting the person has left.
3. **The after side is a simulation of the setting, not the written file.** `CompressPreview` takes the first page's picture (already the
   library's render), scales it to the setting's share of 300 dpi (`CompressPreviewScale`, never below 0.2), tones it to the colour mode,
   and encodes it at the setting's JPEG quality. It shows how the setting softens and tones the page; it is not the PDF's own images.
   Drawing it inside the PDF engine would need a per-setting render path the tool does not have yet; this was kept to the library's
   existing picture so the preview is cheap.
4. **Preview cache and debounce are on disk, in the screen.** The picture is cached under the cache directory by the source's
   modification time and the setting, so a setting shown before is not drawn again. A 200 ms wait lets a run of taps draw only the last
   one. The screen holds this rather than the view model, so the view model keeps the single `PdfToolApi` dependency and its tests.
5. **No progress is shown while the file is written.** The engine's compress call reports no progress, so the job stays `Ready` with
   the primary disabled and the label "Making it smaller". R.1 has no indeterminate state, and an invented count would be a lie, so the
   screen does not use `WorkbenchJob.Working` here. A real count needs a progress callback in `PdfToolActions.compress`.
6. **Quality, colour and target are one choice at a time.** Choosing a quality or a colour leaves the target mode; switching the target
   on clears the choice until "Find a setting" finds one. A target that no setting reaches says so ("This is the smallest it goes").

## Not delivered (and why)

- **Split PDF, Merge documents, Password (Protect), Remove password (Unlock).** Still on the old `OsScreen` scaffold with hand-built
  status lines ("Working on it"). Each needs its desk: the page with its ranges highlighted (Split), the document cover with the lock
  (Protect, Unlock), the document selection (Merge). Left for the next pass rather than converted without a device build.
- **Page workbench (including Page numbers, Watermark and Organize pages).** `PageWorkbenchScreen.kt` (632 lines) and
  `PageOrganizeScreen.kt` keep their scaffolds. Their live results (the stamped page, the reordered pages) and the Discard confirm
  (`ConfirmSheet`, only with changes) are not done.
- **Progress for Make smaller.** See decision 5.
- **Versions: a preview on each row.** Only the selected version's preview is drawn, as before; drawing every version's preview means
  decoding every version on open.

## Try it (emulator)

1. Open a PDF document with a page picture, Do more, Make smaller. The desk shows the first page; "Make it 1.1 MB" (or any size) is the
   primary. Drag the split to compare.
2. Tap Smallest, then Grey: the after side softens and greys; the sheet heading and the primary change to the predicted size.
3. Turn on Fit under a size, type 1, Find a setting: "No setting reaches that size" appears if none does.
4. Advanced, Expert compression: opens the expert screen; Back returns to Make smaller.
5. Make it: "Made smaller", "Saved as a copy, … The original is unchanged.", primary Done.
6. Open a document's Versions: the list is on the list frame; Restore shows Undo for 8 s.

## Tests

- `CompressChoiceTest` (new, host): the colour and quality composition; the preview scale, its maximum and its floor.
- `CompressViewModelTest` (updated): default choice on open; quality and colour actions; a colour written into the setting; leaving
  the target mode; target flows unchanged; compress only with a chosen setting; locked document.
- `CompressScreenshotTest` (updated to `ChooseQuality`). The golden is not re-recorded here; the orchestrator re-records.
- `HistoryScreenshotTest`, `HistoryViewModelTest`: unchanged; `HistoryContent` keeps its signature.

## Wiring for the orchestrator

- None. No new route, no database change, no DI binding, no WorkManager worker. `PagetoolsEntries` is in this module.
- Strings: `os_feature_history_impl_cd_back` removed (unused now). Compress keys: removed `compress_title`, `compress_predicted`,
  `compress_pick`, `compress_run`, `compress_done`, and the six `preset_*`; added the quality, colour, run-to, saved, before/after and
  open-failed keys. `compress_original` and `busy` stay (used by the expert and other screens).
- Re-record the Roborazzi goldens for `pdf_compress_predicted` and the History screenshots.

## R14a2: the rest of the page tools on the workbench

Work package R14a2 finishes what this phase left. Split, Merge documents, Password and permissions (Protect), Remove password
(Unlock), Organise pages and Page workbench (with Page numbers and Watermark) now sit on `OsWorkbench` with one header and back
arrow, at most three everyday decisions, one Advanced row, one primary that names the result, and real progress ("Page 3 of 12").
No view model or screen shows "Working on it" any more: `os_feature_pagetools_impl_busy` is gone, and Expert compression's loading
line says "Opening the document".

### What was built

- **Split** (`SplitScreen.kt`): the desk is the document's pages as numbered cells, each shaded by the part it goes into
  (`PartsDesk`, from `partOfEachPage`). Options: a segmented choice of page ranges, every N pages, or bookmarks, with the range or
  count field. The size mode is under Advanced ("Split by size"). The primary reads "Split into 5 parts" (plural). Done names the
  documents made, and the next step returns to the library.
- **Merge documents** (`MergeScreen.kt`): the desk is the strip of cover pictures in merge order (`CoverDesk`, with "Locked" on a
  document that needs its password). Options: "Add a document" (a sheet of the library's PDFs), the one-bookmark-per-file switch, and
  the order rows with move and remove buttons. Advanced: the output title, and per document its page range, bookmarks, or password.
  The primary reads "Merge 3 documents".
- **Password and permissions** (`ProtectScreen.kt`): the desk is the cover with the lock the copy will have ("Needs a password to
  open" or "No password yet"). Options: the password to open, its repeat, and the print switch. Advanced: the owner password and the
  other six permissions. The primary is "Make a protected copy".
- **Remove password** (`UnlockScreen.kt`): the desk is the cover with its password state. The sheet says what the copy is, or that
  there is nothing to remove. One primary, "Remove the password and restrictions". No Advanced row.
- **Organise pages** (`PageOrganizeScreen.kt`): the desk is the page in front (the cover for the first page; any other page is paper
  with its place written on it). A strip of page tiles sits under the desk; a tap puts a page in front. Options: Earlier, Later,
  Rotate, Remove page, Undo, and Discard changes (R.2's `ConfirmSheet`, only while there are changes). Advanced: Duplicate, Insert a
  blank page, Insert pages from a document (a sheet), Select for extraction, and Extract the selected pages. The primary is "Save
  changes". Done names the saved document, with "Keep editing" as its next step.
- **Page workbench** (`PageWorkbenchScreen.kt`): the mode is a segmented control with three answers: Order, Page numbers, and
  Watermark. The desk is the first page of the result with its stamps and watermark drawn where the run will write them
  (`StampedDesk`, from `stampPreviewOf`); the page's cover shows when the first page is the first page of its file. The page grid is
  a strip of chips under the desk. Order: reverse, sort, halves, 2 by 2, interleave (both orders), and the one-page actions when one
  page is chosen. Page numbers: the footer line and the Bates switch; Advanced adds the header, Bates prefix, start and digits,
  exhibit labels, the margin and the font. Watermark: the text and the image; Advanced adds opacity, angle, placement and the image
  width. Advanced also holds Organise pages for the one document (`onOrganize`, wired in `PagetoolsEntries` to `PdfOrganizeRoute`),
  Layout, Scan and crop, and the documents in the grid with the blank-page tools. The primary is "Make a new document", or "Replace
  this document" when replacing. Discard changes asks first and clears the grid and the forms (`PageWorkbenchAction.Discard`).

### Progress

- `PdfToolApi` (`compress`, `protect`, `unlock`, `merge`, `split`, `editPages`) and `PdfWorkbenchApi` (`write`, `rasterize`) take an
  optional `onProgress: PageProgress?`, where `typealias PageProgress = (done: Int, total: Int) -> Unit`. It is called once with
  `done = 0` before the first page, then per page. `PdfToolActions` and `PdfWorkbenchActions` pass it into the engine's assembly and
  composition (see wiring), and `PageRasterWriter` reports each rendered page.
- A split counts the pages of every part together. A write that has not counted its pages yet is not shown as working (R.1):
  `workingJobOrNull` returns null until the total is known, and the options stay on the sheet.
- Extract images (ZIP) and Remove images are single steps with no page count, so they show no working card; their buttons are
  disabled while they run. This departs from the real-count rule for these two actions, and is reported under Not delivered.

### Design decisions

1. **Organise pages is reached from the Page workbench.** The workbench's single-document view has an Organise pages row in
   Advanced; `PageOrganizeScreen` keeps its own route (`PdfOrganizeRoute`), which the row opens. The workbench's Order mode keeps the
   order actions for the whole grid.
2. **The desk shows the stamps whatever the mode.** The run always writes the form's stamps, including the default footer, so the
   desk draws them in every mode, and the preview matches what the run writes.
3. **Previews are text over the cover, not renders of the pages.** The library has a cover picture for the first page only, so the
   Page workbench and Organise draw the cover (page one) and paper for the rest. A page's own picture needs a per-page render path that
   the tools do not have.
4. **Done has a next step.** The workbench hides the primary action in Done, so each Done card carries its own next step (Done,
   Open the new document, Keep editing) and the person is never left without a way on.
5. **Failure is a separate flag.** A write that fails sets `failedWrite` (or `failedSave`), which shows the Failed card with Try
   again. A form error (a range that does not read) stays a line under the options, as before.

### Not delivered (and why)

- **Per-page previews of every page.** The desk shows the cover of the first page; other pages are paper with their place written
  on them. Drawing each page needs a render path the library does not keep (see decision 3).
- **Progress for Extract images (ZIP) and Remove images.** They are single engine calls with no page count. Adding a count needs an
  engine hook in `MuPdfComposer.extractImages` and the removal. Until then they show no working card, so no count is invented.
  This departs from the brief's "real count" rule for these two actions, and is flagged here for the owner to decide.

### Wiring for the orchestrator

Two engine files are outside this package. The domain code now passes `onPage` into them, so **these two edits must be applied
before the build compiles**.

1. `engine/pdf/api/src/main/kotlin/app/openscanner/engine/pdf/PdfEditor.kt`, `data class PdfAssembly(...)`: add as the last parameter
   ```kotlin
   /** Called as each output page is written, with the pages written so far and the output's total. */
   val onPage: ((done: Int, total: Int) -> Unit)? = null,
   ```
2. `engine/pdf/api/src/main/kotlin/app/openscanner/engine/pdf/PdfComposer.kt`, `data class PdfComposition(...)`: add as the last
   parameter
   ```kotlin
   /** Called as each output page is drawn, with the pages drawn so far and the output's total. */
   val onPage: ((done: Int, total: Int) -> Unit)? = null,
   ```
3. `engine/pdf/mupdf/src/main/kotlin/app/openscanner/engine/pdf/mupdf/MuPdfEditor.kt`, `assemble()`: before `var pageCount = 0` add
   `val total = assembly.sources.sumOf { it.pages.size }`; directly after `pageCount++` (inside the `for (page in source.pages)` loop)
   add `assembly.onPage?.invoke(pageCount, total)`.
4. `engine/pdf/mupdf/src/main/kotlin/app/openscanner/engine/pdf/mupdf/MuPdfComposer.kt`, `compose()`: in the
   `for ((pageIndex, page) in composition.pages.withIndex())` loop, after the inner `for (placement in page.placements) { ... }`
   block, add `composition.onPage?.invoke(pageIndex + 1, composition.pages.size)`.

No route, database, DI binding or worker changes. `PagetoolsEntries` passes `onOrganize` to the workbench (in this module).
Strings: `os_feature_pagetools_impl_busy` removed; new keys for the desks and Done cards; `protect_run` and `workbench_run` now name
their results. The Roborazzi goldens for `PageWorkbench`, `Split`, `Merge`, `Protect`, `Unlock` and `PageOrganize` need re-recording.

### Tests

- `PdfDeskTest` (new, host): the page-to-part mapping, the progress fraction and its clamp.
- `StampPreviewTest` (new, host): the footer and title tokens, blank lines, Bates numbers (start, digits, the number that does not
  read), exhibit letters and numbers, watermark opacity as a percent, and the angle.
- `FakePdfToolApi` and `FakePdfWorkbenchApi` (updated): the new progress parameters.
- Screenshot tests (`SplitScreenshotTest`, `MergeScreenshotTest`, `ProtectScreenshotTest`, `UnlockScreenshotTest`,
  `PageOrganizeScreenshotTest`, `PageWorkbenchScreenshotTest`) keep their entry-point signatures and so still compile; their goldens
  are not recorded here.

### Try it (emulator)

1. Split: open a 12-page PDF, Split PDF. The desk shows 12 numbered cells; "Page ranges" with `1-4, 5-8, 9-12` shades three parts.
   "Split into 3 parts" is the primary. Advanced, Split by size, type 1: the desk shades every page the same, the primary reads "Split
   into parts of up to 1 MB".
2. Merge documents: add two documents. The desk shows the two covers in order; move one with the arrows; "Merge 2 documents".
   Advanced: a locked document shows its password field.
3. Password and permissions: the cover's badge reads "No password yet"; type a password and it reads "Needs a password to open";
   "Make a protected copy" is enabled once the repeat matches.
4. Remove password: the badge reads "Has a password" for a protected file; the primary removes it, and Done offers Done.
5. Organise pages (from the Page workbench, Advanced): move a page with Later; the desk shows its place; Discard changes asks first.
6. Page workbench: choose Page numbers. The desk shows "Page 1 of 12" at the foot and the stamp line; Bates on with prefix "ABC-"
   shows "ABC-000001" at the corner. Choose Watermark and type "DRAFT": it is drawn across the desk.

### Symbols I was unsure of

- `OsDoneCard`'s next-step button label and the workbench's Done layout, relied on as already in R.1.
- `LazyVerticalGrid`/`GridCells.Adaptive` inside an `OsPageSheet` (the desk), relied on without a device run.
