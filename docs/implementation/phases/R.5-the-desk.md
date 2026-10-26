# Phase R.5 The desk: the Library as a contact sheet of real pages

Roadmap: [ROADMAP §10a, row R.5](../../ROADMAP.md#10a-milestone-r-one-app). Pick L2. Plan:
[plan/02-library.md](../../design/explorations/2026-10-redesign/plan/02-library.md) (L2 and the shared rules 1–7),
board `sections/02-library.html` (`data-id="L2"`). Decisions: [MR-one-app.md](../MR-one-app.md) (D2 schema 27, the glossary).
Built on R.1 (title bar, chips, `OsBottomSheet`, the states kit, `UndoHost`), R.2 (the 8 s Undo, one Trash), R.3 (the glossary).

## 1. Files

Created:
- `feature/library/impl/.../LibraryGrouping.kt`: pure rules (desk rows, month and Today/This week headings, same-name titles,
  first line on a card, outside file name).
- `feature/library/impl/.../LibraryDesk.kt`: the desk's parts (chip row, suggestions strip, month rail, the stack card with its
  Continue pill, the time stamps).
- `feature/library/impl/.../LibraryMenu.kt`: the library menu bottom sheet and the "Opened from other apps" sheet.
- `core/data/.../document/FirstLine.kt`: `firstLineOf`, `typeCountsOf`, the batch size.
- `core/database/.../MigrationFirstLine.kt`: `MIGRATION_26_27` (`document.first_line`, `document.source_app`, nullable TEXT).
- Tests: `feature/library/impl/src/test/.../LibraryGroupingTest.kt`, `core/data/src/test/.../document/FirstLineTest.kt`,
  `core/database/src/androidTest/.../MigrationFirstLineTest.kt`, `core/database/src/androidTest/.../DocumentFirstLineDaoTest.kt`.

Changed:
- `core/model/.../Document.kt`: `firstLine`, `sourceApp` (nullable, defaulted).
- `core/database/.../Entities.kt`: the two columns on `DocumentEntity` only. `DocumentDao.kt`: `setFirstLine`, `pageTexts`,
  `idsNeedingFirstLine`, `observeTypeCounts` and the `DocumentTypeCountRow` class.
- `core/data/.../document/DocumentRepository.kt`: maps both fields, `create(sourceApp)`, `createPdfDocument(sourceApp)`,
  `observeTypeCounts`, `backfillFirstLines`.
- `core/data/.../ocr/OcrStore.kt`: `index()` recomputes the document's first line from its pages after the text is indexed.
- `feature/library/impl/.../LibraryViewModel.kt`: type counts, pending suggestions, same-name titles, the choosing state,
  `RenameShared` (one undo), the bounded first-line backfill when the library opens. Constructor gains `SuggestionRepository`.
- `feature/library/impl/.../LibraryScreen.kt`: rewritten as the desk. `LibraryParts.kt`: `ToolbarRow` and `FolderTile` removed;
  list rows use 52 dp stacks. `LibraryEntries.kt`: the strip opens `InboxRoute`.
- `feature/library/impl/src/main/res/values/strings.xml`: the desk's strings (Edit only; `outside_not_kept` reworded).
- `app/src/main/kotlin/app/openscanner/app/ImportActivity.kt`: captures the sending app's label (orchestrator wiring below).
- Existing tests updated for the new view-model parameter: `LibraryViewModelTest.kt`, `LibraryScreenshotTest.kt`,
  `LibraryWindowScreenshotTest.kt`.

## 2. What works

- **Top**: title "Library", Search (opens search, `onSearch`) and the library menu icon. Chip row: the sort chip ("Newest" or
  "Oldest" for a date order, else the order's name, opens the sort and filter sheet), "All N", then one chip per document type
  that has documents, with its count. The selected chip is the quiet raised one.
- **Suggestions strip**: "3 suggestions to review" (plural) while some wait; opens `InboxRoute`.
- **Same-name rule**: when two or more listed documents share a title, the title dims and the line under it says what differs
  (first line, else source app, else day and time). "2 share this name · Rename" renames each from its first line with one undo.
- **Desk**: two-column stacks (`PaperStack`, seeded tilt, pages as the count), grouped by month with counts. In the current
  month, "Today" and "This week" headings. Each card: title, then the first line (sensitive documents show "From <app>" and the
  day instead), then "pages · time".
- **Continue**: the newest scan of today wears a glass "Continue" pill on its stack and "Just scanned · 09:12" under its title;
  its context menu offers Add pages. An unfinished scan leads the desk the same way, with a close control to discard it (to
  Trash, with Undo, as before).
- **Scrolled**: the solid bar shows the month ("October 2026") and "Library · 38 of 43". A glass month rail on the end edge jumps
  to each month heading; it shows only when the library spans two months.
- **Library menu** (bottom sheet): storage line, four tiles (Import, Trash with its count, From other apps with its count,
  Select), the folders of the folder shown with New folder, and Show as a list / grid.
- **Empty library**: explains how to scan. When the camera permission is refused, it says how to turn the camera on and offers
  "Open settings" (the app's own settings page; nothing is changed by the app).
- **Loading**: skeleton stacks in the real grid with the same tilts, placeholder chips, and a polite "Loading your library" label.
  The empty state never shows while loading.
- **Outside files**: shown in the "Opened from other apps" sheet by display name; the storage prefix is stripped. The line reads
  "Ask the other app to send it again".

## 3. Wiring for the orchestrator

1. **`core/database/.../OpenScannerDatabase.kt`**: `VERSION = 27`; add `MIGRATION_26_27` to `addMigrations(...)` after
   `MIGRATION_25_26` (import is in the same package). Room exports `schemas/27.json` on the next build; the migration test
   validates against it.
2. **`core/domain/.../importing/ImportJob.kt`**: add `val sourceApp: String? = null` to `data class ImportRequest` (last
   parameter). `private suspend fun newDocument(title: String)` (line ~190) takes a second parameter `sourceApp: String?` and
   calls `repository.create(title = title, sourceMode = SourceMode.IMPORT, isDraft = false, lockTitle = true, sourceApp = sourceApp)`.
   Its callers pass `request.sourceApp`: line ~120 (pictures into one gallery document) and line ~159 (pages of a picture import).
   The PDF site (line ~136) becomes `repository.createPdfDocument(title, staged.file, pages, cover, sourceApp = request.sourceApp)`.
3. **`feature/viewer/impl/.../ExternalPdfs.kt`** (display name fallback): replace
   `parsed.lastPathSegment?.takeIf { it.isNotBlank() }` with
   `parsed.lastPathSegment?.substringAfterLast('/')?.substringAfter("primary:")?.takeIf { it.isNotBlank() }`. The library
   also strips the prefix when it shows the name, so this is for the stored value only.
4. **`app/.../AppContainer.kt`**: none. `LibraryViewModel` gets `SuggestionRepository` from the graph (already provided, since
   `InboxEntries` injects it).
5. **Search stop (R.4)**: the library's Search icon calls `onSearch`, which currently opens `SearchRoute`. When R.4 makes Find a
   dock stop, change `LibraryEntries.kt`'s `onSearch` to the Find destination; no other edit is needed here.
6. **Goldens**: the library's screenshot goldens change (new layout); re-record them with the rest.
7. **`app/src/test/.../shell/ListDetailScreenshotTest.kt`** (not mine): its `LibraryViewModel(...)` call passes eight arguments
   and already lacked the trash repository before this phase. It needs the trash and suggestion arguments.

## 4. Tests

- `LibraryGroupingTest` (JVM): month groups with counts; Today and This week inside the current month; ascending order has
  months but no headings; a name order has no months; the unfinished scan leads; the same-name count trims titles and ignores
  blanks; a sensitive document hides its first line; the same-name difference falls back first line, source app, nothing;
  the outside file name keeps its own name.
- `FirstLineTest` (JVM): the first non-blank line across pages in order; blank lines skipped; inner spaces collapsed; 48-character
  cap; no line is null; type counts add rows and count an unknown id as unknown.
- `MigrationFirstLineTest` (device): 26 to 27 keeps the document, both columns empty, then writable.
- `DocumentFirstLineDaoTest` (device): source app and first line read back; setting the first line leaves `updatedAt` alone;
  an empty line is kept; type counts exclude trashed documents.
- Updated: the three library view-model test constructions.

## 5. Not delivered, and why

- **Source app on outside PDFs**: Android gives the viewer no sender label for a file opened by "Open with"; the viewer stores
  only the display name. Outside files show their name; no source app is recorded for them.
- **The import path inside the app**: files picked from the in-app Import screen have no sending app (the picker is ours), so
  they carry no source app and show the day and time when they need telling apart. Share-in captures the label (wiring 2).
- **Sender visibility**: Android 11+ may hide a sender's package from this app unless it is declared under `<queries>`; then
  the label is null and the card falls back to the day and time. No manifest change was made (the orchestrator owns it).
- **Backfill is bounded**: at most 50 batches of 200 documents per opening; a larger library finishes on the next opening.
- **`OsLoadingGate` is not used directly**: the grid draws its skeleton items itself, using `rememberDelayedLoading` for the same
  300 ms rule, because a gate cannot wrap grid items.
- **No device sign-off**: 1,000-document fluidity, TalkBack and 200 % font passes are for the device lane (R.15).

## 6. Symbols I was unsure of

- `Modifier.weight` inside `MenuTile` (called from a `Row` content lambda; should resolve as a `RowScope` extension).
- `kotlin.collections.groupingBy` on a `Sequence` (`sharedTitles`), which I believe exists; if not, switch to `groupingBy` over a
  list.
- `OsContextItem`, `OsContextMenu`, `OsGroupHeading`, `OsLargeTitle` signatures were copied from the previous screen; unchanged.

## 7. Design decisions

- **The desk rows are a flat list** (`DeskRow`: month, heading, card), so the grid's items stay keyed and the month rail can scroll
  to a row by index. The leading items (title, chips, strip, same-name rows, Home, crumbs, pinned) are counted once, in the screen.
- **First line is written where the text is indexed** (`OcrStore.index`), so it is never older than the search index. It is
  stored as an empty string when a text has no line, so the backfill does not revisit it; the entity maps `""` to no line.
- **Sensitive documents store the first line but never show it**: the owner's rule is about what the card shows, and the line is
  the same text the search already indexes. Marking a document sensitive therefore hides its line at once, with no data change.
- **Same-name grouping is a pure function over the listed documents** (window plus pinned). Titles compare trimmed; blanks never
  match. The rename is one `OrganizeUndo` for the batch; a sensitive document or one with no first line keeps its name.
- **Select from the menu** sets `choosing` in the selection (not a fake selected document), so the selection bar appears before
  anything is chosen, and every bulk action clears it.
- **The menu replaces the old inline outside list and the Tools tile** (Tools is a dock stop now, R.4). Folders stay one tap away
  in the menu, and the folder being shown keeps its breadcrumb.
- **Type chips show only types the library holds**, so a chip for an empty type is never offered.
