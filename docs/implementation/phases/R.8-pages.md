# Phase R.8 The pages are the screen: the document opens on its pages

Roadmap: [ROADMAP §10a, row R.8](../../ROADMAP.md#10a-milestone-r-one-app). Pick D2 (Bold). Plan:
[MR-one-app.md](../MR-one-app.md) (D9, the glossary and W2), and the area plan `plan/04-document.md` (D2, "Shared decisions",
"Fixes that ship with any option"). Board: `sections/04-document.html`, article `data-id="D2"`. Built with R.6 (Do more) in
`feature/document/impl`; the seam between them is `DoMoreOffer`, `DocumentToolMenu.doMoreFor`, `DoMoreSheet` and `AllToolsRoute`.

## Files

Created:

- `core/datastore/.../document/DocumentViewSettings.kt`: the remembered layout (`pages` or `grid`), one file per install.
- `feature/document/impl/.../DocumentViewStore.kt`: `DocumentLayout` (pages, grid) and the store that keeps it.
- `feature/document/impl/.../DocumentWords.kt`: the plain words for type, source, how it came in, colour, judgement and the
  scan date. Pure.
- `feature/document/impl/.../DocumentBars.kt`: `SelectionActions` (which counted actions a selection offers), `SelectionTopRow`,
  `SelectionBar` (floating), `DocumentActionBar` (floating: Share, Edit, Text, Do more), `DockTool`.
- `feature/document/impl/.../DocumentPager.kt`: `DocumentPages` (the pager, pinch-zoom per page, cover shared element on page 1),
  `DocumentFilmstrip` (lazy row, tap, long press selects, long press and move reorders).
- `feature/document/impl/.../DocumentGrid.kt`: the grid (three columns), its cells and the drag and deal motion moved from
  `DocumentScreen.kt`; skeleton cell for a page still rendering; the "Add pages" tile in tokens.
- `feature/document/impl/.../DocumentSheet.kt`: the pull-up sheet's tabs (Text, Details, To do), `DetailsContent` in plain words
  with Advanced, `ExtractedRows`, `ColorLabelRow`.
- Tests: `DocumentWordsTest`, `DocumentViewStoreTest`, `SelectionActionsTest` (host, JUnit4 and Truth).

Changed:

- `DocumentScreen.kt` (1864 lines, now the screen and its sheets only): the pager or grid, the top bar and its overflow,
  the floating bars, the `BottomSheetScaffold`, the do-more and search sheets. `DetailsSheet` (a modal) is gone; its content is
  the sheet's Details tab.
- `DocumentEntries.kt`: injects `DocumentViewStore`; loads the do-more offer; routes "All tools", "Versions" and "Search".
- `strings.xml` (Edit only): new keys for the sheet, bars and Details words, two plurals. The file's stray `>` before
  `</resources>` is removed.
- `DetailsContentScreenshotTest`, `DetailsNotesStorageScreenshotTest`, `MovesScreenshotTest`: call sites follow the new
  signatures. No PNG was recorded.

Not changed: `DocumentViewModel.kt` (no new action; the selection, move, trash and page actions are the ones that existed),
`DocumentToolMenu.kt`, `DoMoreSheet.kt`, `PageTrashHandler.kt`, `viewer/**`.

## Design decisions

- **Layout store, not view-model state.** The grid choice is a per-install preference (D9), so it is a `TypedSettingsStore` in
  `core/datastore`, read by `DocumentEntries` and passed in. The view model keeps its constructor, so the five test fixtures that
  build it are untouched.
- **Pages open by default.** `DocumentLayout.fromSetting` maps an unknown name to pages, so a newer build's value never breaks it.
- **One home for each action** (plan, "Shared decisions"). Edit is the floating bar (double tap in the pager and the grid stays a
  shortcut). Rename is the title with its pen. Delete the document is the overflow, to Trash with the 8 s Undo of `trashWithUndo`.
  Delete the pages is the selection bar, last. Text is the bar, which opens the sheet's Text tab. Do more is the bar.
- **Overflow** holds Add pages, Insert from file, Merge documents, Split at separator sheets (over two pages), the contact or
  passport fields, Notes and links, Delete. Everything the old top bar and dock held stays reachable (no capability cut).
- **Pull-up sheet** is `BottomSheetScaffold` with a 72 dp peek (about 64 dp, rounded up for the tab row). It is hidden while
  open, so the floating bar never overlaps it. Tabs open it expanded on that tab.
- **Details in plain words.** "What it is: Document, 6 pages" (the type's own name, plural by count); "Scanned: With the camera,
  14 Oct 2026, 8:53 AM" (from the source mode, and the locale's date and clock); "From, read from the text" only when an issuer
  was read; "On this phone" only when the size is known. Raw ids and enum names never print. Advanced holds the serial number,
  barcode, processing state, the storage breakdown and Versions (`DocumentHistoryRoute`).
- **Selection** shows its count and Select all at the top, and Rotate, Move, Duplicate, More (Stitch, ID photo and Remove glare,
  each only when the count fits, `SelectionActions`) and Delete last on the floating bar.
- **Pinch zoom** is written for the pager, not reused from the viewer: `ViewerPage` is private and tied to OCR selection. It uses
  the viewer's gesture rules (two fingers, or a finger once zoomed, so a one-finger swipe still turns the page).
- **Meta line** omits the size until it is known; no "0 KB".
- **Skeletons** for the loading state (`OsLoadingGate`, `OsSkeletonPageStack`) and for a page whose picture is not made yet, in
  both the grid and the filmstrip. Loading never shows the empty state.
- **Search in the document** opens the page viewer on the matches (`PageViewerRoute` with the query), so the result is shown on
  the page rather than in a second list.
- **300 pages**: the pager, the filmstrip and the grid are lazy and keyed by page id, and thumbnails are the filmstrip-sized
  `thumbPath`. Page pictures decode only when a page is composed.

## Wiring for the orchestrator

1. `core/navigation/.../RoutesR6.kt`: `AllToolsRoute(documentId: String)` (R6). Used by `DocumentEntries`.
2. R6's `DocumentToolMenu.doMoreFor(id: DocumentId): DoMoreOffer` and `DoMoreSheet(offer, documentTitle, onPick, onAllTools,
   onDismiss)` (`DoMoreSheet.kt`). Used by `DocumentEntries` and `DocumentScreen`.
3. `app/.../AppContainer.kt`, next to `libraryViewSettings`:
   ```kotlin
   /** The layout the document pages are shown in, remembered per install (R.8, D9). */
   val documentViewSettings: TypedSettingsStore<DocumentViewSettings> by lazy {
       settingsStoreFactory.create("document_view", DocumentViewSettings.serializer(), DocumentViewSettings.Default)
   }
   ```
   with `import app.openscanner.core.datastore.document.DocumentViewSettings`.
4. `app/.../AppGraph.kt`, next to `libraryViewSettings`:
   ```kotlin
   @Provides
   @SingleIn(AppScope::class)
   fun documentViewSettings(container: AppContainer): TypedSettingsStore<DocumentViewSettings> = container.documentViewSettings
   ```
   with the same import. `DocumentViewStore` and `DocumentEntries` are graph-constructed (`@Inject`); no `@Provides` for them.
5. Roborazzi: the document goldens (`DocumentScreenshotTest`, the details and selection shots) show new layouts and must be
   re-recorded by the orchestrator. Nothing was recorded here.

## Verification notes

- No Gradle, emulator or build was run (the rule). Every symbol is written against the R.1 API as listed in
  `R.1-foundations.md`, and against the Material3 1.4.0 and Foundation signatures in use.
- The Konsist layering rules are kept: no colour literals outside `core:designsystem` (the grid's `Color.White` is the old cell's
  paper and is unchanged); `DocumentWords` names strings through `R`.

## Not delivered, and why

- **"Move to folder" in the overflow.** This screen has no document-to-folder action; folders are chosen in the library. Adding a
  route into the library would be new behaviour, so it is left for the owner to decide.
- **Device sign-off of the 300-page scroll** (plan, the R.15 proof): needs the emulator.
- **Long press on a filmstrip page** toggles selection and reorders on a drag. A long press with no movement may also go to the
  page (the page tap still fires on release): to be checked on device.
- **Search** is a plain word search that opens the viewer; it does not list every match on this screen.
- **`DocumentViewModel.ToggleDetails` and `DismissDetails`** remain, with no caller on this screen now. They are kept so the
  view-model tests that drive them still compile; the orchestrator can drop them with the tests.

## Symbols I was unsure of

- `DoMoreOffer`, `DoMoreSheet`, `DocumentToolMenu.doMoreFor`, `AllToolsRoute`: R6's; written to the seam as briefed.
- `OsLoadingGate(loading, skeleton, modifier, loadingLabel, content)`, `OsSkeletonPageStack(modifier)`, `OsMenuButton(contentDescription)`,
  `OsMenuItem(label, onClick, enabled, danger)`, `AdvancedRow(inside, onClick, title)`, `OsBottomSheet(onDismiss, title)`:
  as the R.1 document lists them; check the parameter names at the first compile.
- `PagerState.settledPage`, `BottomSheetScaffold(sheetContent, scaffoldState, sheetPeekHeight)` and
  `rememberStandardBottomSheetState(initialValue, skipHiddenState)`: Material3 1.4.0 and Foundation names as used.
- `ExtractedField` fields `field`, `value`, `pageIndex`, `confidence`: taken from the existing screen code.
