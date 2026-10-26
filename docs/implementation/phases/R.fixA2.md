# Phase R.fixA2: emulator findings on the camera, the document, the desk, Do more and the share sheet

Milestone R, the second fix round for the emulator findings (fixer FixA2). The findings came from the R.1–R.14 emulator pass; each
item below says what was wrong, what changed, and where. The editor (`feature/editor/**`) was owned by FixA1 and is not touched here.

## Findings and fixes

1. **Camera settings sheet would not scroll.** The rows after "Several documents" (Framing, Discard N pages) sat under the nav bar
   and could not be reached. `CameraSettingsSheet` now puts its rows in a column with `weight(1f, fill = false)`,
   `verticalScroll` and `navigationBarsPadding()`, inside the sheet below its header. The 8 dp row rhythm is kept with the
   same `spacedBy(OsSpacing.sm)`.
2. **First-save promise never shown after a first run was closed.** `promiseDue` was set only when a first-run session finished.
   It is now set in `onFirstRunStarted`, beside `OnboardingSettings.done`, so the first save after the first open shows the
   Review's note whatever happened to the session. The `onFirstSaveDue` callback and its uses in `CameraScreen` are removed,
   since nothing else read them.
3. **Document header ran into the status bar.** The Scaffold's padding does not inset the top, so the top column now has
   `statusBarsPadding()`, as the Library's and the search's do. The title is drawn only once the document is read, so the
   placeholder word "Document" no longer flashes; `os_feature_document_impl_title` is removed (no references left).
4. **Floating bar covered the filmstrip; the sheet's peek sat on the nav bar.** The sheet peek is now
   `SHEET_PEEK + navigation-bar bottom inset`, and the pages keep `peek + FLOATING_ROOM` at the bottom (the empty state, the grid
   and the pager column use the same reserve). `FLOATING_ROOM` is 88 dp: the bar's 12 dp gap, its 68 dp height and an 8 dp
   breath. The bar's own offset (`navigationBarsPadding` + `SHEET_PEEK + 12 dp`) equals `peek + 12 dp`, so it did not change.
5. **Details "Scanned" label wrapped per letter.** `DetailRow` no longer uses `OsListRow`'s weighted title column with an
   unweighted value. The label keeps its intrinsic width; the value takes what is left, is right-aligned and wraps. The row
   keeps the list's 58 dp minimum and 16/10 dp padding.
6. **Title became "I".** `NamingTemplate.isUsableFirstLine` accepts a first line only with at least three letters and a run of
   three letters in a row. The `{firstline}` token uses it, so a one-letter OCR fragment falls through to the next part of the
   template. With a date the name is the date title; with no date and no other part the name is null and the document keeps the
   title the app gave it. Issuer and title are unchanged, so a two-letter issuer ("BP") still names a document.
7. **Library "All 0" beside an unfinished scan.** The "All" chip and the desk's count line count the unfinished scan as well when
   it is on the desk as a card: `deskCountOf(libraryCount, draft)` in `LibraryGrouping.kt`.
8. **Continue card said the time twice.** An unfinished scan's second line is its page count; its time stays on the first line
   ("Just scanned · 19:02").
9. **File extension on the share sheet.** The line under the title is `shareFormatLine`: the format in words, and the size once
   the file is built ("PDF, 1.8 MB"), via `os_feature_sendto_impl_format_and_size`. The `fileName` helper, which built
   "Scan 20 Oct 19 21.pdf", is removed.
10. **Do more offered irrelevant actions.** A shared rule object, `DocumentApplicability` (`core/navigation`):
    - "Make searchable" (`MakeSearchableDocumentAction`) applies only while the document has no text yet: no first line, its read
      not finished (`processingState != DONE`), and no read running (`!isBusy`). A failed read is offered again.
    - "Remove password" (`UnlockPdfAction`) applies to imported PDFs (`kind == PDF`) only. A scan the app made is never locked.
    - The tool modules' `isAvailable` calls these, and `rank` already returns `Rank.NONE` for an action that does not apply.
    - "Split PDF" is "Split" on the sheet (`os_feature_pagetools_impl_action_split`); the Tools hub title is unchanged.
11. **Truncated subtitles.** The document's metadata line may wrap to two lines (`maxLines = 2`, ellipsis as the last resort).
    The Trash intro line is in `core/ui` (`OsWorkbench`), not owned here: see the wiring list.

## Design decisions

- **The rules are pure and in one place.** `DocumentApplicability` (`core/navigation`) holds the availability rules, so the tool
  modules share them and the JVM tests cover them. A `Document` carries no encryption flag, so "Remove password" uses the kind:
  imported PDFs are the only files a password can be on. Detecting a real password needs a schema field or a read of the file,
  and neither belongs in an `isAvailable` call.
- **Searchable is read from the document's own state.** `firstLine != null || processingState == DONE` means text exists. A
  scan that the pipeline has read is never offered "Make searchable" again.
- **The camera's promise is due from the first open.** The Review reads `promiseDue` on its first save (FixA1 makes that read
  reliable), so the open is the right moment to set it.
- **The sheet's peek includes the nav inset.** The Scaffold does not inset the sheet, so the peek is set to clear the bar
  explicitly. The sheet's own content already pads the nav bar at its bottom.

## Files

Changed:
- `feature/camera/impl/.../CameraSettingsSheet.kt` (finding 1)
- `feature/camera/impl/.../CameraScreen.kt` (finding 2: `onFirstSaveDue` removed; KDoc of `onFirstRunStarted` updated)
- `feature/camera/impl/.../CameraEntries.kt` (finding 2: `promiseDue = true` in `onFirstRunStarted`)
- `feature/document/impl/.../DocumentScreen.kt` (findings 3, 4, 11; header title drawn once loaded)
- `feature/document/impl/.../DocumentSheet.kt` (finding 5: `DetailRow`)
- `feature/document/impl/src/main/res/values/strings.xml` (removed `os_feature_document_impl_title`)
- `feature/library/impl/.../LibraryDesk.kt` (finding 8)
- `feature/library/impl/.../LibraryGrouping.kt` (finding 7: `deskCountOf`)
- `feature/library/impl/.../LibraryScreen.kt` (finding 7: chip and count line)
- `core/domain/src/main/kotlin/app/openscanner/core/domain/naming/NamingTemplate.kt` (finding 6)
- `core/navigation/src/main/kotlin/app/openscanner/core/navigation/DocumentApplicability.kt` (new, finding 10)
- `feature/pdfstructure/impl/.../PdfStructureDocumentActions.kt` (finding 10: Make searchable `isAvailable`)
- `feature/pagetools/impl/.../PdfToolContributions.kt` (finding 10: Remove password `isAvailable`)
- `feature/pagetools/impl/src/main/res/values/strings.xml` ("Split PDF" becomes "Split")
- `feature/sendto/impl/.../ShareSheet.kt` (finding 9: `shareFormatLine`)
- `feature/sendto/impl/.../ShareScreen.kt` (finding 9: `fileName` removed)
- `feature/sendto/impl/src/main/res/values/strings.xml` (finding 9: `format_and_size`)

Tests added or updated:
- `core/navigation/src/test/.../DocumentApplicabilityTest.kt` (new): searchable text, a finished read, a running read, a failed
  read, first line, and "Remove password" only for PDFs.
- `core/domain/src/test/.../naming/NamingTemplateTest.kt`: a one-letter fragment falls back to the date title; the first-line
  rule (`isUsableFirstLine`); a usable first line still names; a two-letter issuer still names.
- `feature/library/impl/src/test/.../LibraryGroupingTest.kt`: `deskCountOf` with and without an unfinished scan on the desk.

## Not delivered, and why

- **Remove password on a locked PDF is not detected.** The rule offers it on every imported PDF, as the ranking doc already
  said. A real flag needs a `Document` field and a migration (an orchestrator change), or a read of the file.
- **Screenshot goldens** (`DocumentScreenshotTest`, `DetailsContentScreenshotTest`, `CameraScreenshotTest`, `LibraryScreenshotTest`)
  will differ where the layout moved (the header inset, the bar reserve, the Details rows). They are not re-recorded here: no
  build was run.
- **The sheet on a real device** was reasoned from the Scaffold and Material sources, not driven. The emulator round must confirm the
  peek and the bar.
- **Trash intro line** (finding 11, part) lives in `core/ui`: wiring below.
- **The library card's first line** (`core/data` `firstLineOf`) still shows a one-letter first line as written. The card is not a
  title, so it is left for the orchestrator to decide.

## Wiring for the orchestrator

Edits in files this package does not own:

1. `core/ui/.../OsWorkbench.kt` (the `meta` line of `OsWorkbenchListFrame`, used by the Trash intro "Deleted things wait here for
   30 days, then leave this phone for good."): remove the one-line limit, or set `maxLines = 2` with ellipsis, so the sentence
   wraps instead of cutting at "pho…".
2. `core/datastore/.../onboarding/FirstSaveSettings.kt`, KDoc: "The first-run camera sets [promiseDue] when its session
   finishes" should read "when the first run opens". Documentation only.
3. No `app/**`, `OpenScannerDatabase`, manifest or DI change is needed: every new symbol is in an existing module that already
   depends on `core:navigation`, `core:domain` and `core:model`.

## Symbols I was unsure of

- `WindowInsets.navigationBars.asPaddingValues()` in a composable: the same call is used in `feature/trash/impl`'s `TrashScreen.kt`,
  so it compiles with this Compose version.
- `Modifier.weight(1f, fill = false)` inside a `ColumnScope` lambda passed to `OsBottomSheet`: `OsBottomSheet` passes a
  `ColumnScope`, and the Material3 sheet gives a bounded height, so the weight takes what remains below the header.
