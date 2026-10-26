# Phase R.14d Forms, structure, viewer tools: the workbench for the form designer and the PDF structure tools

Roadmap: [ROADMAP §10a, row R.14](../../ROADMAP.md#10a-milestone-r-one-app), pick X2. Plan:
[MR-one-app.md](../MR-one-app.md) (D6 words, the W2 Advanced table in [R.3-glossary.md](R.3-glossary.md)). Built on the R.1
parts ([R.1-foundations.md](R.1-foundations.md)): `OsWorkbench`, `OsWorkbenchListFrame`, `WorkbenchJob`, `AdvancedOptionRow`,
`OsPagePager`, the states kit, `ConfirmSheet`. The R14 rules for every tool screen (one header, one primary action, status through `WorkbenchJob`) apply.

Status: **partly delivered.** The form designer and the PDF structure tools are on the workbench; the viewer's locked-file
failure and the content editor's header are done. The Fill and sign signature seam is **not** delivered (see Not delivered).

## What was built

### Make fillable (`feature/formdesigner/impl`)

- `FormDesignerScreen` is an `OsWorkbench`. The page is the desk, sized to the PDF's own shape (`pageAspectOf`, A4 until the
  size is known); fields are drawn over it and a tap or drag places or selects one (`PageCanvas`). Pages are turned with
  `OsPagePager`. The hint for the tool sits under the page.
- The glass sheet holds three everyday decisions: **Field type** (a row that opens a sheet of the ten types, the chosen one
  marked, and "Find fields" at its foot), **Fill from a file** (import), **Share filled form** (FDF). **Discard changes** shows
  only while there are changes, and it asks first (`ConfirmSheet`, R.2).
- **Save changes** is the one primary action. While a field is open the sheet shows its properties (`FieldPanel`) and the
  primary becomes **Add field** or **Save changes** for the field; Advanced hides then.
- **Advanced**: Tab order, Calculation order, Share form data (XFDF, "(XFDF)" as the term). Tab order and Calculation order
  open their lists as list screens (`OsWorkbenchListFrame`), with Back closing the list first (`BackHandler`).
- Job states: a Saved edit is a Done card ("The changes are saved in this document."); other notices sit under the page.
  Failures load into `OsFailure` ("This form cannot be opened", back to the document). Loading shows a skeleton after 300 ms,
  never the empty state.
- Removed: the chip row of actions, the "Working on it" line, the trailing X.

### PDF structure (`feature/pdfstructure/impl`)

- `PdfStructureContent` is an `OsWorkbench` per section. The page shows the result as it will be: the page count (Make
  searchable), the outline with indents and page numbers (Bookmarks, or the headings preview), the page labels as they will
  print (Page labels).
- Real progress: a read that runs is `Working` with title "Reading text" and count "Page 3 of 12" (`osPageOf`), fraction from
  `progressFraction`. A finished read is `Done` with Undo when it can be undone. A failure is `Failed` with Try again for the
  section's own save or read.
- Everyday choices on the sheet: **What to change** (a sheet of the three sections, replacing the tab chips), and per section:
  Pages to read (a sheet, Make searchable is the primary); for Bookmarks, the title and page fields, Add bookmark, Build from
  headings, Discard changes for a preview, and Undo; for Page labels, the start page and Add range. Primary: Make searchable,
  Use these (a previewed outline), Save bookmarks, or Save page labels.
- **Advanced** holds the editors: the sidecar files (Plain text, hOCR, ALTO XML, the W2 "Text layer" rows), the outline's list
  with indent, outdent, move and delete, and the numbering (prefix, first number, style, and the ranges with Remove).

### Viewer (`feature/viewer/impl`)

- A locked PDF (`ViewerFailure.PASSWORD` with no open password question) reads "This PDF is locked" with **Enter password**
  as the fix and Back as the other way out (`LockedFailure`, `OsFailure`). Enter password puts the password question back
  through the new `PdfViewerAction.AskPassword`, which the view model handles with its existing `askForPassword`.
- The content editor (`ContentEditScreen`) uses the one back arrow (`OsScreen(onBack = leave)`) instead of a trailing X. Its
  close string is removed with the icon.

## Design decisions

1. **The page is the result, not a picture of the file.** The structure tools have no page render, so their desk shows what
   the change produces (the outline, the labels, the count) rather than a thumbnail. Make fillable draws the real page because
   its tool already renders it.
2. **Advanced holds the editors.** R.6 folds Bookmarks and Page labels under Advanced; their lists and numbering therefore sit
   under the sheet's Advanced row, and the everyday sheet keeps only the add and save decisions.
3. **Sections are a sheet, not tabs.** The three sections were chips; OsChip is for filters (X2). The section row names the
   current one and opens the sheet of three.
4. **No "Working on it".** Save and Find fields are single writes with no count, so they show a disabled control rather than a
   Working card; only the searchable read, which counts its pages, reports progress.
5. **Lists keep their own sheet state.** The form designer's tab order and calculation order replace the page as a list
   screen, because a list inside the workbench's scrolling sheet would nest scrolls.

## Tests

- `feature/formdesigner/impl/src/test/.../PageAspectTest.kt`: the PDF's own shape; A4 when the size is unknown; A4 for a zero height.
- `feature/pdfstructure/impl/src/test/.../ProgressFractionTest.kt`: no pages is zero; a count past the total is clamped.
- Existing screenshot tests (`FormDesignerScreenshotTest`, `PdfStructureScreenshotTest`) call the same public signatures and
  need re-recording by the orchestrator (no PNG was written).
- The removed string keys are referenced by no test (grepped).

## Not delivered

- **Fill and sign's signature step (the R.6 gap).** `feature/signature` has no `api` module, and the viewer may not depend on
  its `impl`. The maker sheet (`SignatureMakerSheet`) is also bound to the overlay's own `SignatureOverlayState`, so a seam
  needs (a) a new `feature/signature/api` module with a `@Composable` maker interface over `SignatureKind`, (b) a
  `@ContributesBinding` in `feature/signature/impl` that renders the maker and reports the saved asset id, (c) a refactor of
  `SignatureMakerSheet` off `SignatureOverlayState`, and (d) the viewer's `FillSignOverlay` tool sheet offering Draw, Type and
  Reuse saved, calling `ChoosePicture(assetId)`. (a) needs a settings include and a viewer build dependency (orchestrator).
- **Open in another app** for a locked file. An outside PDF has a granted `uri` (`ViewerSource.External`); a library document has
  no URI to hand another app. The failure's other way is Back only until the screen carries the source.
- **Annotate and Edit content job states.** The content editor keeps its own save and password flow; its real-progress
  states were not restyled, and the annotate tools (`ViewerAnnotate`, `AnnotateSession`) were not moved to the workbench.
- **Viewer failure copy for the other failures** (missing, unreadable, unsafe) keeps its existing empty-state layout; the
  words were already plain.

## Wiring for the orchestrator

- None for routes, DI, database or strings in other modules. R.14d adds no route, binding or migration.
- Signature seam (only if taken up): `settings.gradle.kts` include `:feature:signature:api`; `feature/viewer/impl/build.gradle.kts`
  depends on `:feature:signature:api`. Not done here.
- Goldens: re-record `FormDesignerScreenshotTest`, `PdfStructureScreenshotTest` and the viewer screenshot tests that draw the
  locked-file failure.

## Try it (emulator)

1. Open a PDF's Do more › Make fillable. The page is the PDF's shape; tap Field type, pick Text, tap the page to place a field.
   The field's properties appear on the sheet with Add field as the primary. Save changes writes the form; the Done card says
   the changes are saved in this document.
2. Make fillable › Advanced: Tab order and Calculation order open as lists with Back returning to the page.
3. Open a PDF's Page labels: the page shows the labels as they will print; Advanced holds the prefix, first number, style and
   the ranges. Save page labels ends it.
4. Make searchable on a long PDF: the card says "Reading text" and "Page 3 of 12" as it runs; the done card has Undo.
5. Open a password-protected PDF with no password question: "This PDF is locked", Enter password asks for it, Back leaves.

## R.14d2: the signature seam, the mode header, and the viewer's failures

Status: **delivered** for the three items R.14d left (the R.6 signature gap, the Annotate and Fill and sign header and progress,
the missing, unreadable and unsafe failures). Not compiled here (the orchestrator builds).

### What was built

- **`feature/signature/api` (new module).** `SignatureMaker` (one `@Composable Maker(kind, mode, onMade, modifier)`),
  `SignatureMakerMode` (`DRAW`, `TYPE`) and `MadeSignature(assetId, kind)`. It names only Compose and `SignatureKind`
  (`engine:signature:api`); `settings.gradle.kts` discovers it.
- **`feature/signature/impl`.** `SignatureSaver` (new, `@Inject`) turns a `MakerInput` (drawn strokes, a typed render, a picture
  file) into a library entry through `SignatureCapture` and `SignatureRepository.addAsset`; the signature layer's ViewModel keeps
  through it too (its `capture` dependency became `saver`). `LibrarySignatureMaker` is the `@ContributesBinding(AppScope::class)` of
  `SignatureMaker`; its `StandaloneSignatureMaker` shows the same pad (`DrawPad`) or typed name (`TypeTab`) as the overlay's maker,
  keeps the signature, then calls `onMade`. No ink, an unreadable picture or a failed save is said in place under the pad. The maker
  tabs no longer take `SignatureOverlayAction`: they hand a `MakerInput` to their caller, and `SignatureMakerSheet` maps it to the
  layer's actions. The maker sheet's trailing X is a back arrow on the start side ("Back to the signatures"); swatches are 48 dp.
- **Fill and sign's signature step** (`feature/viewer`, `FillSignSignature.kt`). The Initials and Signature tools show Draw / Type /
  Reuse saved (`SignatureStep`, `OsSegmentedControl`). Draw and Type render the maker from `LocalSignatureMaker`, which
  `ViewerEntries` provides for `PdfFillSignRoute` from the injected `SignatureMaker`. A made signature sends
  `FillSignAction.SignatureMade(assetId)`: the session reads the library again, chooses the new entry and says "Saved to your
  signatures. Tap the page where it goes."; the step turns to Reuse saved with it marked, and the next tap places it as before
  (`placePicture`, then Write to the file). The step opens on Reuse saved when the library has one of the kind, else on Draw. With no
  maker bound (screenshots) only Reuse saved shows. The viewer depends on `:feature:signature:api` only.
- **Fill and sign panel.** One primary action at the foot (Save), Undo as an icon button, and My profile, Apply to pages, Reset form
  and "Make part of the page (flatten)" in one menu (`OsMenuButton`). The Close chip is gone. The comb's literal "-" and "+" chips
  are 48 dp icon buttons labelled "Fewer cells" and "More cells".
- **One header for the viewer's modes** (`ViewerModeHeader.kt`). While Annotate or Fill and sign is on, the reading bar is replaced
  by one header: back arrow on the start side, the mode's name, the document's title as the meta line. It does not hide with the
  chrome. Annotate's back (and the system back) returns to reading; Fill and sign is opened as its own tool, so its back leaves the
  screen (the session saves on close, as before). Annotate keeps Done at the toolbar's foot (R.3: Done leaves a mode).
- **Real progress.** Remove all and an XFDF or FDF import report `AnnotateUi.work` (`AnnotateWork`, counted by page or by
  annotation); the screen shows an `OsProgressCard` under the header ("Removing annotations", "Page 3 of 12"; "Adding annotations",
  "4 of 9"). Flatten is one engine call with no count, so it shows no Working card.
- **Viewer failures** (`ViewerFailures.kt`). Every `ViewerFailure` is an `OsFailure`: a title that says what happened, the reason in
  plain words (the file is never changed), the fix first and another way out (`remedyOf`). A locked file asks for the password (and,
  for an outside file, offers Open in another app); a library document that is missing, unreadable, empty or stopped offers **Look
  in Versions** (`DocumentHistoryRoute`) then Back; an outside file offers **Open in another app** (`ACTION_VIEW` with read
  permission, through the chooser) then Back; a file whose permission has gone offers Back. The old `OsEmptyState` failure and
  `LockedFailure` are removed, with the strings only they used.

### Design decisions

1. **The maker lives inside the caller's panel.** The contract brings no sheet, glass or close, so Fill and sign keeps its one
   header and back arrow. Camera and Import stay in the signature layer's own maker; Fill and sign offers what the brief names.
2. **Saved first, then placed.** What is made is in the encrypted library before Fill and sign sees it, so a signature made there is
   a saved signature in every other tool, and placing is the one tap the step already had.
3. **A CompositionLocal, not a parameter chain.** The maker reaches the Fill panel through `LocalSignatureMaker`, provided at the
   entry; a null maker hides Draw and Type rather than drawing a control that cannot work.
4. **Versions as the fix for a library file.** An earlier version may open where the current file does not; Back stays the other way.
5. **Tool chips stay.** The ten Fill tools and the annotate palette are mode pickers in a scrolling row of 48 dp chips; turning
   them into a sheet is a larger redesign than this package.

### Tests

- `feature/viewer/impl/src/test/.../ViewerFailuresTest.kt`: the remedy for each failure, library and outside; a failure offers two
  ways unless Back is the fix; another app only where there is a file to hand.
- `FillSignatureStepTest.kt`: the steps offered with and without the maker, the step it opens on, `FillTool.pictureKind`.
- `ViewerModeTest.kt`: `modeOf`, and `AnnotateWork.fraction` (zero total, clamped).
- `FillSignSessionTest.kt` (added): a made signature is read, chosen and placed by the next tap; an id the library no longer lists
  chooses nothing.
- `AnnotateSessionTest.kt` (added asserts): `work` is cleared after Remove all and after an import, both outcomes.
- `feature/signature/impl/src/test/.../MakerProblemTest.kt`: what the stand-alone maker says for each outcome.
- Screenshot tests to re-record (no PNG written): `PdfViewerScreenshotTest` (failure states), `PdfViewerFillSignScreenshotTest`
  (panel foot, mode header), `PdfViewerAnnotateScreenshotTest` (mode header), `SignatureSheetsScreenshotTest` (maker's back arrow).

### Not delivered

- **Camera and Import in Fill and sign.** The contract offers Draw and Type, as the brief asks; photographing a signature stays in
  the signature layer's maker.
- **Remove from the library to Trash with Undo (Y1).** The library's Remove still deletes the entry at once; a signature
  `TrashItem` kind is R.2's to add.
- **Fill and sign's long writes** (Write to the file, Apply to pages, Flatten) are single engine writes with no count; they keep their
  done and failed messages and show no Working card.

### Wiring for the orchestrator

- None required: `:feature:signature:api` is discovered by `settings.gradle.kts`, and the impl and viewer build files (owned here)
  depend on it. If Metro cannot see `SignatureMaker` when it merges the graph in `app`, add `":feature:signature:api"` to the fixed
  list in `app/build.gradle.kts`, beside `":feature:applock:api"`.

### Try it (emulator)

1. Open a PDF's Do more, Fill and sign. The header reads "Fill and sign" over the document's title; back leaves the tool.
2. Choose Signature: with an empty library the step opens on Draw. Draw, Save to the library; the message says to tap the page; tap
   it, then Write to the file. In another PDF, Signature opens on Reuse saved with that signature.
3. Type: type a name, Save to the library, tap the page.
4. Annotate a PDF with many annotations, then Remove all from the comments list: "Removing annotations, Page 3 of 12" shows under
   the header. The header's back returns to reading.
5. Open a library document whose file was removed: "This document's file is missing"; Look in Versions opens its Versions. Open a
   broken PDF shared from another app: Open in another app hands it to a PDF reader.
